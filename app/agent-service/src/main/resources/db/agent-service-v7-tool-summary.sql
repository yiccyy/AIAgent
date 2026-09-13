-- 工具摘要与用户/助手摘要分栏保存，原有 summary 字段保持原语义。
DELIMITER $$
DROP PROCEDURE IF EXISTS apply_agent_service_v7$$
CREATE PROCEDURE apply_agent_service_v7()
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = 'conversation_summary'
          AND column_name = 'tool_summary'
    ) THEN
        ALTER TABLE conversation_summary
            ADD COLUMN tool_summary MEDIUMTEXT NOT NULL DEFAULT '' COMMENT '工具结果压缩摘要'
            AFTER content;
    END IF;
END$$
CALL apply_agent_service_v7()$$
DROP PROCEDURE apply_agent_service_v7$$
DELIMITER ;
