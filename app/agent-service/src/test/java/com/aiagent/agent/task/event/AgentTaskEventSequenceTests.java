package com.aiagent.agent.task.event;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/** 验证事件序号经过 Redis JSON 编解码后仍可供前端去重。 */
class AgentTaskEventSequenceTests {

    @Test
    void shouldKeepEventSequenceAfterJsonRoundTrip() {
        ObjectMapper mapper = new ObjectMapper();
        AgentTaskEvent event = AgentTaskEvent.contentDelta("task-1", "回答")
            .toBuilder().eventSequence(7L).build();

        String json = mapper.writeValueAsString(event);
        AgentTaskEvent restored = mapper.readValue(json, AgentTaskEvent.class);

        assertThat(restored.getEventSequence()).isEqualTo(7L);
        assertThat(restored.getContent()).isEqualTo("回答");
    }
}
