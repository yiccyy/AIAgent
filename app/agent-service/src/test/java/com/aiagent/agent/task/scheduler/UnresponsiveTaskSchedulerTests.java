package com.aiagent.agent.task.scheduler;

import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.event.TaskEventService;
import com.aiagent.agent.task.service.AgentTaskPersistenceService;
import com.aiagent.agent.task.service.AgentTaskQueryService;
import com.aiagent.agent.task.service.TaskExecutionRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 验证服务启动补扫能够及时收口已经失联的任务。 */
class UnresponsiveTaskSchedulerTests {

    @Test
    void shouldRecoverUnresponsiveTasksImmediatelyAfterApplicationReady() {
        // 1、准备一条已被数据库确认失联的任务；2、触发启动补扫；
        // 3、验证取消本地执行并发布终态事件。
        AgentTaskQueryService queryService = mock(AgentTaskQueryService.class);
        AgentTaskPersistenceService persistenceService = mock(AgentTaskPersistenceService.class);
        TaskEventService eventService = mock(TaskEventService.class);
        TaskExecutionRegistry executionRegistry = mock(TaskExecutionRegistry.class);
        AgentTaskEntity task = new AgentTaskEntity();
        task.setId("task-1");
        when(queryService.findUnresponsiveTasks()).thenReturn(List.of(task));
        when(persistenceService.failUnresponsiveTask("task-1")).thenReturn(true);

        UnresponsiveTaskScheduler scheduler = new UnresponsiveTaskScheduler(queryService, persistenceService,
            eventService, executionRegistry);

        scheduler.recoverUnresponsiveTasksAtStartup();

        verify(executionRegistry).cancel("task-1");
        verify(eventService).appendTerminalEvent(eq("task-1"), any());
        assertThat(queryService.findUnresponsiveTasks()).hasSize(1);
    }
}
