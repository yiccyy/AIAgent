package com.aiagent.agent.observability.management;

/** 统一聚合下钻与列表的来源、时间和状态，禁止把调用异常误筛成任务失败。 */
final class ObservationTaskFilter {
    private final ObservationRange range;

    /** 只保存已经过边界校验的查询条件。 */
    ObservationTaskFilter(ObservationRange range) {
        this.range = range;
    }

    /** 主查询只使用EXISTS，不因同一任务有多个异常调用而重复返回任务。 */
    String condition() {
        String conditions = "t.tenant_id=:tenant AND (:mode='ALL' OR t.mode_snapshot=:mode)";
        conditions += range.getStatus().isEmpty() ? "" : " AND t.status=:status";
        conditions += range.getOutcome().isEmpty() ? "" : " AND t.outcome=:outcome";
        conditions += range.getErrorClass().isEmpty() ? "" : " AND t.error_code=:errorClass";
        if ("TASK".equals(range.getSource())) {
            return conditions + " AND " + time("t") + ">=:from AND " + time("t") + "<:to";
        }
        return conditions + " AND EXISTS (SELECT 1 FROM " + table() + " WHERE " + calls() + ")";
    }

    /** 排序时间与实际筛选窗口相同，跨窗口开始但在窗口内结束的任务不会漏查。 */
    String sortTime() {
        return "TASK".equals(range.getSource()) ? time("t")
            : "(SELECT MAX(" + time("x") + ") FROM " + table() + " WHERE " + calls() + ")";
    }

    /** 返回真实匹配节点，长任务可直接使用focusId定位，不靠前端扫描全量调用。 */
    String matchedNode() {
        if ("TASK".equals(range.getSource())) {
            return "NULL";
        }
        String id = "MODEL".equals(range.getSource()) ? modelNodeId("x") : "CONCAT('tool:',x.tool_call_id)";
        return "(SELECT " + id + " FROM " + table() + " WHERE " + calls()
            + " ORDER BY " + time("x") + " DESC," + id + " DESC LIMIT 1)";
    }

    /** 主模型和旧主调用使用轮次，辅助模型使用独立callId，避免摘要占用主循环轮次。 */
    static String modelNodeId(String alias) {
        return "CASE WHEN " + alias + ".purpose IN ('MAIN_LOOP','LEGACY_UNKNOWN') AND " + alias
            + ".model_round IS NOT NULL THEN CONCAT('model:'," + alias + ".model_round) "
            + "ELSE CONCAT('model-call:'," + alias + ".call_id) END";
    }

    /** 调用关联限定可信任务及租户，模型评测默认与在线业务分开。 */
    private String calls() {
        String condition = "x.task_id=t.id AND " + time("x") + ">=:from AND " + time("x") + "<:to";
        if ("MODEL".equals(range.getSource())) {
            condition += " AND x.tenant_id=t.tenant_id AND x.purpose<>'EVALUATION'";
        } else if (!range.getToolName().isEmpty()) {
            condition += " AND x.tool_name=:toolName";
        }
        // 实际执行筛选绑定调用事实，不能用任务终态代替工具执行结果。
        condition += range.isExecutionOnly()
            ? " AND x.started_at IS NOT NULL AND " + ObservationToolSummary.TERMINAL : "";
        return condition + status();
    }

    /** 异常集合与总览保持一致，工具预检拒绝保留原始状态供详情解释。 */
    private String status() {
        if (range.getSourceStatus().isEmpty()) {
            return "";
        }
        if (!"ABNORMAL".equals(range.getSourceStatus())) {
            return " AND x.status=:sourceStatus";
        }
        String states = "MODEL".equals(range.getSource())
            ? "'FAILED','TIMEOUT','CANCELLED','UNKNOWN'" : "'FAILED','TIMEOUT','CANCELLED','UNKNOWN','REJECTED'";
        return " AND x.status IN (" + states + ")";
    }

    /** 时间列和来源表仅由枚举选择，浏览器输入不能成为SQL标识符。 */
    private String time(String alias) {
        return alias + ("COMPLETED_AT".equals(range.getTimeField()) ? ".completed_at" : ".started_at");
    }

    /** 来源固定，避免任意表名注入。 */
    private String table() {
        return "MODEL".equals(range.getSource()) ? "observation_model_view x" : "tool_execution x";
    }
}
