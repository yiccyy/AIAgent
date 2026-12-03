-- 显式迁移：实际请求摘要和可信模式在新调用捕获，历史未知维度保持 NULL。
ALTER TABLE model_call_observation
    ADD COLUMN mode_snapshot VARCHAR(20) NULL COMMENT '从可信任务或会话捕获的调用模式',
    ADD COLUMN config_hash CHAR(64) NULL COMMENT '实际无密钥请求配置摘要',
    ADD COLUMN model_version VARCHAR(128) NULL COMMENT '供应商显式返回的模型版本';
CREATE INDEX idx_model_mode_time ON model_call_observation (tenant_id,mode_snapshot,started_at);

-- 新表和旧表仍按原轮次排重；旧调用只保留已持久化任务模式，不猜测版本或请求摘要。
CREATE OR REPLACE VIEW observation_model_view AS
SELECT n.call_id,n.tenant_id,n.conversation_id,n.task_id,n.model_round,n.purpose,n.provider,n.model,
    n.status,n.usage_source,n.prompt_tokens,n.completion_tokens,n.total_tokens,n.first_text_ms,n.duration_ms,
    n.error_class,n.started_at,n.completed_at,COALESCE(n.mode_snapshot,t.mode_snapshot) AS mode_snapshot,
    n.prompt_hash,n.config_hash,n.model_version
FROM model_call_observation n LEFT JOIN agent_task t ON t.id=n.task_id AND t.tenant_id=n.tenant_id
UNION ALL
SELECT CONCAT('legacy-',u.id),t.tenant_id,t.conversation_id,u.task_id,u.model_request_number,
    'LEGACY_UNKNOWN',NULL,NULL,u.status,u.usage_source,u.prompt_tokens,u.completion_tokens,u.total_tokens,
    u.first_token_duration_ms,u.duration_ms,u.error_type,u.started_at,u.completed_at,
    t.mode_snapshot,NULL,NULL,NULL
FROM model_call_usage u JOIN agent_task t ON t.id=u.task_id
WHERE NOT EXISTS (SELECT 1 FROM model_call_observation n WHERE n.task_id=u.task_id
    AND n.purpose='MAIN_LOOP' AND n.model_round=u.model_request_number);
