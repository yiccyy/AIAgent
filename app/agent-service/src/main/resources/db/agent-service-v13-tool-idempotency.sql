-- 1、为历史工具记录生成稳定幂等键；2、上线后由 Agent 在调用前写入该键。
ALTER TABLE tool_execution ADD COLUMN idempotency_key CHAR(64) NULL COMMENT 'Agent 生成并透传的工具幂等键';

UPDATE tool_execution SET idempotency_key = SHA2(CONCAT(task_id, ':', tool_call_id), 256)
WHERE idempotency_key IS NULL;

ALTER TABLE tool_execution MODIFY COLUMN idempotency_key CHAR(64) NOT NULL;
ALTER TABLE tool_execution ADD UNIQUE KEY uk_tool_idempotency (idempotency_key);
