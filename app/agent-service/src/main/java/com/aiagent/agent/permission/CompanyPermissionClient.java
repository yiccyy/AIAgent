package com.aiagent.agent.permission;

import com.aiagent.agent.common.user.UserRequestContext;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** 公司权限与资源目录的适配边界，不把内部鉴权协议暴露给模型。 */
public interface CompanyPermissionClient {

    /** 查询用户完整授权集合的一页；游标为空表示首页，不得只返回本次请求涉及的服务。 */
    PermissionPage queryPermissions(UserRequestContext user, String cursor, int pageSize);

    /**
     * 解析工具实际访问的全部服务，例如集群归属、Trace 范围和知识检索范围。
     * 必须使用可信资源目录，不得直接回显模型声称的 appid；无法确定完整范围时抛出不可用异常。
     */
    Set<String> resolveAppIds(UserRequestContext user, String toolName, JsonNode arguments);
}
