package com.aiagent.agent.tool.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.client.McpAsyncClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpClientSession;
import java.lang.reflect.Field;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/**
 * 锁定 MCP SDK 2.0.0 的并发请求关联机制，升级依赖时必须重新审查。
 */
class McpClientConcurrencyCompatibilityTests {

    @Test
    void shouldDelegateSyncCallsToConcurrentAsyncSession() throws ReflectiveOperationException {
        // 1、确认同步客户端只包装异步客户端；2、确认待响应请求使用并发映射；
        // 3、确认请求标识使用原子递增，避免同一连接上的并发响应串线。
        Field delegate = McpSyncClient.class.getDeclaredField("delegate");
        Field pendingResponses = McpClientSession.class.getDeclaredField("pendingResponses");
        Field requestCounter = McpClientSession.class.getDeclaredField("requestCounter");

        assertThat(delegate.getType()).isEqualTo(McpAsyncClient.class);
        assertThat(pendingResponses.getType()).isEqualTo(ConcurrentHashMap.class);
        assertThat(requestCounter.getType()).isEqualTo(AtomicLong.class);
    }
}
