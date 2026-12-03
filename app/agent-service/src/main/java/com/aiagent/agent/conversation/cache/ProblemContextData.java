package com.aiagent.agent.conversation.cache;

import com.aiagent.agent.conversation.entity.ConversationEventEntity;
import com.aiagent.agent.conversation.entity.ProblemContextEntity;
import java.util.List;
import lombok.Getter;

/** 一次读取获得的压缩历史和后续事件，二者使用同一个读取上界。 */
@Getter
public class ProblemContextData {
    private final ProblemContextEntity context;
    private final List<ConversationEventEntity> events;
    private final long lastSequence;

    /** 复制事件集合，避免缓存写入期间被调用方修改。 */
    public ProblemContextData(ProblemContextEntity context, List<ConversationEventEntity> events, long lastSequence) {
        this.context = context;
        this.events = List.copyOf(events);
        this.lastSequence = lastSequence;
    }
}
