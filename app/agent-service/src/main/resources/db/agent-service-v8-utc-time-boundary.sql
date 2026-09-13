-- UTC 时间边界治理迁移脚本。
-- 重要：本脚本只取消数据库隐式时间来源并记录审计基线，
-- 不会猜测或批量改写历史时间。
-- 执行历史数据转换前，必须由发布人员填写 source_timezone 并在副本验证转换结果。

CREATE TABLE IF NOT EXISTS utc_time_migration_audit (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '审计记录标识',
    table_name VARCHAR(64) NOT NULL COMMENT '数据表名称',
    column_name VARCHAR(64) NOT NULL COMMENT '时间字段名称',
    row_count BIGINT NOT NULL COMMENT '当前记录数量',
    min_value DATETIME(6) NULL COMMENT '当前最早时间值',
    max_value DATETIME(6) NULL COMMENT '当前最晚时间值',
    source_timezone VARCHAR(64) NULL COMMENT '人工确认的历史来源时区',
    status VARCHAR(20) NOT NULL COMMENT '审计状态：PENDING、CONFIRMED、CONVERTED、MANUAL',
    audited_at DATETIME(6) NOT NULL COMMENT '审计记录时间（UTC 数值）',
    note VARCHAR(1000) NULL COMMENT '审计说明和转换批次标识',
    PRIMARY KEY (id),
    UNIQUE KEY uk_utc_time_audit_field (table_name, column_name)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'UTC 时间迁移审计记录';

INSERT INTO utc_time_migration_audit
    (table_name, column_name, row_count, min_value, max_value, status, audited_at, note)
SELECT 'possible_reason', 'created_at', COUNT(*), MIN(created_at), MAX(created_at), 'PENDING', UTC_TIMESTAMP(6),
       '需要根据部署配置和样本确认历史来源时区'
FROM possible_reason
ON DUPLICATE KEY UPDATE row_count = VALUES(row_count), min_value = VALUES(min_value),
    max_value = VALUES(max_value), audited_at = VALUES(audited_at);

INSERT INTO utc_time_migration_audit
    (table_name, column_name, row_count, min_value, max_value, status, audited_at, note)
SELECT 'evidence', 'created_at', COUNT(*), MIN(created_at), MAX(created_at), 'PENDING', UTC_TIMESTAMP(6),
       '需要根据部署配置和样本确认历史来源时区'
FROM evidence
ON DUPLICATE KEY UPDATE row_count = VALUES(row_count), min_value = VALUES(min_value),
    max_value = VALUES(max_value), audited_at = VALUES(audited_at);

INSERT INTO utc_time_migration_audit
    (table_name, column_name, row_count, min_value, max_value, status, audited_at, note)
SELECT 'reason_evidence_relation', 'created_at', COUNT(*), MIN(created_at), MAX(created_at),
       'PENDING', UTC_TIMESTAMP(6),
       '需要根据部署配置和样本确认历史来源时区'
FROM reason_evidence_relation
ON DUPLICATE KEY UPDATE row_count = VALUES(row_count), min_value = VALUES(min_value),
    max_value = VALUES(max_value), audited_at = VALUES(audited_at);

INSERT INTO utc_time_migration_audit
    (table_name, column_name, row_count, min_value, max_value, status, audited_at, note)
SELECT 'agent_event', 'created_at', COUNT(*), MIN(created_at), MAX(created_at), 'PENDING', UTC_TIMESTAMP(6),
       '需要根据部署配置和样本确认历史来源时区'
FROM agent_event
ON DUPLICATE KEY UPDATE row_count = VALUES(row_count), min_value = VALUES(min_value),
    max_value = VALUES(max_value), audited_at = VALUES(audited_at);

ALTER TABLE possible_reason
    MODIFY COLUMN created_at DATETIME(6) NOT NULL COMMENT '创建时间（UTC 数值）',
    MODIFY COLUMN updated_at DATETIME(6) NOT NULL COMMENT '更新时间（UTC 数值）';

ALTER TABLE evidence
    MODIFY COLUMN created_at DATETIME(6) NOT NULL COMMENT '创建时间（UTC 数值）';

ALTER TABLE reason_evidence_relation
    MODIFY COLUMN created_at DATETIME(6) NOT NULL COMMENT '创建时间（UTC 数值）',
    MODIFY COLUMN updated_at DATETIME(6) NOT NULL COMMENT '更新时间（UTC 数值）';

ALTER TABLE agent_event
    MODIFY COLUMN created_at DATETIME(6) NOT NULL COMMENT '事件时间（UTC 数值）';
