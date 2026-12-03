-- 工具幂等记录覆盖全部 MCP 调用，唯一键由 Agent 在发起调用前生成。
CREATE TABLE IF NOT EXISTS mcp_tool_execution (
    idempotency_key CHAR(64) NOT NULL COMMENT 'Agent 生成的工具调用幂等键',
    tool_name VARCHAR(160) NOT NULL COMMENT '工具名称',
    request_hash CHAR(64) NOT NULL COMMENT '工具名与请求参数的摘要',
    status VARCHAR(20) NOT NULL COMMENT 'PENDING、RUNNING、SUCCEEDED、FAILED、UNKNOWN',
    result_json MEDIUMTEXT NULL COMMENT '原始工具结果信封',
    result_error BOOLEAN NOT NULL DEFAULT FALSE COMMENT 'MCP 结果是否为错误',
    owner_id VARCHAR(36) NOT NULL COMMENT '当前执行者标识',
    lease_until DATETIME(6) NOT NULL COMMENT '当前执行者租约截止时间',
    created_at DATETIME(6) NOT NULL COMMENT '创建时间',
    updated_at DATETIME(6) NOT NULL COMMENT '状态更新时间',
    completed_at DATETIME(6) NULL COMMENT '工具最终完成时间',
    PRIMARY KEY (idempotency_key),
    KEY idx_mcp_execution_status_lease (status, lease_until)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
