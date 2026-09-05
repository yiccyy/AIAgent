package com.aiagent.agent.config.database;

import com.aiagent.agent.common.exception.AgentException;

import java.util.concurrent.Callable;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * 将 MyBatis 阻塞调用放入数据库专用线程池。
 *
 * <p>事务说明：数据库操作会在专用线程执行，Spring 的事务上下文不会跨线程传递，
 * 因此不能在调用本方法的外层简单添加 {@code @Transactional}。
 * 需要多个数据库操作保持原子性时，必须把 {@code TransactionTemplate} 放进提交的任务，
 * 确保事务和数据库操作位于同一线程。
 * </p>
 */
@Component
public class DatabaseOperationExecutor {

    private final DatabaseOperationScheduler databaseOperationScheduler;

    /** 1、注入数据库操作调度器；2、保存为所有 MyBatis 调用的统一执行入口。 */
    public DatabaseOperationExecutor(DatabaseOperationScheduler databaseOperationScheduler) {
        this.databaseOperationScheduler = databaseOperationScheduler;
    }

    /**
     * 将数据库访问接入 Reactor 链，并隔离阻塞操作和线程池容量失败。
     *
     * 执行步骤：1、提交数据库操作到专用线程池；2、隔离容量拒绝；
     * 3、避免数据库调用占用 HTTP 请求线程和 Agent 主循环线程。
     */
    public <T> Mono<T> executeReactive(Callable<T> databaseOperation) {
        return databaseOperationScheduler.submitReactive(databaseOperation)
            .onErrorMap(databaseOperationScheduler::isCapacityUnavailable,
                exception -> AgentException.dependencyUnavailable("数据库执行资源暂时繁忙", exception));
    }

    /** 将数据库操作交给数据库专用线程池；事务回调必须在提交任务内部执行。 */
    public <T> T execute(Callable<T> databaseOperation) {
        try {
            return databaseOperationScheduler.submitAndWait(databaseOperation);
        } catch (RuntimeException exception) {
            if (databaseOperationScheduler.isCapacityUnavailable(exception)) {
                throw AgentException.dependencyUnavailable("数据库执行资源暂时繁忙", exception);
            }
            throw exception;
        }
    }
}
