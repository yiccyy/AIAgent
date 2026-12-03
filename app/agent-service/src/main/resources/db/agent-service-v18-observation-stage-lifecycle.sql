-- 阶段在进入时记录稳定节点，完成、失败和取消更新同一行；历史关联不推测回填。
ALTER TABLE task_stage_observation
    ADD COLUMN node_id VARCHAR(64) NULL COMMENT '单次阶段稳定节点标识，历史未知为空',
    ADD COLUMN model_round INT NULL COMMENT '明确传入的模型准备轮次，任务级阶段为空',
    ADD COLUMN tool_call_id VARCHAR(160) NULL COMMENT '检索实际对应的原始工具调用标识',
    ADD COLUMN error_class VARCHAR(64) NULL COMMENT '有限安全错误分类，不保存异常正文',
    ADD COLUMN updated_at DATETIME(6) NULL COMMENT '阶段事实最后更新时间，历史未知为空',
    ADD UNIQUE KEY uk_stage_node (tenant_id,node_id),
    ADD INDEX idx_stage_task_round (tenant_id,task_id,model_round,tool_call_id);
