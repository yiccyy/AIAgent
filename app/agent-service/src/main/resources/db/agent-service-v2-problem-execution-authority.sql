-- Agent Service V2 数据库升级脚本。
-- 发布方式：由数据库平台按“扩展字段和表 -> 数据回填 -> 约束收紧”的顺序执行。
-- 说明：本文件不会被应用启动自动执行，生产发布前必须先在影子库验证并准备回滚脚本。

-- 这个文件既要支持旧库升级，也要允许误在最终结构库执行。
-- 因此使用临时存储过程做一次结构判断：最终结构已存在时直接跳过全部升级语句。
DELIMITER $$
DROP PROCEDURE IF EXISTS apply_agent_service_v2$$
CREATE PROCEDURE apply_agent_service_v2()
BEGIN
    IF EXISTS (
        SELECT 1
        FROM information_schema.tables
        WHERE table_schema = DATABASE()
          AND table_name = 'problem'
    ) AND EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = DATABASE()
          AND table_name = 'agent_event'
          AND column_name = 'event_sequence'
          AND is_nullable = 'NO'
    ) AND EXISTS (
        SELECT 1
        FROM information_schema.statistics
        WHERE table_schema = DATABASE()
          AND table_name = 'agent_event'
          AND index_name = 'uk_agent_event_task_sequence'
    ) THEN
        SELECT 'Agent Service V2 已存在，跳过升级' AS result;
    ELSE

-- 1. 会话增加模式和当前 Problem。
ALTER TABLE conversation
    ADD COLUMN mode VARCHAR(20) NOT NULL DEFAULT 'PROBLEM' COMMENT '会话模式：KNOWLEDGE、PROBLEM',
    ADD COLUMN active_problem_id CHAR(36) NULL COMMENT '当前问题标识';

-- 2. 创建 Problem 主表和辅助表，先不依赖历史任务回填。
CREATE TABLE problem (
    id CHAR(36) NOT NULL,
    conversation_id CHAR(36) NOT NULL,
    tenant_id VARCHAR(64) NOT NULL,
    user_id VARCHAR(64) NOT NULL,
    title VARCHAR(120) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'OPEN',
    current_stage VARCHAR(40) NOT NULL DEFAULT 'INIT',
    timezone VARCHAR(64) NOT NULL DEFAULT 'Asia/Shanghai',
    event_start_at DATETIME(6) NULL,
    event_end_at DATETIME(6) NULL,
    problem_summary MEDIUMTEXT NULL,
    next_step TEXT NULL,
    conclusion MEDIUMTEXT NULL,
    confidence VARCHAR(32) NULL,
    waiting_type VARCHAR(64) NULL,
    waiting_data JSON NULL,
    waiting_task_id CHAR(36) NULL,
    waiting_problem_version BIGINT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    closed_at DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_problem_conversation_id (conversation_id, id),
    KEY idx_problem_owner_status (tenant_id, user_id, status, updated_at, id),
    KEY idx_problem_conversation_status (conversation_id, status, updated_at, id),
    CONSTRAINT fk_problem_conversation
        FOREIGN KEY (conversation_id) REFERENCES conversation (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE problem_target (
    id BIGINT NOT NULL AUTO_INCREMENT,
    problem_id CHAR(36) NOT NULL,
    target_type VARCHAR(20) NOT NULL,
    target_id VARCHAR(160) NOT NULL,
    role VARCHAR(20) NOT NULL,
    status VARCHAR(20) NOT NULL,
    reason TEXT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_problem_target (problem_id, target_type, target_id, role),
    KEY idx_problem_target_status (problem_id, status, id),
    CONSTRAINT fk_problem_target_problem
        FOREIGN KEY (problem_id) REFERENCES problem (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE problem_reference (
    id BIGINT NOT NULL AUTO_INCREMENT,
    problem_id CHAR(36) NOT NULL,
    document_id VARCHAR(160) NOT NULL,
    reference_type VARCHAR(32) NOT NULL,
    reason TEXT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_problem_reference (problem_id, document_id, reference_type),
    KEY idx_problem_reference_problem (problem_id, id),
    CONSTRAINT fk_problem_reference_problem
        FOREIGN KEY (problem_id) REFERENCES problem (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- 3. 任务增加 Problem、执行权、时间范围和终态字段。
ALTER TABLE agent_task
    ADD COLUMN problem_id CHAR(36) NULL,
    ADD COLUMN outcome VARCHAR(32) NULL,
    ADD COLUMN current_stage VARCHAR(40) NULL,
    ADD COLUMN checkpoint VARCHAR(64) NULL,
    ADD COLUMN query_timezone VARCHAR(64) NULL,
    ADD COLUMN query_start_at DATETIME(6) NULL,
    ADD COLUMN query_end_at DATETIME(6) NULL,
    ADD COLUMN current_executor_id VARCHAR(128) NULL,
    ADD COLUMN execution_version BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN execution_deadline_at DATETIME(6) NULL,
    ADD COLUMN stop_reason VARCHAR(64) NULL,
    ADD COLUMN next_event_sequence BIGINT NOT NULL DEFAULT 1,
    ADD KEY idx_task_problem_status (problem_id, status, id),
    ADD UNIQUE KEY uk_task_problem (id, problem_id);

-- 4. 历史任务只保留为兼容数据；新建排障任务必须绑定 Problem。
UPDATE agent_task
SET execution_version = CASE WHEN execution_version = 0 THEN 1 ELSE execution_version END,
    next_event_sequence = CASE WHEN next_event_sequence = 0 THEN 1 ELSE next_event_sequence END;

-- 5. 工具、原因、证据和关系表增加 Problem 归属。
ALTER TABLE tool_execution
    ADD COLUMN problem_id CHAR(36) NULL,
    ADD COLUMN result_path VARCHAR(512) NULL,
    ADD COLUMN result_hash CHAR(64) NULL,
    ADD COLUMN result_size BIGINT NULL,
    ADD COLUMN result_expires_at DATETIME(6) NULL,
    ADD COLUMN query_timezone VARCHAR(64) NULL,
    ADD COLUMN query_start_at DATETIME(6) NULL,
    ADD COLUMN query_end_at DATETIME(6) NULL,
    ADD UNIQUE KEY uk_tool_problem (id, problem_id),
    ADD KEY idx_tool_problem_id (problem_id);

ALTER TABLE possible_reason
    ADD COLUMN problem_id CHAR(36) NULL,
    ADD KEY idx_reason_problem_status (problem_id, status, id),
    ADD UNIQUE KEY uk_reason_problem (id, problem_id);

ALTER TABLE evidence
    CHANGE COLUMN evidence_text evidence_summary TEXT NOT NULL,
    ADD COLUMN problem_id CHAR(36) NULL,
    ADD COLUMN source_type VARCHAR(20) NOT NULL DEFAULT 'LOG',
    ADD COLUMN query_start_at DATETIME(6) NULL,
    ADD COLUMN query_end_at DATETIME(6) NULL,
    ADD KEY idx_evidence_problem_tool (problem_id, tool_execution_id, id),
    ADD UNIQUE KEY uk_evidence_problem (id, problem_id);

ALTER TABLE reason_evidence_relation
    ADD COLUMN problem_id CHAR(36) NULL,
    ADD KEY idx_relation_problem_reason (problem_id, reason_id, relation_type, id),
    ADD KEY idx_relation_problem_evidence (problem_id, evidence_id, relation_type, id);

-- 6. 按任务回填 Problem 归属，避免旧记录出现跨 Problem 关系。
UPDATE tool_execution tool
JOIN agent_task task ON task.id = tool.task_id
SET tool.problem_id = task.problem_id
WHERE tool.problem_id IS NULL;

UPDATE possible_reason reason
JOIN agent_task task ON task.id = reason.task_id
SET reason.problem_id = task.problem_id
WHERE reason.problem_id IS NULL;

UPDATE evidence evidence_row
JOIN agent_task task ON task.id = evidence_row.task_id
SET evidence_row.problem_id = task.problem_id
WHERE evidence_row.problem_id IS NULL;

UPDATE reason_evidence_relation relation_row
JOIN possible_reason reason ON reason.id = relation_row.reason_id
SET relation_row.problem_id = reason.problem_id
WHERE relation_row.problem_id IS NULL;

-- 7. 事件增加可靠发布字段；先允许历史事件为空，回填后再收紧。
ALTER TABLE agent_event
    ADD COLUMN problem_id CHAR(36) NULL,
    ADD COLUMN event_sequence BIGINT NULL,
    ADD COLUMN publish_status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    ADD COLUMN publish_attempts INT NOT NULL DEFAULT 0,
    ADD COLUMN publish_executor_id VARCHAR(128) NULL,
    ADD COLUMN publish_version BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN publish_deadline_at DATETIME(6) NULL,
    ADD COLUMN next_publish_at DATETIME(6) NULL,
    ADD COLUMN published_at DATETIME(6) NULL,
    ADD COLUMN last_publish_error VARCHAR(1000) NULL,
    ADD KEY idx_agent_event_publish (publish_status, next_publish_at, id);

UPDATE agent_event event_row
JOIN agent_task task ON task.id = event_row.task_id
SET event_row.problem_id = task.problem_id
WHERE event_row.problem_id IS NULL;

-- 8. 为历史事件按任务重新分配连续序号。
UPDATE agent_event event_row
JOIN (
    SELECT id, ROW_NUMBER() OVER (PARTITION BY task_id ORDER BY id) AS event_sequence
    FROM agent_event
) numbered ON numbered.id = event_row.id
SET event_row.event_sequence = numbered.event_sequence
WHERE event_row.event_sequence IS NULL;

UPDATE agent_task task
LEFT JOIN (
    SELECT task_id, MAX(event_sequence) AS max_sequence
    FROM agent_event
    GROUP BY task_id
) event_summary ON event_summary.task_id = task.id
SET task.next_event_sequence = COALESCE(event_summary.max_sequence, 0) + 1;

-- 9. 任务和关系的组合约束，确保 task_id 与 problem_id 始终成对一致。
ALTER TABLE agent_event
    MODIFY COLUMN event_sequence BIGINT NOT NULL,
    ADD UNIQUE KEY uk_agent_event_task_sequence (task_id, event_sequence);

ALTER TABLE tool_execution
    ADD CONSTRAINT fk_tool_task_problem
        FOREIGN KEY (task_id, problem_id) REFERENCES agent_task (id, problem_id) ON DELETE CASCADE;

ALTER TABLE possible_reason
    ADD CONSTRAINT fk_reason_task_problem
        FOREIGN KEY (task_id, problem_id) REFERENCES agent_task (id, problem_id) ON DELETE CASCADE;

ALTER TABLE evidence
    ADD CONSTRAINT fk_evidence_task_problem
        FOREIGN KEY (task_id, problem_id) REFERENCES agent_task (id, problem_id) ON DELETE CASCADE,
    ADD CONSTRAINT fk_evidence_tool_problem
        FOREIGN KEY (tool_execution_id, problem_id) REFERENCES tool_execution (id, problem_id) ON DELETE CASCADE;

ALTER TABLE reason_evidence_relation
    ADD CONSTRAINT fk_relation_task_problem
        FOREIGN KEY (task_id, problem_id) REFERENCES agent_task (id, problem_id) ON DELETE CASCADE,
    ADD CONSTRAINT fk_relation_reason_problem
        FOREIGN KEY (reason_id, problem_id) REFERENCES possible_reason (id, problem_id) ON DELETE CASCADE,
    ADD CONSTRAINT fk_relation_evidence_problem
        FOREIGN KEY (evidence_id, problem_id) REFERENCES evidence (id, problem_id) ON DELETE CASCADE;

-- 10. 回滚顺序：先停止新版本写入，再删除组合约束、索引和新增字段，最后删除三张新表。
-- 回滚脚本必须由数据库平台根据备份和实际历史数据生成，禁止直接执行 DROP TABLE。

    END IF;
END$$
CALL apply_agent_service_v2()$$
DROP PROCEDURE IF EXISTS apply_agent_service_v2$$
DELIMITER ;
