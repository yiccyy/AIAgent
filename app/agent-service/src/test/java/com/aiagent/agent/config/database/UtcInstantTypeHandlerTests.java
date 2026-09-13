package com.aiagent.agent.config.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.apache.ibatis.type.JdbcType;
import org.mockito.Mockito;

/** 验证 DATETIME(6) 与领域层 Instant 之间只经过 UTC 边界转换。 */
class UtcInstantTypeHandlerTests {

    private final UtcInstantTypeHandler handler = new UtcInstantTypeHandler();

    @Test
    void shouldWriteInstantAsUtcLocalDateTime() throws Exception {
        PreparedStatement statement = Mockito.mock(PreparedStatement.class);
        Instant instant = Instant.parse("2026-09-12T03:14:15.123456Z");

        handler.setNonNullParameter(statement, 1, instant, JdbcType.TIMESTAMP);

        verify(statement).setObject(1, LocalDateTime.ofInstant(instant, ZoneOffset.UTC));
    }

    @Test
    void shouldReadLocalDateTimeAsUtcInstant() throws Exception {
        ResultSet resultSet = Mockito.mock(ResultSet.class);
        LocalDateTime utcValue = LocalDateTime.of(2026, 9, 12, 3, 14, 15, 123456000);
        when(resultSet.getObject("created_at", LocalDateTime.class)).thenReturn(utcValue);

        Instant actual = handler.getNullableResult(resultSet, "created_at");

        assertThat(actual).isEqualTo(Instant.parse("2026-09-12T03:14:15.123456Z"));
    }
}
