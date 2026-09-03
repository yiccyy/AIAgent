package com.aiagent.agent.common.user;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.EqualsAndHashCode;
import lombok.ToString;
/**
 * 经过可信网关或本地配置解析后的请求身份。
 */
@EqualsAndHashCode
@ToString
public final class UserRequestContext {

    private final String tenantId;
    private final String userId;

    @JsonCreator
    public UserRequestContext(@JsonProperty("tenantId") String tenantId,
        @JsonProperty("userId") String userId) {
        this.tenantId = tenantId;
        this.userId = userId;
    }

    @JsonProperty("tenantId")
    public String tenantId() {
        return tenantId;
    }

    @JsonProperty("userId")
    public String userId() {
        return userId;
    }
}
