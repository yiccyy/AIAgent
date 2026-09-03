package com.aiagent.agent.config.database;

import com.aiagent.agent.common.exception.AgentException;

import java.util.concurrent.Callable;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * 将 MyBatis 阻塞调用放入数据库专用线程池。
 */
@Component
public class DatabaseOperationExecutor {

    private final DatabaseOperationScheduler databaseOperationScheduler;

    /** 1、注入数据库操作调度器；2、保存为所有 MyBatis 调用的统一执行入口。 */
    public DatabaseOperationExecutor(DatabaseOperationScheduler databaseOperationScheduler) {
        this.databaseOperationScheduler = databaseOperationScheduler;
    }

    /**
     * 将同步数据库访问接入 Reactor 链，并隔离阻塞操作和线程池容量失败。
     *
     * 执行步骤：1、提交同步数据库操作到专用线程池；2、隔离容量拒绝；
     * 3、保持 WebFlux 事件线程非阻塞。
     */
    public <T> Mono<T> execute(Callable<T> databaseOperation) {
        return databaseOperationScheduler.submit(databaseOperation)
            .onErrorMap(databaseOperationScheduler::isCapacityUnavailable,
                exception -> AgentException.dependencyUnavailable("数据库执行资源暂时繁忙", exception));
    }

    /** 将同步数据库操作交给数据库专用线程池，供普通 Agent 主循环调用。 */
    public <T> T executeSync(Callable<T> databaseOperation) {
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
