package com.aiagent.agent.permission;

import java.util.List;
import lombok.Getter;

/** 公司权限系统的一页完整授权关系，同一次分页必须使用相同快照版本。 */
@Getter
public final class PermissionPage {

    private final List<String> appIds;
    private final String nextCursor;
    private final String snapshotVersion;

    /** 复制返回集合，防止异步适配器修改已经接受的权限数据；空游标表示最后一页。 */
    public PermissionPage(List<String> appIds, String nextCursor, String snapshotVersion) {
        this.appIds = List.copyOf(appIds);
        this.nextCursor = nextCursor;
        this.snapshotVersion = snapshotVersion;
    }
}
