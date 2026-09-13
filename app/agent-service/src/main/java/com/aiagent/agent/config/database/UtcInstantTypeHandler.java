package com.aiagent.agent.config.database;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedJdbcTypes;
import org.apache.ibatis.type.MappedTypes;

/**
 * MySQL DATETIME(6) 与 Java Instant 的 UTC 边界转换器。
 *
 * <p>DATETIME 不携带时区，不能让 JDBC 驱动根据机器默认时区推断；写入时先转为 UTC 数值，
 * 读取时再明确按 UTC 还原为绝对时间。</p>
 */
@MappedTypes(Instant.class)
@MappedJdbcTypes(JdbcType.TIMESTAMP)
public class UtcInstantTypeHandler extends BaseTypeHandler<Instant> {

    private static final ZoneOffset UTC = ZoneOffset.UTC;

    /** 将绝对时间去掉时区后按 UTC 数值写入 DATETIME。 */
    @Override
    public void setNonNullParameter(PreparedStatement ps, int index, Instant parameter,
        JdbcType jdbcType) throws SQLException {
        ps.setObject(index, LocalDateTime.ofInstant(parameter, UTC));
    }

    /** 从列名读取 UTC 数值并恢复为带绝对语义的 Instant。 */
    @Override
    public Instant getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return toInstant(rs.getObject(columnName, LocalDateTime.class));
    }

    /** 从列序号读取 UTC 数值并恢复为带绝对语义的 Instant。 */
    @Override
    public Instant getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return toInstant(rs.getObject(columnIndex, LocalDateTime.class));
    }

    /** 从存储过程读取 UTC 数值并恢复为带绝对语义的 Instant。 */
    @Override
    public Instant getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return toInstant(cs.getObject(columnIndex, LocalDateTime.class));
    }

    /** 统一处理数据库空值，避免把空的完成时间误判为 Unix 起点。 */
    private Instant toInstant(LocalDateTime value) {
        return value == null ? null : value.toInstant(UTC);
    }
}
