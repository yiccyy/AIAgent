package com.aiagent.agent.permission;

/** 权限无法确认与明确无权限分开处理，禁止把依赖故障解释成用户没有授权。 */
public class PermissionUnavailableException extends RuntimeException {

    /** 创建不包含用户凭证或远端响应正文的安全异常。 */
    public PermissionUnavailableException(String message) {
        super(message);
    }

    /** 保留内部异常供日志定位，模型只接收固定的权限校验不可用描述。 */
    public PermissionUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
