package com.aiagent.agent.task.scheduler;

import com.aiagent.agent.task.event.AgentTaskEvent;
import com.aiagent.agent.task.event.TaskEventService;
import com.aiagent.agent.task.service.AgentTaskPersistenceService;
import com.aiagent.agent.task.service.AgentTaskQueryService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

/**
 * 定期结束执行实例已经失联的后台任务。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UnresponsiveTaskScheduler {

    private final AgentTaskQueryService taskQueryService;
    private final AgentTaskPersistenceService taskPersistenceService;
    private final TaskEventService taskEventService;

    /**
     * 检查步骤：1、查询心跳超时任务；2、在事务中再次确认并标记失败；
     * 3、写入可继续读取的失败事件，不重复执行任何工具。
     */
    @Scheduled(
        initialDelayString = "${app.task.unresponsive-check-initial-delay}",
        fixedDelayString = "${app.task.unresponsive-check-interval}"
    )
    public void checkUnresponsiveTasks() {
        taskQueryService.findUnresponsiveTasks().flatMapMany(Flux::fromIterable)
            .concatMap(task -> taskPersistenceService.failUnresponsiveTask(task.getId())
                .filter(Boolean.TRUE::equals)
                .flatMap(changed -> taskEventService.appendEvent(task.getId(),
                    AgentTaskEvent.taskFailed(task.getId(), "TASK_HEARTBEAT_TIMEOUT",
                        "任务执行实例已失联，请重试"))))
            .subscribe(event -> log.warn("已结束失联任务，taskId={}", event.event().getTaskId()),
                exception -> log.error("处理失联任务失败", exception));
    }
}
