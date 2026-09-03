package com.aiagent.agent.context;

import org.springframework.stereotype.Component;

/**
 * 在模型调用前保守估算上下文 Token 数量。
 */
@Component
public class ContextTokenEstimator {

    /**
     * 估算步骤：1. 统计 Unicode 码点；2. 中英文混合按每两个码点一个 Token 保守估算；
     * 3. 增加消息结构开销。
     */
    public int estimateTokens(String content) {
        if (content == null || content.isEmpty()) {
            return 8;
        }
        int codePoints = content.codePointCount(0, content.length());
        return (int) Math.ceil(codePoints / 2.0D) + 8;
    }
}
