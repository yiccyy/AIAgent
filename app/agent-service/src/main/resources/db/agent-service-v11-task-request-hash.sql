-- 保存任务提交参数指纹；历史任务缺少原始完整请求时不得猜测其指纹。
-- 脚本支持发布重试：字段已经存在时直接跳过，不影响已完成迁移的数据库。
DELIMITER $$
DROP PROCEDURE IF EXISTS apply_agent_service_v11$$
CREATE PROCEDURE apply_agent_service_v11()
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = DATABASE()
          AND table_name = 'agent_task'
          AND column_name = 'request_hash'
    ) THEN
        ALTER TABLE agent_task
            ADD COLUMN request_hash CHAR(64) NULL COMMENT '提交参数 SHA-256，用于校验重复请求一致性'
            AFTER idempotency_key;
    END IF;
END$$
CALL apply_agent_service_v11()$$
DROP PROCEDURE apply_agent_service_v11$$
DELIMITER ;
