-- 模型调用用量和耗时持久化，供没有观测面板时按任务生成评测报告。
CREATE TABLE IF NOT EXISTS model_call_usage (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '模型调用观测记录标识',
    task_id CHAR(36) NOT NULL COMMENT '所属任务标识',
    model_request_number INT NOT NULL COMMENT '任务内模型请求轮次',
    usage_source VARCHAR(20) NOT NULL COMMENT '用量来源：PROVIDER、UNAVAILABLE',
    prompt_tokens INT NULL COMMENT '输入 Token 数量，供应商未返回时为空',
    completion_tokens INT NULL COMMENT '输出 Token 数量，供应商未返回时为空',
    total_tokens INT NULL COMMENT '总 Token 数量，供应商未返回时为空',
    first_token_duration_ms BIGINT NULL COMMENT '本轮模型首段文本耗时，单位毫秒',
    duration_ms BIGINT NOT NULL COMMENT '本轮模型完整流耗时，单位毫秒',
    status VARCHAR(20) NOT NULL COMMENT '模型调用状态：SUCCEEDED、FAILED',
    error_type VARCHAR(128) NULL COMMENT '失败异常类型',
    started_at DATETIME(6) NOT NULL COMMENT '模型调用开始时间（UTC 数值）',
    completed_at DATETIME(6) NOT NULL COMMENT '模型调用结束时间（UTC 数值）',
    updated_at DATETIME(6) NOT NULL COMMENT '最后更新时间（UTC 数值）',
    PRIMARY KEY (id),
    UNIQUE KEY uk_model_usage_task_round (task_id, model_request_number),
    KEY idx_model_usage_task_status (task_id, status),
    CONSTRAINT fk_model_usage_task
        FOREIGN KEY (task_id) REFERENCES agent_task (id) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '模型调用用量与耗时观测表';
