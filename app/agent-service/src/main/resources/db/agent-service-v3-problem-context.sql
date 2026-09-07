-- Agent Service V3 问题上下文隔离与跨任务证据复用升级脚本。
-- 发布步骤：1、增加消息问题归属字段；2、按任务回填已知归属；3、验证后切换应用读取逻辑。
-- 本文件由数据库平台发布，应用启动不会自动执行。

-- 该脚本需要支持误执行和发布重试，因此先检查最终结构是否已经存在。
DELIMITER $$
DROP PROCEDURE IF EXISTS apply_agent_service_v3$$
CREATE PROCEDURE apply_agent_service_v3()
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = DATABASE()
          AND table_name = 'conversation_message'
          AND column_name = 'problem_id'
    ) THEN
        ALTER TABLE conversation_message
            ADD COLUMN problem_id CHAR(36) NULL COMMENT '所属问题标识，按问题隔离排障上下文';
    END IF;

    IF NOT EXISTS (
        SELECT 1
        FROM information_schema.statistics
        WHERE table_schema = DATABASE()
          AND table_name = 'conversation_message'
          AND index_name = 'idx_message_problem_sequence'
    ) THEN
        ALTER TABLE conversation_message
            ADD KEY idx_message_problem_sequence (problem_id, sequence_no);
    END IF;

    UPDATE conversation_message message
    JOIN agent_task task ON task.id = message.task_id
    SET message.problem_id = task.problem_id
    WHERE message.problem_id IS NULL AND task.problem_id IS NOT NULL;
END$$
CALL apply_agent_service_v3()$$
DROP PROCEDURE apply_agent_service_v3$$
DELIMITER ;

-- 历史知识答疑消息没有问题归属，保留 NULL，避免伪造排障问题关系。
