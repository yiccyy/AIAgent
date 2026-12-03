package com.aiagent.agent.observability.management;

import lombok.AllArgsConstructor;
import lombok.Getter;

/** 服务端解析的管理身份，租户不能由请求参数替换。 */
@Getter
@AllArgsConstructor
public class ObservationAdmin {
    private final long id;
    private final String username;
    private final String tenantId;
    private final String tokenHash;
}
