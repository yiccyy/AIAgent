-- 工具成员关系必须在执行前保存；历史缺失端点保持 NULL，禁止根据日志补造。
ALTER TABLE tool_execution
    ADD COLUMN batch_no INT NULL COMMENT '原始模型轮次对应的工具批次',
    ADD COLUMN call_index INT NULL COMMENT '原始工具调用在批次中的零起始位置',
    ADD COLUMN queue_ms BIGINT NULL COMMENT '调度器提交至工作线程取出的真实排队毫秒',
    ADD INDEX idx_tool_observation_batch (task_id,batch_no,call_index,id);
ALTER TABLE tool_batch_observation
    MODIFY COLUMN started_at DATETIME(6) NULL COMMENT '首个实际进入 RUNNING 的工具时间',
    MODIFY COLUMN completed_at DATETIME(6) NULL COMMENT '批次回填完成或异常停止时间',
    MODIFY COLUMN duration_ms BIGINT NULL COMMENT '首个运行或计划至全部终态的真实墙钟耗时',
    ADD COLUMN planned_at DATETIME(6) NULL COMMENT '串行校验和执行规划开始时间',
    ADD COLUMN all_terminal_at DATETIME(6) NULL COMMENT '全部成员已持久化终态的最后完成时间',
    ADD COLUMN results_appended_at DATETIME(6) NULL COMMENT '本轮完整结果统一回填成功的时间',
    ADD COLUMN terminal_count INT NULL COMMENT '已持久化终态的实际成员数量';
ALTER TABLE task_stage_observation
    ADD COLUMN started_at DATETIME(6) NULL COMMENT '实际阶段开始时间，历史未知为空',
    ADD COLUMN completed_at DATETIME(6) NULL COMMENT '实际阶段结束时间，历史未知为空';
