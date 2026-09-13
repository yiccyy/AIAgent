package com.aiagent.agent.observability;

import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.task.model.TaskStartResult;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.model.ToolExecutionResult;

import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 记录被 {@link HarnessObserved} 标记的方法耗时，避免业务方法重复编写模板日志。
 *
 * <p>同步方法在返回或抛出时记录；响应式方法在真正订阅后记录，避免只统计 Flux 创建耗时。
 * 这里只记录边界元数据，不读取方法参数正文，防止观测切面成为敏感信息泄漏入口。</p>
 */
public class HarnessTimingInterceptor implements MethodInterceptor {

    /**
     * 统一包装同步和响应式返回值。
     * 执行步骤：1、读取事件和关联编号；2、执行原方法；3、按返回类型决定立即记录或包装终态。
     */
    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        HarnessObserved observed = findObserved(invocation.getMethod(), invocation.getThis());
        if (observed == null) {
            return invocation.proceed();
        }
        String taskId = resolveTaskId(invocation.getArguments());
        long startedNanos = System.nanoTime();
        try {
            Object result = invocation.proceed();
            if (result instanceof Flux<?> flux) {
                return observeFlux(flux, observed.event(), taskId);
            }
            if (result instanceof Mono<?> mono) {
                return observeMono(mono, observed.event(), taskId);
            }
            logFinished(observed.event(), taskId, invocation.getMethod(), startedNanos);
            return result;
        } catch (Throwable exception) {
            logFailed(observed.event(), taskId, invocation.getMethod(), startedNanos, exception);
            throw exception;
        }
    }

    /** 响应式方法以订阅时刻为起点，记录首个信号和最终终态。 */
    private Flux<?> observeFlux(Flux<?> flux, String event, String taskId) {
        return Flux.defer(() -> {
            long startedNanos = System.nanoTime();
            boolean[] firstSignal = {true};
            return flux.doOnNext(ignored -> {
                if (firstSignal[0]) {
                    firstSignal[0] = false;
                    HarnessLog.event(event + "_FIRST_SIGNAL", taskId)
                        .field("durationMs", elapsedMillis(startedNanos)).info();
                }
            }).doOnComplete(() -> logFinished(event, taskId, null, startedNanos))
                .doOnError(exception -> logFailed(event, taskId, null, startedNanos, exception));
        });
    }

    /** Mono 没有元素时仍记录完成耗时，避免空结果任务缺少终态日志。 */
    private Mono<?> observeMono(Mono<?> mono, String event, String taskId) {
        return Mono.defer(() -> {
            long startedNanos = System.nanoTime();
            return mono.doOnSuccess(ignored -> logFinished(event, taskId, null, startedNanos))
                .doOnError(exception -> logFailed(event, taskId, null, startedNanos, exception));
        });
    }

    /** 打印成功方法耗时，方法名为空时表示响应式包装回调。 */
    private void logFinished(String event, String taskId, Method method, long startedNanos) {
        HarnessLog.event(event + "_FINISHED", taskId)
            .field("method", method == null ? null : method.getName())
            .field("durationMs", elapsedMillis(startedNanos)).field("status", "SUCCESS").info();
    }

    /** 打印失败方法耗时和异常类型，不输出异常正文。 */
    private void logFailed(String event, String taskId, Method method, long startedNanos, Throwable exception) {
        HarnessLog.event(event + "_FAILED", taskId)
            .field("method", method == null ? null : method.getName())
            .field("durationMs", elapsedMillis(startedNanos)).field("status", "FAILED")
            .field("exceptionType", exception.getClass().getSimpleName()).error();
    }

    /** 兼容 JDK 代理方法没有直接携带实现类注解的情况。 */
    private HarnessObserved findObserved(Method method, Object target) {
        HarnessObserved observed = method.getAnnotation(HarnessObserved.class);
        if (observed != null || target == null) {
            return observed;
        }
        try {
            return target.getClass().getMethod(method.getName(), method.getParameterTypes())
                .getAnnotation(HarnessObserved.class);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    /** 从受控领域参数中提取任务和工具关联字段，不扫描任意对象的属性。 */
    private String resolveTaskId(Object[] arguments) {
        for (Object argument : arguments) {
            if (argument instanceof String value && !value.isBlank()) {
                return value;
            }
            if (argument instanceof AgentExecutionContext context) {
                return context.getTaskId();
            }
            if (argument instanceof TaskStartResult startResult && startResult.task() != null) {
                return startResult.task().getId();
            }
            if (argument instanceof PreparedToolExecution execution && execution.toolCall() != null) {
                return execution.toolCall().id();
            }
            if (argument instanceof ToolExecutionResult result) {
                return result.getToolCallId();
            }
        }
        return null;
    }

    /** 使用单调时钟计算耗时，避免系统时间校准产生负数。 */
    private long elapsedMillis(long startedNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
    }
}
