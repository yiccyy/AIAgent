package com.aiagent.sandbox.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.aiagent.sandbox.domain.SandboxExecution;
import com.aiagent.sandbox.domain.SandboxExecutionStatus;
import com.aiagent.sandbox.domain.SandboxLanguage;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 验证数据库唯一约束是沙箱幂等创建的最终正确性边界。 */
class JdbcSandboxExecutionRepositoryTests {

    private JdbcTemplate jdbcTemplate;
    private JdbcSandboxExecutionRepository repository;

    @BeforeEach
    void setUp() {
        DataSource dataSource = new DriverManagerDataSource(
            "jdbc:h2:mem:sandbox;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE", "sa", "");
        jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.execute("DROP TABLE IF EXISTS sandbox_execution");
        jdbcTemplate.execute(schema());
        Clock clock = Clock.fixed(Instant.parse("2026-09-23T00:00:00Z"), ZoneOffset.UTC);
        repository = new JdbcSandboxExecutionRepository(jdbcTemplate, clock);
    }

    @Test
    void shouldKeepSingleExecutionForSameIdempotencyKey() {
        SandboxExecution first = repository.createOrGet(execution("execution-1"));
        SandboxExecution second = repository.createOrGet(execution("execution-2"));

        assertThat(first.getExecutionId()).isEqualTo("execution-1");
        assertThat(second.getExecutionId()).isEqualTo("execution-1");
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM sandbox_execution", Integer.class);
        assertThat(count).isEqualTo(1);
    }

    @Test
    void shouldClaimPendingExecutionOnlyOnce() {
        repository.createOrGet(execution("execution-1"));

        SandboxExecution claimed = repository.claimNext("worker-1", java.time.Duration.ofSeconds(10))
            .orElseThrow();

        assertThat(claimed.getStatus()).isEqualTo(SandboxExecutionStatus.RUNNING);
        assertThat(repository.claimNext("worker-2", java.time.Duration.ofSeconds(10))).isEmpty();
    }

    private SandboxExecution execution(String executionId) {
        SandboxExecution execution = new SandboxExecution();
        execution.setExecutionId(executionId);
        execution.setTenantId("tenant-1");
        execution.setIdempotencyKey("task-1:call-1");
        execution.setRequestHash("a".repeat(64));
        execution.setLanguage(SandboxLanguage.PYTHON);
        execution.setSourceCode("print('ok')");
        execution.setTimeoutSeconds(10);
        execution.setStatus(SandboxExecutionStatus.PENDING);
        execution.setRuntimeResourceName("aiagent-sandbox-" + executionId);
        execution.setCreatedAt(Instant.parse("2026-09-23T00:00:00Z"));
        return execution;
    }

    private String schema() {
        return """
            CREATE TABLE sandbox_execution (
                execution_id VARCHAR(36) PRIMARY KEY,
                tenant_id VARCHAR(64) NOT NULL,
                idempotency_key VARCHAR(160) NOT NULL,
                request_hash CHAR(64) NOT NULL,
                language VARCHAR(32) NOT NULL,
                source_code LONGTEXT NOT NULL,
                timeout_seconds INT NOT NULL,
                status VARCHAR(32) NOT NULL,
                container_name VARCHAR(96) NOT NULL,
                exit_code INT NULL,
                standard_output LONGTEXT NULL,
                standard_error LONGTEXT NULL,
                failure_reason VARCHAR(1024) NULL,
                cancel_requested BOOLEAN NOT NULL DEFAULT FALSE,
                container_removed BOOLEAN NOT NULL DEFAULT FALSE,
                worker_id VARCHAR(64) NULL,
                lease_until TIMESTAMP NULL,
                created_at TIMESTAMP NOT NULL,
                started_at TIMESTAMP NULL,
                finished_at TIMESTAMP NULL,
                CONSTRAINT uk_sandbox_idempotency UNIQUE (tenant_id, idempotency_key),
                CONSTRAINT uk_sandbox_container UNIQUE (container_name)
            )
            """;
    }
}
