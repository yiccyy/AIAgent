package com.aiagent.mcp.tool.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 通过唯一键和条件更新保证多实例 MCP 工具调用只有一个当前执行者。 */
@Repository
public class McpToolExecutionRepository {

    private final JdbcTemplate jdbcTemplate;

    /** 使用 MCP 独立数据库连接管理工具执行记录。 */
    public McpToolExecutionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 先插入 PENDING；只有后续条件更新成功的请求可以调用工具。 */
    public boolean create(String key, String toolName, String requestHash, String ownerId,
        Instant now, Instant leaseUntil) {
        String sql = """
            INSERT INTO mcp_tool_execution (idempotency_key, tool_name, request_hash, status,
                owner_id, lease_until, created_at, updated_at)
            VALUES (?, ?, ?, 'PENDING', ?, ?, ?, ?)
            """;
        try {
            jdbcTemplate.update(sql, key, toolName, requestHash, ownerId, time(leaseUntil), time(now), time(now));
            return true;
        } catch (DuplicateKeyException exception) {
            return false;
        }
    }

    /** 读取已有执行记录，供重复请求校验参数并取得结果。 */
    public McpToolExecutionEntity find(String key) {
        String sql = """
            SELECT idempotency_key, tool_name, request_hash, status, result_json,
                result_error, owner_id, lease_until FROM mcp_tool_execution WHERE idempotency_key = ?
            """;
        List<McpToolExecutionEntity> records = jdbcTemplate.query(sql, this::map, key);
        return records.isEmpty() ? null : records.get(0);
    }

    /** 原执行者失联或结果未知时，通过旧执行者标识原子接管。 */
    public boolean claim(String key, String oldOwnerId, String newOwnerId, Instant now, Instant leaseUntil) {
        String sql = """
            UPDATE mcp_tool_execution SET status = 'RUNNING', owner_id = ?, lease_until = ?,
                result_json = NULL, result_error = FALSE, completed_at = NULL, updated_at = ?
            WHERE idempotency_key = ? AND owner_id = ?
              AND (status IN ('PENDING', 'UNKNOWN') OR (status = 'RUNNING' AND lease_until < ?))
            """;
        return jdbcTemplate.update(sql, newOwnerId, time(leaseUntil), time(now), key,
            oldOwnerId, time(now)) == 1;
    }

    /** 只允许当前执行者把 RUNNING 写为终态，旧实例的迟到结果不能覆盖新结果。 */
    public boolean complete(String key, String ownerId, String status, String resultJson,
        boolean resultError, Instant now) {
        String sql = """
            UPDATE mcp_tool_execution SET status = ?, result_json = ?, result_error = ?,
                completed_at = ?, updated_at = ?
            WHERE idempotency_key = ? AND owner_id = ? AND status = 'RUNNING'
            """;
        return jdbcTemplate.update(sql, status, resultJson, resultError, time(now), time(now),
            key, ownerId) == 1;
    }

    /** 将数据库行转为不可变执行快照。 */
    private McpToolExecutionEntity map(ResultSet resultSet, int rowNumber) throws SQLException {
        return new McpToolExecutionEntity(resultSet.getString("idempotency_key"),
            resultSet.getString("tool_name"), resultSet.getString("request_hash"),
            resultSet.getString("status"), resultSet.getString("result_json"),
            resultSet.getBoolean("result_error"), resultSet.getString("owner_id"),
            resultSet.getTimestamp("lease_until").toInstant());
    }

    /** 将绝对时间转换为 JDBC 时间参数。 */
    private Timestamp time(Instant instant) {
        return Timestamp.from(instant);
    }
}
