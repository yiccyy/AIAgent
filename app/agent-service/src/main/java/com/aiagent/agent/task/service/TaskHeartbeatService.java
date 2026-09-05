package com.aiagent.agent.task.service;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.properties.AppProperties.AgentTaskProperties;
import com.aiagent.agent.config.task.TaskHeartbeatScheduler;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** 独立刷新任务租约，避免模型流等待期间无法更新心跳。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskHeartbeatService {

    private final ConversationTaskLockService conversationTaskLockService;
    private final AgentTaskPersistenceService taskPersistenceService;
    private final TaskHeartbeatScheduler heartbeatScheduler;
    private final AgentTaskProperties taskProperties;

    /**
     * 启动一个任务的独立心跳流。
     *
     * <p>执行步骤：1、按固定间隔刷新 Redis 会话锁；2、刷新数据库执行租约；
     * 3、任一租约确认失效后标记本地句柄，交给主循环停止。</p>
     *
     * <p>为什么异常不立即判定失联：一次数据库或 Redis 短暂异常不等于执行权已丢失；
     * 保留刷新流可以让下一次刷新恢复，同时由扫描器以数据库截止时间做最终裁决。</p>
     */
    public TaskHeartbeatHandle start(UserRequestContext userContext, String taskId, String conversationId,
        String lockToken, String executorId, long executionVersion) {
        AtomicBoolean leaseLost = new AtomicBoolean();
        Disposable subscription = Flux.interval(taskProperties.getHeartbeatInterval(),
                taskProperties.getHeartbeatInterval(), heartbeatScheduler.scheduler())
            .concatMap(ignored -> refreshLease(userContext, taskId, conversationId, lockToken,
                executorId, executionVersion))
            .takeUntil(alive -> !alive)
            .doOnNext(alive -> {
                if (!alive) {
                    leaseLost.set(true);
                    log.warn("任务租约刷新确认失效，taskId={}", taskId);
                }
            })
            .subscribe(ignored -> { }, exception -> log.warn(
                "任务心跳刷新流异常，taskId={}", taskId, exception));
        return new TaskHeartbeatHandle(subscription, leaseLost);
    }

    /** 在专用心跳线程中顺序刷新 Redis 和数据库两类租约。 */
    private Mono<Boolean> refreshLease(UserRequestContext userContext, String taskId, String conversationId,
        String lockToken, String executorId, long executionVersion) {
        return Mono.fromCallable(() -> {
            long startedNanos = System.nanoTime();
            boolean lockAlive = conversationTaskLockService.refreshTaskLock(userContext, conversationId, lockToken);
            if (!lockAlive) {
                log.warn("任务心跳刷新失败，taskId={}，reason=REDIS_LOCK_LOST，elapsedMs={}", taskId,
                    elapsedMillis(startedNanos));
                return false;
            }
            boolean executionAlive = taskPersistenceService.refreshTaskExecution(taskId, executorId, executionVersion);
            if (!executionAlive) {
                log.warn("任务心跳刷新失败，taskId={}，reason=DATABASE_EXECUTION_LOST，elapsedMs={}", taskId,
                    elapsedMillis(startedNanos));
            } else {
                log.debug("任务心跳刷新完成，taskId={}，elapsedMs={}", taskId, elapsedMillis(startedNanos));
            }
            return executionAlive;
        }).onErrorResume(exception -> {
            log.warn("任务心跳刷新暂时失败，等待下次刷新重试，taskId={}", taskId, exception);
            return Mono.just(true);
        });
    }

    /** 计算心跳刷新耗时，避免系统时间调整影响租约诊断。 */
    private long elapsedMillis(long startedNanos) {
        return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
    }

    /** 一个任务的心跳句柄，负责停止刷新并暴露租约是否已确认失效。 */
    public static final class TaskHeartbeatHandle implements AutoCloseable {

        private final Disposable subscription;
        private final AtomicBoolean leaseLost;

        private TaskHeartbeatHandle(Disposable subscription, AtomicBoolean leaseLost) {
            this.subscription = subscription;
            this.leaseLost = leaseLost;
        }

        /** 判断独立心跳是否已经确认当前执行权失效。 */
        public boolean isLeaseLost() {
            return leaseLost.get();
        }

        /** 停止当前任务的心跳刷新，任务终态或异常退出时调用。 */
        @Override
        public void close() {
            subscription.dispose();
        }
    }
}
