-- Agent Service V5 任务结果命名升级脚本。
-- 发布步骤：1、停止旧版本写入；2、执行本脚本；3、确认脚本成功；4、再发布新版本应用。
-- 本文件由数据库平台发布，应用启动不会自动执行；迁移失败时必须阻断应用发布。

DELIMITER $$
DROP PROCEDURE IF EXISTS apply_agent_service_v5$$
CREATE PROCEDURE apply_agent_service_v5()
BEGIN
    UPDATE agent_task
    SET outcome = 'UNABLE_TO_CONFIRM'
    WHERE outcome = 'NO_CONCLUSION';

    -- 迁移后仍有旧值时直接失败，避免发布后由应用把旧值误判为其他任务结果。
    IF EXISTS (
        SELECT 1 FROM agent_task WHERE outcome = 'NO_CONCLUSION'
    ) THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'V5 任务结果迁移失败：agent_task.outcome 仍存在 NO_CONCLUSION';
    END IF;

END$$
CALL apply_agent_service_v5()$$
DROP PROCEDURE apply_agent_service_v5$$
DELIMITER ;
