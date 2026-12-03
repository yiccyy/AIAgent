package com.aiagent.sandbox.web;

import lombok.Getter;

/** 沙箱内部接口的稳定错误响应。 */
@Getter
public class SandboxErrorResponse {

    private final String code;
    private final String message;

    public SandboxErrorResponse(String code, String message) {
        this.code = code;
        this.message = message;
    }
}
