package com.aiagent.agent.observability.management;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import lombok.Data;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 独立管理入口：所有业务查询必须从服务端会话取得授权租户。 */
@RestController
@RequestMapping("/api/management/observability")
@ConditionalOnProperty(name = "app.observability.enabled", havingValue = "true")
public class ObservationController {
    private final ObservationAuthService auth;
    private final ObservationQueryExecutor executor;
    private final ObservationTaskRepository tasks;
    private final ObservationMetricRepository metrics;
    private final ObservationQualityRepository quality;
    private final ObservationHealthService health;
    private final ObservationProperties properties;
    private ObservationReadCache cache;

    /** 装配本组件需要的可信配置与数据访问依赖。 */
    public ObservationController(ObservationAuthService auth, ObservationQueryExecutor executor,
        ObservationTaskRepository tasks, ObservationMetricRepository metrics, ObservationQualityRepository quality,
        ObservationHealthService health, ObservationProperties properties) {
        this.auth = auth;
        this.executor = executor;
        this.tasks = tasks;
        this.metrics = metrics;
        this.quality = quality;
        this.health = health;
        this.properties = properties;
    }

    /** setter 保留既有测试构造；实际应用注入有界聚合缓存，鉴权和审计始终位于缓存外。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCache(ObservationReadCache cache) {
        this.cache = cache;
    }

    /** 登录不接受业务身份头；原始会话只进入 HttpOnly Cookie。 */
    @PostMapping("/session")
    public ResponseEntity<?> login(@Valid @RequestBody LoginRequest body, HttpServletRequest request) {
        Map<String, Object> session = new LinkedHashMap<>(execute(request, false, false,
            ignored -> auth.login(body.getUsername(), body.getPassword(), request)));
        String token = session.remove("cookieToken").toString();
        return response(request, session, cookie(token, request, false).toString());
    }

    /** 页面刷新从服务端恢复会话，浏览器不在本地存储密码和会话令牌。 */
    @GetMapping("/session")
    public ResponseEntity<?> session(HttpServletRequest request) {
        return read(request, admin -> auth.current(request, admin));
    }

    /** 撤销数据库会话并用同一路径删除 Cookie。 */
    @DeleteMapping("/session")
    public ResponseEntity<?> logout(HttpServletRequest request) {
        execute(request, true, true, admin -> {
            auth.logout(admin);
            return true;
        });
        return response(request, Map.of("revoked", true), cookie("", request, true).toString());
    }

    /** 读取授权租户的总览、样本数与各来源完整度。 */
    @GetMapping("/overview")
    public ResponseEntity<?> overview(@RequestParam Map<String, String> input, HttpServletRequest request) {
        return read(request, admin -> cached(admin, "overview", input, () -> metrics.overview(admin, input)));
    }

    /** 按固定时间桶读取任务趋势，不向前端下发全量任务聚合。 */
    @GetMapping("/trends")
    public ResponseEntity<?> trends(@RequestParam Map<String, String> input, HttpServletRequest request) {
        return read(request, admin -> cached(admin, "trends", input, () -> metrics.trends(admin, input)));
    }

    /** 在授权租户内按固定排序键分页读取任务。 */
    @GetMapping("/tasks")
    public ResponseEntity<?> tasks(@RequestParam Map<String, String> input, HttpServletRequest request) {
        return read(request, admin -> tasks.tasks(admin, input));
    }

    /** 读取有界任务元数据与各类明细首项。 */
    @GetMapping("/tasks/{taskId}")
    public ResponseEntity<?> task(@PathVariable String taskId, HttpServletRequest request) {
        return read(request, admin -> tasks.detail(admin, taskId));
    }

    /** 读取轻量任务摘要，避免首次进入就拉取所有分类明细。 */
    @GetMapping("/tasks/{taskId}/summary")
    public ResponseEntity<?> summary(@PathVariable String taskId, HttpServletRequest request) {
        return read(request, admin -> tasks.summary(admin, taskId));
    }

    /** 统一时间线仍通过相同鉴权、审计和有界查询执行入口。 */
    @GetMapping("/tasks/{taskId}/timeline")
    public ResponseEntity<?> timeline(@PathVariable String taskId, @RequestParam Map<String, String> input,
        HttpServletRequest request) {
        return read(request, admin -> tasks.timeline(admin, taskId, input));
    }

    /** 读取指定类型明细，工具列表还可以按已关联批次筛选。 */
    @GetMapping("/tasks/{taskId}/records")
    public ResponseEntity<?> records(@PathVariable String taskId, @RequestParam Map<String, String> input,
        HttpServletRequest request) {
        return read(request, admin -> tasks.records(admin, taskId, input));
    }

    /** 仅返回事件类型、关联标识与投递状态，不返回事件正文。 */
    @GetMapping("/tasks/{taskId}/events")
    public ResponseEntity<?> events(@PathVariable String taskId, @RequestParam Map<String, String> input,
        HttpServletRequest request) {
        Map<String, String> parameters = new LinkedHashMap<>(input);
        parameters.put("kind", "EVENT");
        return read(request, admin -> tasks.records(admin, taskId, parameters));
    }

    /** 读取当前有效人工反馈及乐观锁版本。 */
    @GetMapping("/tasks/{taskId}/feedback")
    public ResponseEntity<?> feedback(@PathVariable String taskId, HttpServletRequest request) {
        return read(request, admin -> quality.current(admin, taskId));
    }

    /** 反馈写入具有版本冲突检测，重复提交不能静默覆盖其他修改。 */
    @PutMapping("/tasks/{taskId}/feedback")
    public ResponseEntity<?> feedback(@PathVariable String taskId, @Valid @RequestBody FeedbackRequest body,
        HttpServletRequest request) {
        Object result = execute(request, true, true, admin -> {
            Object saved = quality.feedback(admin, taskId, body.getLabel(), body.getExpectedVersion());
            if (cache != null) {
                cache.invalidateTenant(admin.getTenantId());
            }
            return saved;
        });
        return response(request, result, null);
    }

    /** 分页读取只追加的反馈修改历史。 */
    @GetMapping("/tasks/{taskId}/feedback/history")
    public ResponseEntity<?> history(@PathVariable String taskId, @RequestParam Map<String, String> input,
        HttpServletRequest request) {
        return read(request, admin -> quality.list(admin, "history", taskId, input));
    }

    /** 按反馈创建窗口读取当前人工标签，不覆写模型判断。 */
    @GetMapping("/feedback")
    public ResponseEntity<?> feedback(@RequestParam Map<String, String> input, HttpServletRequest request) {
        return read(request, admin -> quality.list(admin, "feedback", null, input));
    }

    /** 分页读取经过来源和租户核验的评测运行。 */
    @GetMapping("/evaluations")
    public ResponseEntity<?> evaluations(@RequestParam Map<String, String> input, HttpServletRequest request) {
        return read(request, admin -> quality.list(admin, "evaluations", null, input));
    }

    /** 评测运行和样本均受管理会话租户约束，不复用内部评测追踪接口。 */
    @GetMapping("/evaluations/{runId}")
    public ResponseEntity<?> evaluation(@PathVariable String runId, HttpServletRequest request) {
        return read(request, admin -> quality.evaluation(admin, runId));
    }

    /** 样本使用有界游标分页，只展示已导入的有限结果字段。 */
    @GetMapping("/evaluations/{runId}/samples")
    public ResponseEntity<?> samples(@PathVariable String runId, @RequestParam Map<String, String> input,
        HttpServletRequest request) {
        return read(request, admin -> quality.samples(admin, runId, input));
    }

    /** 分用途、模型、币种和首次价格快照汇总已知用量。 */
    @GetMapping("/usage")
    public ResponseEntity<?> usage(@RequestParam Map<String, String> input, HttpServletRequest request) {
        return read(request, admin -> cached(admin, "usage", input, () -> quality.usage(admin, input)));
    }

    /** 检测固定组件地址的可用性，不接受浏览器指定探测目标。 */
    @GetMapping("/health")
    public ResponseEntity<?> health(HttpServletRequest request) {
        return read(request, admin -> health.check());
    }

    /** 每个读取入口共用鉴权和审计，后续增加接口不能遗漏权限边界。 */
    private ResponseEntity<?> read(HttpServletRequest request, Function<ObservationAdmin, Object> operation) {
        return response(request, execute(request, true, false, operation), null);
    }

    /** 请求编号先于入队生成，排队拒绝或超时仍可与异常处理中的审计关联。 */
    private <T> T execute(HttpServletRequest request, boolean authenticated, boolean write,
        Function<ObservationAdmin, T> operation) {
        ObservationRequestAudit.requestId(request);
        return executor.execute(() -> executeAudited(request, authenticated, write, operation));
    }

    /** 鉴权失败也进入同一审计边界；所有查询参数按白名单规范摘要，不读取正文。 */
    private <T> T executeAudited(HttpServletRequest request, boolean authenticated, boolean write,
        Function<ObservationAdmin, T> operation) {
        ObservationAdmin admin = null;
        try {
            if (authenticated) {
                admin = auth.require(request);
            }
            if (write) {
                auth.requireWrite(request, admin);
            }
            T result = operation.apply(admin);
            auth.auditRequest(admin, request, "SUCCEEDED");
            return result;
        } catch (ObservationException exception) {
            auth.auditRequest(admin, request, ObservationRequestAudit.result(exception.getStatus()));
            throw exception;
        } catch (RuntimeException exception) {
            auth.auditRequest(admin, request, "UNAVAILABLE");
            throw exception;
        }
    }

    /** 仅总览、趋势和用量允许短时缓存，其他管理读取仍访问事实来源。 */
    private Object cached(ObservationAdmin admin, String resource, Map<String, String> input, Supplier<Object> loader) {
        return cache == null ? loader.get() : cache.read(admin, resource, input, loader);
    }

    /** 统一禁止管理响应缓存，并只在登录退出时设置管理Cookie。 */
    private ResponseEntity<Object> response(HttpServletRequest request, Object body, String cookieValue) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
            .header("X-Content-Type-Options", "nosniff")
            .header("X-Request-Id", ObservationRequestAudit.requestId(request));
        if (cookieValue != null) {
            builder.header(HttpHeaders.SET_COOKIE, cookieValue);
        }
        return builder.body(body);
    }

    /** 管理会话限定代理路径和严格同站策略，HTTPS时启用安全属性。 */
    private ResponseCookie cookie(String value, HttpServletRequest request, boolean delete) {
        return ResponseCookie.from(ObservationAuthService.COOKIE, value).httpOnly(true).sameSite("Strict")
            .secure(request.isSecure()).path(ObservationAuthService.COOKIE_PATH)
            .maxAge(delete ? java.time.Duration.ZERO : properties.getSessionLifetime()).build();
    }

    @Data
    public static class LoginRequest {
        @NotBlank
        @Size(max = 64)
        private String username;
        @NotBlank
        @Size(max = 256)
        private String password;
    }

    @Data
    public static class FeedbackRequest {
        @NotBlank
        @Size(max = 32)
        private String label;
        @jakarta.validation.constraints.Min(0)
        private int expectedVersion;
    }
}
