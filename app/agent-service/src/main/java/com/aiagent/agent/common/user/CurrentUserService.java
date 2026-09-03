package com.aiagent.agent.common.user;

import com.aiagent.agent.config.properties.AppProperties.UserContextProperties;
import com.aiagent.agent.common.exception.AgentException;

import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 从可信网关请求头中获取当前租户和用户。
 */
@Service
@RequiredArgsConstructor
public class CurrentUserService {

    private static final Pattern ID_PATTERN = Pattern.compile("[A-Za-z0-9._:@-]{1,64}");

    private final UserContextProperties userContextProperties;

    /** 解析当前请求的租户和用户身份，保证后续任务查询不会跨租户访问数据。 */
    public UserRequestContext getCurrentUser(String tenantHeader, String userHeader) {
        String tenantId = normalize(tenantHeader);
        String userId = normalize(userHeader);
        if ((tenantId == null || userId == null) && userContextProperties.isLocalDefaultEnabled()) {
            tenantId = tenantId == null ? userContextProperties.getLocalTenantId() : tenantId;
            userId = userId == null ? userContextProperties.getLocalUserId() : userId;
        }
        if (!isValid(tenantId) || !isValid(userId)) {
            throw AgentException.unauthorized("缺少可信网关身份");
        }
        return new UserRequestContext(tenantId, userId);
    }

    /** 1、清理空白请求头；2、保留有效原值。 */
    private String normalize(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** 1、拒绝空身份；2、限制字符集以保护数据库和 Redis Key。 */
    private boolean isValid(String value) {
        return value != null && ID_PATTERN.matcher(value).matches();
    }
}
