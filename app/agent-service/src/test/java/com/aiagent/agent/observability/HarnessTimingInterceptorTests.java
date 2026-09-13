package com.aiagent.agent.observability;

import java.lang.reflect.Method;
import org.aopalliance.intercept.MethodInvocation;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

/** 验证切面只记录边界元数据，并且响应式方法在真正订阅后统计耗时。 */
class HarnessTimingInterceptorTests {

    private final HarnessTimingInterceptor interceptor = new HarnessTimingInterceptor();

    @Test
    void shouldLogSynchronousMethodTiming() throws Throwable {
        // 1、准备带注解的同步边界；2、执行拦截器；3、验证统一成功事件和任务关联。
        MethodInvocation invocation = invocation("run", new Object[] {"task-1"}, "ok");
        try (HarnessLogCapture capture = new HarnessLogCapture()) {
            assertThat(interceptor.invoke(invocation)).isEqualTo("ok");
            assertThat(capture.events("TASK_TEST_FINISHED")).singleElement().satisfies(event -> {
                assertThat(event.path("taskId").asText()).isEqualTo("task-1");
                assertThat(event.path("durationMs").isNumber()).isTrue();
                assertThat(event.path("status").asText()).isEqualTo("SUCCESS");
            });
        }
    }

    @Test
    void shouldLogReactiveTimingWhenSubscriptionTerminates() throws Throwable {
        // 1、准备延迟执行的 Flux；2、创建被拦截返回值但暂不订阅；3、订阅结束后验证首信号和终态日志。
        MethodInvocation invocation = invocation("stream", new Object[] {"task-2"}, Flux.just("result"));
        try (HarnessLogCapture capture = new HarnessLogCapture()) {
            Flux<?> observed = (Flux<?>) interceptor.invoke(invocation);
            assertThat(capture.events("STREAM_TEST_FINISHED")).isEmpty();
            StepVerifier.create(observed.cast(String.class)).expectNext("result").verifyComplete();
            assertThat(capture.events("STREAM_TEST_FIRST_SIGNAL")).singleElement();
            assertThat(capture.events("STREAM_TEST_FINISHED")).singleElement();
        }
    }

    @Test
    void shouldLogFailedMethodWithoutExceptionText() throws Throwable {
        // 1、准备抛出敏感异常正文的方法；2、执行拦截器；3、验证只记录异常类型而不泄露正文。
        MethodInvocation invocation = invocation("run", new Object[] {"task-3"}, null);
        when(invocation.proceed()).thenThrow(new IllegalStateException("private-detail"));
        try (HarnessLogCapture capture = new HarnessLogCapture()) {
            try {
                interceptor.invoke(invocation);
            } catch (IllegalStateException ignored) {
                // 断言切面重新抛出原异常，业务层仍负责原有错误处理。
            }
            assertThat(capture.events("TASK_TEST_FAILED")).singleElement().satisfies(event -> {
                assertThat(event.path("exceptionType").asText()).isEqualTo("IllegalStateException");
                assertThat(event.path("status").asText()).isEqualTo("FAILED");
            });
            assertThat(String.join("", capture.messages())).doesNotContain("private-detail");
        }
    }

    /** 创建实现类方法注解可被拦截器读取的 MethodInvocation。 */
    private MethodInvocation invocation(String methodName, Object[] arguments, Object result) throws Throwable {
        MethodInvocation invocation = mock(MethodInvocation.class);
        Method method = DummyBoundary.class.getMethod(methodName, String.class);
        when(invocation.getMethod()).thenReturn(method);
        when(invocation.getThis()).thenReturn(new DummyBoundary());
        when(invocation.getArguments()).thenReturn(arguments);
        doAnswer(ignored -> result).when(invocation).proceed();
        return invocation;
    }

    /** 测试用边界类，模拟业务组件上的最小注解使用方式。 */
    public static final class DummyBoundary {

        @HarnessObserved(event = "TASK_TEST")
        public String run(String taskId) {
            return "ok";
        }

        @HarnessObserved(event = "STREAM_TEST")
        public Flux<String> stream(String taskId) {
            return Flux.just("result");
        }
    }
}
