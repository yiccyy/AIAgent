package com.aiagent.eval.devops;

import java.util.Map;
import java.util.Set;

/** Python Case 工具名与 Java Agent 实际工具名的唯一映射表。 */
public final class ToolNameMapping {

    private static final Map<String, String> PYTHON_TO_JAVA = Map.ofEntries(
        Map.entry("find_service_entry", "findServiceEntry"),
        Map.entry("query_log", "query_log"),
        Map.entry("query_trace_id_by_condition", "query_trace_id_by_condition"),
        Map.entry("query_app_list_by_tracelog", "query_app_list_by_tracelog"),
        Map.entry("query_log_list_by_tracelog", "query_log_list_by_tracelog"),
        Map.entry("query_navigator_rate_limit_rules", "query_navigator_rate_limit_rules"),
        Map.entry("query_redis_cluster_by_app_id", "query_redis_cluster_by_app_id"),
        Map.entry("query_redis_value_by_redis_key", "query_redis_value_by_redis_key"),
        Map.entry("query_moni", "query_moni"),
        Map.entry("query_moni_http", "query_moni_http"),
        Map.entry("query_service_release_history", "query_service_release_history"),
        Map.entry("query_paladin_config", "query_paladin_config"),
        Map.entry("record_possible_reason", "recordPossibleReason"),
        Map.entry("update_possible_reason_status", "updatePossibleReasonStatus"),
        Map.entry("record_final_reason", "recordFinalReason"),
        Map.entry("submit_task_outcome", "submitTaskOutcome"));

    private static final Set<String> INTERNAL_TOOLS = Set.of(
        "recordPossibleReason", "updatePossibleReasonStatus", "recordFinalReason", "submitTaskOutcome");

    private ToolNameMapping() { }

    /** 将 Python 标注中的工具名转换成 Java Agent 真实注册名。 */
    public static String toJava(String pythonName) {
        return PYTHON_TO_JAVA.getOrDefault(pythonName, pythonName);
    }

    /** 判断工具是否属于 Agent 内部控制工具，而不是 MCP 取证工具。 */
    public static boolean isInternal(String javaName) {
        return INTERNAL_TOOLS.contains(javaName);
    }
}
