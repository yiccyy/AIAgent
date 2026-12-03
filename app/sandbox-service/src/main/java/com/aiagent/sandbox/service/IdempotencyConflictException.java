package com.aiagent.sandbox.service;

/** 相同幂等键被用于不同脚本参数时抛出，防止调用方误取其他任务结果。 */
public class IdempotencyConflictException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public IdempotencyConflictException() {
        super("幂等键已经用于不同的沙箱执行请求");
    }
}
