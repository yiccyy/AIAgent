package com.aiagent.agent.permission;

import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.tool.model.PreparedToolExecution;
import com.aiagent.agent.tool.model.ToolErrorType;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Harness 权限入口：串行完成本轮所有校验，再交给既有批次屏障并发执行工具。 */
@Service
public class ToolPermissionService {

    private final PermissionExecutor executor;
    private final ToolServiceScopeResolver resolver;
    private final PermissionSetCache cache;
    private final ObjectMapper objectMapper;
    private final MeterRegistry metrics;

    /** 所有依赖集中在权限组件，具体 MCP 工具不重复实现授权查询。 */
    public ToolPermissionService(PermissionExecutor executor, ToolServiceScopeResolver resolver,
        PermissionSetCache cache, ObjectMapper objectMapper, MeterRegistry metrics) {
        this.executor = executor;
        this.resolver = resolver;
        this.cache = cache;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
    }

    /** 按原顺序生成不可变计划，单次拒绝或权限系统异常不会中断本轮其他工具。 */
    public List<PreparedToolExecution> authorize(UserRequestContext user, List<PreparedToolExecution> executions) {
        return executions.stream().map(execution -> authorizeOne(user, execution)).toList();
    }

    /** 1、保留已有拒绝；2、核对可信身份；3、隔离权限调用；4、将失败转换成独立拒绝计划。 */
    private PreparedToolExecution authorizeOne(UserRequestContext user, PreparedToolExecution execution) {
        if (!execution.isExecutable()) {
            return execution;
        }
        if (!PermissionIds.validUser(user)) {
            return reject(execution, ToolErrorType.PERMISSION_DENIED);
        }
        try {
            return executor.execute(() -> check(user, execution));
        } catch (RuntimeException exception) {
            return reject(execution, ToolErrorType.PERMISSION_CHECK_UNAVAILABLE);
        }
    }

    /** 在专用线程中解析范围并检查 Redis，参数不合法与权限依赖故障使用不同结果。 */
    private PreparedToolExecution check(UserRequestContext user, PreparedToolExecution execution) {
        Set<String> appIds;
        try {
            appIds = resolver.resolve(user, execution.toolCall().name(),
                objectMapper.readTree(execution.argumentsJson()));
        } catch (IllegalArgumentException exception) {
            return reject(execution, ToolErrorType.INVALID_ARGUMENTS);
        }
        if (!appIds.isEmpty() && !cache.containsAll(user, appIds)) {
            return reject(execution, ToolErrorType.PERMISSION_DENIED);
        }
        metrics.counter("app.permission.decision", "result", "allowed").increment();
        return bindUser(user, execution);
    }

    /** 身份由服务端闭包冻结并写入 MCP 元数据，模型参数及并发工具均不能修改它。 */
    private PreparedToolExecution bindUser(UserRequestContext user, PreparedToolExecution execution) {
        return PreparedToolExecution.executable(execution.toolCall(), (arguments, context) -> {
            Map<String, Object> trusted = new LinkedHashMap<>(context == null ? Map.of() : context);
            trusted.put("tenantId", user.tenantId());
            trusted.put("userId", user.userId());
            return execution.invocationTarget().invoke(execution.argumentsJson(), Map.copyOf(trusted));
        }, execution.argumentsJson(), execution.schemaHash());
    }

    /** 仅记录有限错误类型，不把用户服务列表或远端异常正文写入模型上下文。 */
    private PreparedToolExecution reject(PreparedToolExecution execution, ToolErrorType type) {
        String result = type.name().toLowerCase(java.util.Locale.ROOT);
        metrics.counter("app.permission.decision", "result", result).increment();
        return PreparedToolExecution.rejected(execution.toolCall(), type);
    }
}
