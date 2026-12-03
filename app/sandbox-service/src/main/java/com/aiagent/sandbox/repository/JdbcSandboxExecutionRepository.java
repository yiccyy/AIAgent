package com.aiagent.sandbox.repository;

import com.aiagent.sandbox.domain.SandboxExecution;
import com.aiagent.sandbox.domain.SandboxExecutionStatus;
import com.aiagent.sandbox.domain.SandboxLanguage;
import com.aiagent.sandbox.domain.SandboxRunResult;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 使用原子插入和条件更新保证幂等创建、多实例领取及状态终结。 */
@Repository
public class JdbcSandboxExecutionRepository implements SandboxExecutionRepository {

    private static final String SELECT_COLUMNS = """
        execution_id, tenant_id, idempotency_key, request_hash, language, source_code,
        timeout_seconds, status, container_name, exit_code, standard_output, standard_error,
        failure_reason, cancel_requested, container_removed, worker_id, lease_until,
        created_at, started_at, finished_at
        """;

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    public JdbcSandboxExecutionRepository(
        JdbcTemplate jdbcTemplate, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
    }

    /** 1、依靠唯一键原子创建任务；2、冲突时读取原任务，避免先查后插的并发竞态。 */
    @Override
    public SandboxExecution createOrGet(SandboxExecution execution) {
        String sql = """
            INSERT INTO sandbox_execution (
                execution_id, tenant_id, idempotency_key, request_hash, language, source_code,
                timeout_seconds, status, container_name, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE execution_id = execution_id
            """;
        jdbcTemplate.update(sql, execution.getExecutionId(), execution.getTenantId(),
            execution.getIdempotencyKey(), execution.getRequestHash(), execution.getLanguage().name(),
            execution.getSourceCode(), execution.getTimeoutSeconds(), execution.getStatus().name(),
            execution.getRuntimeResourceName(), timestamp(execution.getCreatedAt()));
        return findByKey(execution.getTenantId(), execution.getIdempotencyKey())
            .orElseThrow(() -> new IllegalStateException("沙箱任务创建后无法读取"));
    }

    @Override
    public Optional<SandboxExecution> findById(String executionId) {
        String sql = "SELECT " + SELECT_COLUMNS + " FROM sandbox_execution WHERE execution_id = ?";
        return queryOne(sql, executionId);
    }

    @Override
    public long countWaiting() {
        Long count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM sandbox_execution WHERE status = 'PENDING'", Long.class);
        return count == null ? 0L : count;
    }

    /**
     * 从数据库任务队列领取一个任务；
     * 条件更新保证同一时刻只有一个实例持有有效租约。
     */
    @Override
    public Optional<SandboxExecution> claimNext(String workerId, Duration leaseDuration) {
        Instant now = clock.instant();
        String querySql = """
            SELECT execution_id FROM sandbox_execution
            WHERE status = 'PENDING' OR (status = 'RUNNING' AND lease_until < ?)
            ORDER BY created_at LIMIT 10
            """;
        List<String> candidates = jdbcTemplate.queryForList(querySql, String.class, timestamp(now));
        for (String executionId : candidates) {
            if (claim(executionId, workerId, now, leaseDuration)) {
                return findById(executionId);
            }
        }
        return Optional.empty();
    }

    @Override
    public boolean renewLease(String executionId, String workerId, Duration leaseDuration) {
        String sql = """
            UPDATE sandbox_execution SET lease_until = ?
            WHERE execution_id = ? AND status = 'RUNNING' AND worker_id = ?
            """;
        return jdbcTemplate.update(sql, timestamp(clock.instant().plus(leaseDuration)),
            executionId, workerId) == 1;
    }

    @Override
    public void releaseLease(String executionId, String workerId) {
        String sql = """
            UPDATE sandbox_execution SET lease_until = ?
            WHERE execution_id = ? AND status = 'RUNNING' AND worker_id = ?
            """;
        jdbcTemplate.update(sql, timestamp(clock.instant()), executionId, workerId);
    }

    @Override
    public boolean isCancelRequested(String executionId) {
        Boolean value = jdbcTemplate.queryForObject(
            "SELECT cancel_requested FROM sandbox_execution WHERE execution_id = ?",
            Boolean.class, executionId);
        return Boolean.TRUE.equals(value);
    }

    /** PENDING 任务直接终结；RUNNING 任务设置取消标记，由持有租约的工作线程停止容器。 */
    @Override
    public SandboxExecution requestCancel(String executionId) {
        Instant now = clock.instant();
        String pendingSql = """
            UPDATE sandbox_execution
            SET status = 'CANCELLED', cancel_requested = TRUE, finished_at = ?
            WHERE execution_id = ? AND status = 'PENDING'
            """;
        jdbcTemplate.update(pendingSql, timestamp(now), executionId);
        String runningSql = """
            UPDATE sandbox_execution SET cancel_requested = TRUE
            WHERE execution_id = ? AND status = 'RUNNING'
            """;
        jdbcTemplate.update(runningSql, executionId);
        return findById(executionId).orElseThrow(() ->
            new IllegalArgumentException("沙箱任务不存在: " + executionId));
    }

    /** 只有当前租约持有者能够写入最终结果，防止过期工作线程覆盖恢复结果。 */
    @Override
    public boolean complete(String executionId, String workerId, SandboxRunResult result) {
        String sql = """
            UPDATE sandbox_execution
            SET status = ?, exit_code = ?, standard_output = ?, standard_error = ?,
                failure_reason = ?, finished_at = ?, lease_until = NULL
            WHERE execution_id = ? AND status = 'RUNNING' AND worker_id = ?
            """;
        return jdbcTemplate.update(sql, result.getStatus().name(), result.getExitCode(),
            result.getStandardOutput(), result.getStandardError(), result.getFailureReason(),
            timestamp(clock.instant()), executionId, workerId) == 1;
    }

    @Override
    public List<SandboxExecution> findCleanupCandidates(int limit) {
        String sql = "SELECT " + SELECT_COLUMNS + " FROM sandbox_execution "
            + "WHERE status IN ('SUCCESS','FAILED','TIMED_OUT','CANCELLED','REJECTED','UNKNOWN') "
            + "AND container_removed = FALSE ORDER BY finished_at LIMIT ?";
        return jdbcTemplate.query(sql, this::mapExecution, limit);
    }

    @Override
    public void markRuntimeResourceRemoved(String executionId) {
        jdbcTemplate.update("UPDATE sandbox_execution SET container_removed = TRUE WHERE execution_id = ?",
            executionId);
    }

    private Optional<SandboxExecution> findByKey(String tenantId, String idempotencyKey) {
        String sql = "SELECT " + SELECT_COLUMNS
            + " FROM sandbox_execution WHERE tenant_id = ? AND idempotency_key = ?";
        return queryOne(sql, tenantId, idempotencyKey);
    }

    private Optional<SandboxExecution> queryOne(String sql, Object... arguments) {
        List<SandboxExecution> executions = jdbcTemplate.query(sql, this::mapExecution, arguments);
        return executions.stream().findFirst();
    }

    private boolean claim(String executionId, String workerId, Instant now, Duration leaseDuration) {
        String sql = """
            UPDATE sandbox_execution
            SET status = 'RUNNING', worker_id = ?, started_at = COALESCE(started_at, ?), lease_until = ?
            WHERE execution_id = ?
              AND (status = 'PENDING' OR (status = 'RUNNING' AND lease_until < ?))
            """;
        return jdbcTemplate.update(sql, workerId, timestamp(now), timestamp(now.plus(leaseDuration)),
            executionId, timestamp(now)) == 1;
    }

    private SandboxExecution mapExecution(ResultSet resultSet, int rowNumber) throws SQLException {
        SandboxExecution execution = new SandboxExecution();
        execution.setExecutionId(resultSet.getString("execution_id"));
        execution.setTenantId(resultSet.getString("tenant_id"));
        execution.setIdempotencyKey(resultSet.getString("idempotency_key"));
        execution.setRequestHash(resultSet.getString("request_hash"));
        execution.setLanguage(SandboxLanguage.valueOf(resultSet.getString("language")));
        execution.setSourceCode(resultSet.getString("source_code"));
        execution.setTimeoutSeconds(resultSet.getInt("timeout_seconds"));
        execution.setStatus(SandboxExecutionStatus.valueOf(resultSet.getString("status")));
        execution.setRuntimeResourceName(resultSet.getString("container_name"));
        execution.setExitCode((Integer) resultSet.getObject("exit_code"));
        execution.setStandardOutput(resultSet.getString("standard_output"));
        execution.setStandardError(resultSet.getString("standard_error"));
        execution.setFailureReason(resultSet.getString("failure_reason"));
        execution.setCancelRequested(resultSet.getBoolean("cancel_requested"));
        execution.setRuntimeResourceRemoved(resultSet.getBoolean("container_removed"));
        execution.setWorkerId(resultSet.getString("worker_id"));
        execution.setLeaseUntil(instant(resultSet.getTimestamp("lease_until")));
        execution.setCreatedAt(instant(resultSet.getTimestamp("created_at")));
        execution.setStartedAt(instant(resultSet.getTimestamp("started_at")));
        execution.setFinishedAt(instant(resultSet.getTimestamp("finished_at")));
        return execution;
    }

    private Timestamp timestamp(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }

    private Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }
}
