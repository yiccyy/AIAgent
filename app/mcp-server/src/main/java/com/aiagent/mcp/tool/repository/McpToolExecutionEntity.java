package com.aiagent.mcp.tool.repository;

import java.time.Instant;
import lombok.Getter;

/** 数据库中一次 MCP 工具调用的执行状态和结果。 */
@Getter
public class McpToolExecutionEntity {

    private final String idempotencyKey;
    private final String toolName;
    private final String requestHash;
    private final String status;
    private final String resultJson;
    private final boolean resultError;
    private final String ownerId;
    private final Instant leaseUntil;

    /** 保存数据库读取的调用身份、结果和租约，用于重试判定。 */
    public McpToolExecutionEntity(String idempotencyKey, String toolName, String requestHash,
        String status, String resultJson, boolean resultError, String ownerId, Instant leaseUntil) {
        this.idempotencyKey = idempotencyKey;
        this.toolName = toolName;
        this.requestHash = requestHash;
        this.status = status;
        this.resultJson = resultJson;
        this.resultError = resultError;
        this.ownerId = ownerId;
        this.leaseUntil = leaseUntil;
    }

}
