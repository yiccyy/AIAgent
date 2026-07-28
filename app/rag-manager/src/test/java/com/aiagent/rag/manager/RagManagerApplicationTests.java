package com.aiagent.rag.manager;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 验证 RAG 管理服务能够独立装配 Spring 上下文。
 */
@SpringBootTest
class RagManagerApplicationTests {

    @Test
    void contextLoads() {
        // 上下文成功启动即表示最小模块配置有效。
    }
}
