-- Agent Service V4 最终回答断言与证据关系升级脚本。
-- 发布步骤：1、创建回答断言表；2、创建断言证据关系表；3、切换应用回答协议。
-- 本文件由数据库平台发布，应用启动不会自动执行。

DELIMITER $$
DROP PROCEDURE IF EXISTS apply_agent_service_v4$$
CREATE PROCEDURE apply_agent_service_v4()
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.tables
        WHERE table_schema = DATABASE() AND table_name = 'task_answer_claim'
    ) THEN
        CREATE TABLE task_answer_claim (
            id BIGINT NOT NULL AUTO_INCREMENT COMMENT '回答断言唯一标识',
            task_id CHAR(36) NOT NULL COMMENT '所属任务标识',
            problem_id CHAR(36) NOT NULL COMMENT '所属问题标识',
            claim_no INT NOT NULL COMMENT '回答中的断言顺序',
            claim_type VARCHAR(20) NOT NULL COMMENT '断言类型：FACT、ROOT_CAUSE、NOT_CONFIRMED、NEXT_STEP',
            claim_text TEXT NOT NULL COMMENT '经过 Harness 校验的断言内容',
            created_at DATETIME(6) NOT NULL COMMENT '创建时间',
            PRIMARY KEY (id),
            UNIQUE KEY uk_answer_claim_task_no (task_id, claim_no),
            UNIQUE KEY uk_answer_claim_task_problem (id, problem_id),
            KEY idx_answer_claim_problem_task (problem_id, task_id, claim_no),
            CONSTRAINT fk_answer_claim_task_problem
                FOREIGN KEY (task_id, problem_id) REFERENCES agent_task (id, problem_id) ON DELETE CASCADE
        ) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
            COMMENT = '任务最终回答断言表';
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.tables
        WHERE table_schema = DATABASE() AND table_name = 'task_answer_claim_evidence'
    ) THEN
        CREATE TABLE task_answer_claim_evidence (
            id BIGINT NOT NULL AUTO_INCREMENT COMMENT '回答断言证据关系唯一标识',
            task_id CHAR(36) NOT NULL COMMENT '所属任务标识',
            problem_id CHAR(36) NOT NULL COMMENT '所属问题标识',
            claim_id BIGINT NOT NULL COMMENT '回答断言标识',
            evidence_id BIGINT NOT NULL COMMENT '证据标识',
            created_at DATETIME(6) NOT NULL COMMENT '创建时间',
            PRIMARY KEY (id),
            UNIQUE KEY uk_answer_claim_evidence (claim_id, evidence_id),
            KEY idx_answer_claim_evidence_problem (problem_id, evidence_id),
            CONSTRAINT fk_answer_claim_evidence_task_problem
                FOREIGN KEY (task_id, problem_id) REFERENCES agent_task (id, problem_id) ON DELETE CASCADE,
            CONSTRAINT fk_answer_claim_evidence_claim
                FOREIGN KEY (claim_id, problem_id) REFERENCES task_answer_claim (id, problem_id)
                ON DELETE CASCADE,
            CONSTRAINT fk_answer_claim_evidence_evidence
                FOREIGN KEY (evidence_id, problem_id) REFERENCES evidence (id, problem_id)
                ON DELETE CASCADE
        ) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
            COMMENT = '回答断言与证据关系表';
    END IF;
END$$
CALL apply_agent_service_v4()$$
DROP PROCEDURE apply_agent_service_v4$$
DELIMITER ;
