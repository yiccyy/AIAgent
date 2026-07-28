package com.aiagent.agent;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 验证 Agent 服务能够独立装配 Spring 上下文。
 */
@SpringBootTest
class AgentServiceApplicationTests {

    @Test
    void contextLoads() {
        // 上下文成功启动即表示最小模块配置有效。
    }
}
