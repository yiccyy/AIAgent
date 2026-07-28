package com.aiagent.mcp;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 验证 MCP 模块能够独立装配 Spring 上下文。
 */
@SpringBootTest
class McpServerApplicationTests {

    @Test
    void contextLoads() {
        // 上下文成功启动即表示最小模块配置有效。
    }
}
