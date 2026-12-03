package com.aiagent.agent.task.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.aiagent.agent.task.api.CreateTaskRequest;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

/** 验证幂等请求指纹覆盖影响任务含义的全部参数。 */
class TaskRequestHashTests {

    @Test
    void shouldKeepSameRequestHashAndRejectDifferentParameters() {
        String requestTimezone = ZoneId.systemDefault().getId();
        CreateTaskRequest original = new CreateTaskRequest("检查服务", null, requestTimezone,
            LocalDateTime.of(2026, 1, 1, 0, 0), null, "CONTINUE", "problem-1");
        CreateTaskRequest same = new CreateTaskRequest(" 检查服务 ", null, requestTimezone,
            LocalDateTime.of(2026, 1, 1, 0, 0), null, "CONTINUE", "problem-1");
        CreateTaskRequest changedProblem = new CreateTaskRequest("检查服务", null, requestTimezone,
            LocalDateTime.of(2026, 1, 1, 0, 0), null, "CONTINUE", "problem-2");
        CreateTaskRequest changedTime = new CreateTaskRequest("检查服务", null, requestTimezone,
            LocalDateTime.of(2026, 1, 1, 0, 1), null, "CONTINUE", "problem-1");

        assertThat(TaskRequestHash.calculate(same)).isEqualTo(TaskRequestHash.calculate(original));
        assertThat(TaskRequestHash.calculate(changedProblem)).isNotEqualTo(TaskRequestHash.calculate(original));
        assertThat(TaskRequestHash.calculate(changedTime)).isNotEqualTo(TaskRequestHash.calculate(original));
    }
}
