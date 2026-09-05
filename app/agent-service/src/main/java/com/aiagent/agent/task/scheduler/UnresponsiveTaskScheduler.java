package com.aiagent.agent.task.scheduler;

import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.TaskEventService;
import com.aiagent.agent.task.service.AgentTaskPersistenceService;
import com.aiagent.agent.task.service.AgentTaskQueryService;
import com.aiagent.agent.task.service.TaskExecutionRegistry;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 定期结束执行实例已经失联的排障任务。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UnresponsiveTaskScheduler {

    private final AgentTaskQueryService taskQueryService;
    private final AgentTaskPersistenceService taskPersistenceService;
    private final TaskEventService taskEventService;
    private final TaskExecutionRegistry taskExecutionRegistry;

    /**
     * 检查步骤：1、查询心跳超时任务；2、在事务中再次确认并标记失败；
     * 3、写入可继续读取的失败事件，不重复执行任何工具。
     */
    @Scheduled(
        initialDelayString = "${app.task.unresponsive-check-initial-delay}",
        fixedDelayString = "${app.task.unresponsive-check-interval}"
    )
    public void checkUnresponsiveTasks() {
        try {
            for (var task : taskQueryService.findUnresponsiveTasks()) {
                processUnresponsiveTask(task.getId());
            }
        } catch (RuntimeException exception) {
            log.error("处理失联任务失败", exception);
        }
    }

    /**
     * 服务启动完成后立即补扫一次失联任务，避免等待固定周期导致旧任务长时间停留在
     * RUNNING。
     *
     * <p>执行步骤：1、等待应用完成装配；2、复用定时扫描和二次校验；
     * 3、由数据库完成唯一终态收口。
     * 复用同一入口是为了让启动恢复和周期恢复拥有完全一致的幂等行为。</p>
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverUnresponsiveTasksAtStartup() {
        log.info("开始补扫服务启动前的失联任务");
        checkUnresponsiveTasks();
    }

    /** 单个任务失败只记录并隔离，避免一条异常阻断同批其他任务的失联收口。 */
    private void processUnresponsiveTask(String taskId) {
        try {
            if (!taskPersistenceService.failUnresponsiveTask(taskId)) {
                return;
            }
            // 先由数据库完成唯一终态收口，再中断本机执行，避免旧线程继续调用外部依赖
            // 或回写已经结束的任务。
            boolean localExecutionCancelled = taskExecutionRegistry.cancel(taskId);
            AgentTaskEvent failedEvent = AgentTaskEvent.taskFailed(taskId, "TASK_HEARTBEAT_TIMEOUT",
                "任务执行实例已失联，请重试");
            taskEventService.appendTerminalEvent(taskId, failedEvent);
            log.warn("已结束失联任务，taskId={}，localExecutionCancelled={}", taskId, localExecutionCancelled);
        } catch (RuntimeException exception) {
            log.error("处理单个失联任务失败，taskId={}", taskId, exception);
        }
    }
}
