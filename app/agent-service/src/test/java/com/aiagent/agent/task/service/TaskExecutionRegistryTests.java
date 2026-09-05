package com.aiagent.agent.task.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/** 验证任务执行句柄可以被失联收口流程精准中断。 */
class TaskExecutionRegistryTests {

    @Test
    void shouldCancelOnlyTheRequestedTask() {
        // 1、注册两个任务；2、只取消目标任务；3、验证不会影响其他本地执行。
        TaskExecutionRegistry registry = new TaskExecutionRegistry();
        Future<?> target = mock(Future.class);
        Future<?> other = mock(Future.class);
        when(target.cancel(true)).thenReturn(true);
        registry.register("task-1", target);
        registry.register("task-2", other);

        assertThat(registry.cancel("task-1")).isTrue();

        verify(target).cancel(true);
        verifyNoInteractions(other);
        assertThat(registry.cancel("task-1")).isFalse();
    }
}
