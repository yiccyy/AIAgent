package com.aiagent.agent.observability.management;

import lombok.Getter;

/** 有限错误代码用于管理接口，禁止把数据库或密码错误正文回传浏览器。 */
@Getter
public class ObservationException extends RuntimeException {
    private final int status;
    private final String code;

    /** 装配本组件需要的可信配置与数据访问依赖。 */
    public ObservationException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    /** 统一拒绝非法筛选和游标。 */
    public static ObservationException invalid(String message) {
        return new ObservationException(400, "OBS_INVALID_REQUEST", message);
    }

    /** 隐藏对象是否属于另一租户，防止通过状态差异枚举任务。 */
    public static ObservationException notFound() {
        return new ObservationException(404, "OBS_NOT_FOUND", "记录不存在或无权访问");
    }
}
