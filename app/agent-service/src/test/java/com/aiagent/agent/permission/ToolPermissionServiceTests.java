package com.aiagent.agent.permission;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.properties.PermissionExecutionProperties;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.model.ToolCall;
import com.aiagent.agent.tool.model.ToolErrorType;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 验证授权在执行前完成，用户身份、服务范围和工具结果始终关联原调用。 */
class ToolPermissionServiceTests {

    private final UserRequestContext user = new UserRequestContext("tenant", "alice");
    private final CompanyPermissionClient client = mock(CompanyPermissionClient.class);
    private final PermissionSetCache cache = mock(PermissionSetCache.class);
    private PermissionExecutor executor;
    private ToolPermissionService service;

    /** 使用真实权限线程池验证隔离，不让测试绕过执行边界。 */
    @BeforeEach
    void setUp() {
        SimpleMeterRegistry metrics = new SimpleMeterRegistry();
        executor = new PermissionExecutor(new PermissionExecutionProperties(), metrics);
        service = new ToolPermissionService(executor, new ToolServiceScopeResolver(client),
            cache, new ObjectMapper(), metrics);
    }

    /** 释放每例独立线程池。 */
    @AfterEach
    void close() {
        executor.close();
    }

    /** 混合允许、拒绝和故障时，保持原顺序并继续校验后续工具。 */
    @Test
    void shouldIsolateDeniedAndUnavailableCalls() {
        when(cache.containsAll(user, Set.of("order"))).thenReturn(true);
        when(cache.containsAll(user, Set.of("payment"))).thenReturn(false);
        when(cache.containsAll(user, Set.of("stock"))).thenThrow(new PermissionUnavailableException("测试故障"));
        var plans = service.authorize(user, List.of(plan("1", "query_log", "{\"app_id\":\"payment\"}"),
            plan("2", "query_log", "{\"app_id\":\"stock\"}"),
            plan("3", "query_moni", "{\"app_id\":\"order\"}")));
        assertThat(plans).extracting(value -> value.toolCall().id()).containsExactly("1", "2", "3");
        assertThat(plans.get(0).rejectionType()).isEqualTo(ToolErrorType.PERMISSION_DENIED);
        assertThat(plans.get(1).rejectionType()).isEqualTo(ToolErrorType.PERMISSION_CHECK_UNAVAILABLE);
        assertThat(plans.get(2).isExecutable()).isTrue();
    }

    /** 可信身份只进入 MCP 元数据；执行器也不能替换已经检查的参数。 */
    @Test
    void shouldFreezeIdentityAndArguments() {
        AtomicReference<Map<String, Object>> received = new AtomicReference<>();
        AtomicReference<String> arguments = new AtomicReference<>();
        ToolCall call = new ToolCall("call", "function", "query_log", "{\"app_id\":\"order\"}");
        var prepared = PreparedToolExecution.executable(call, (value, context) -> {
            received.set(context);
            arguments.set(value);
            return "{}";
        }, call.arguments(), "schema");
        when(cache.containsAll(user, Set.of("order"))).thenReturn(true);
        var allowed = service.authorize(user, List.of(prepared)).get(0);
        assertThat(received.get()).isNull();
        allowed.invocationTarget().invoke("{\"app_id\":\"other\"}", Map.of("userId", "forged", "toolCallId", "call"));
        assertThat(received.get()).containsEntry("userId", "alice").containsEntry("tenantId", "tenant")
            .containsEntry("toolCallId", "call");
        assertThat(arguments.get()).isEqualTo(call.arguments());
    }

    /** 无身份、身份注入、未知工具和缺少目标都不能回退成默认放行。 */
    @Test
    void shouldRejectMissingIdentityAndUnregisteredScope() {
        assertThat(service.authorize(null, List.of(plan("1", "getCurrentTime", "{}"))).get(0).rejectionType())
            .isEqualTo(ToolErrorType.PERMISSION_DENIED);
        var plans = service.authorize(user, List.of(plan("2", "query_log", "{\"app_id\":\"*\"}"),
            plan("3", "query_log", "{\"app_id\":\"order\",\"userId\":\"admin\"}"),
            plan("4", "new_tool", "{\"app_id\":\"order\"}"), plan("5", "query_log", "{}")));
        assertThat(plans).extracting(PreparedToolExecution::rejectionType).containsExactly(
            ToolErrorType.INVALID_ARGUMENTS, ToolErrorType.INVALID_ARGUMENTS,
            ToolErrorType.PERMISSION_CHECK_UNAVAILABLE, ToolErrorType.INVALID_ARGUMENTS);
        verify(cache, never()).containsAll(any(), any());
    }

    /** 多服务日志必须全部授权；集群查询使用可信归属而不是模型声称的 appid。 */
    @Test
    void shouldResolveActualResourceAndCheckEveryService() {
        when(client.resolveAppIds(eq(user), eq("query_redis_value_by_redis_key"), any()))
            .thenReturn(Set.of("secret"));
        when(cache.containsAll(user, Set.of("order", "payment"))).thenReturn(false);
        when(cache.containsAll(user, Set.of("secret"))).thenReturn(false);
        var plans = service.authorize(user, List.of(
            plan("1", "query_log_list_by_tracelog", "{\"app_ids\":[\"order\",\"payment\"],\"trace_id\":\"trace\"}"),
            plan("2", "query_redis_value_by_redis_key", "{\"cluster_id\":1,\"app_id\":\"order\"}")));
        assertThat(plans).allMatch(value -> value.rejectionType() == ToolErrorType.PERMISSION_DENIED);
        verify(cache).containsAll(user, Set.of("order", "payment"));
        verify(cache).containsAll(user, Set.of("secret"));
    }

    /** 纯计算工具显式免服务授权，已有参数拒绝原样保留。 */
    @Test
    void shouldKeepExistingRejectionsAndAllowDeclaredUtility() {
        var rejected = PreparedToolExecution.rejected(new ToolCall("1", "function", "query_log", "{}"),
            ToolErrorType.CALL_LIMIT_EXCEEDED);
        var plans = service.authorize(user, List.of(rejected, plan("2", "calculateTimeRange", "{}")));
        assertThat(plans.get(0)).isSameAs(rejected);
        assertThat(plans.get(1).isExecutable()).isTrue();
        verify(cache, never()).containsAll(any(), any());
    }

    /** 构造已通过参数阶段的计划；任何提前执行都会让测试立即失败。 */
    private PreparedToolExecution plan(String id, String name, String arguments) {
        return PreparedToolExecution.executable(new ToolCall(id, "function", name, arguments), (value, context) -> {
            throw new AssertionError("权限检查期间不应执行业务工具");
        }, arguments, "schema");
    }
}
