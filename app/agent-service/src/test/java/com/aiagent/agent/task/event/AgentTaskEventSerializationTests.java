package com.aiagent.agent.task.event;

import static org.assertj.core.api.Assertions.assertThat;

import com.aiagent.agent.task.enums.TaskOutcome;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/** 验证不携带 claims 的终态事件可以在数据库和 Redis 之间往返。 */
class AgentTaskEventSerializationTests {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldRoundTripCompletedEventWithoutClaims() {
        // 1、构造自然语言完成事件；2、执行序列化和反序列化；3、确认终态协议不再暴露 claims。
        AgentTaskEvent source = AgentTaskEvent.taskCompleted("task-1", "排查完成", 5,
            List.of(), 120L, TaskOutcome.RESOLVED, null);

        String json = objectMapper.writeValueAsString(source);
        AgentTaskEvent restored = objectMapper.readValue(json, AgentTaskEvent.class);

        assertThat(restored.getType()).isEqualTo(AgentTaskEventType.TASK_COMPLETED);
        assertThat(restored.getAnswer()).isEqualTo("排查完成");
        assertThat(json).doesNotContain("answerClaims");
    }

    @Test
    void shouldReadLegacyTerminalEventWithoutClaimsField() throws Exception {
        // 1、读取改造前带 claims 的历史事件；2、忽略已废弃字段；3、确认历史终态仍可恢复。
        String legacyJson = "{\"type\":\"TASK_COMPLETED\",\"taskId\":\"task-1\","
            + "\"answer\":\"历史回答\",\"answerClaims\":[{\"text\":\"历史断言\"}]}";

        AgentTaskEvent restored = objectMapper.readValue(legacyJson, AgentTaskEvent.class);

        assertThat(restored.getType()).isEqualTo(AgentTaskEventType.TASK_COMPLETED);
        assertThat(restored.getAnswer()).isEqualTo("历史回答");
    }
}
