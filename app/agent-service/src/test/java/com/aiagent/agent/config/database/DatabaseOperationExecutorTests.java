package com.aiagent.agent.config.database;

import com.aiagent.agent.common.exception.AgentErrorCode;
import com.aiagent.agent.common.exception.AgentException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * 验证数据库线程池容量不足会转换为标准服务不可用错误。
 */
@ExtendWith(MockitoExtension.class)
class DatabaseOperationExecutorTests {

    @Mock
    private DatabaseOperationScheduler databaseOperationScheduler;

    private DatabaseOperationExecutor databaseOperationExecutor;

    @BeforeEach
    void setUp() {
        // 1、注入模拟数据库调度器；2、创建待测试的 Reactor 适配执行器。
        databaseOperationExecutor = new DatabaseOperationExecutor(databaseOperationScheduler);
    }

    @Test
    void shouldMapDatabaseCapacityFailureToDependencyUnavailable() {
        // 1、模拟数据库线程池拒绝；2、执行数据库操作；3、验证不泄露底层线程池异常。
        RejectedExecutionException rejected = new RejectedExecutionException("数据库线程池已满");
        when(databaseOperationScheduler.submitReactive(any())).thenReturn(Mono.error(rejected));
        when(databaseOperationScheduler.isCapacityUnavailable(rejected)).thenReturn(true);

        StepVerifier.create(databaseOperationExecutor.executeReactive(() -> "不应执行"))
            .expectErrorSatisfies(exception -> {
                assertThat(exception).isInstanceOf(AgentException.class);
                AgentException agentException = (AgentException) exception;
                assertThat(agentException.getErrorCode()).isEqualTo(AgentErrorCode.DEPENDENCY_UNAVAILABLE);
                assertThat(agentException.getMessage()).isEqualTo("数据库执行资源暂时繁忙");
            }).verify();
    }
}
