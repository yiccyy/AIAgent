package com.aiagent.agent.task.service;

import com.aiagent.agent.tool.model.ToolExecutionResult;
import com.aiagent.agent.tool.model.ToolErrorType;

import java.util.Locale;

/**
 * 将内部工具名称和执行状态转换为普通用户能理解的文案。
 *
 * <p>展示层不能直接复用工具名和原始错误，因为 MCP 工具名称可能变化，
 * 且原始错误可能包含内部信息。</p>
 */
public final class ToolDisplayResolver {

    private ToolDisplayResolver() {
    }

    /** 按工具能力返回稳定展示名称，未知工具统一隐藏内部实现名称。 */
    public static String displayName(String toolName) {
        String normalized = toolName == null ? "" : toolName.toLowerCase(Locale.ROOT);
        if (normalized.contains("search_knowledge") || normalized.contains("knowledge")) {
            return "检索知识库";
        }
        if (normalized.contains("metric") || normalized.equals("query_moni") || normalized.equals("query_moni_http")) {
            return "查询服务指标";
        }
        if (normalized.contains("trace")) {
            return "查询调用链";
        }
        if (normalized.contains("log")) {
            return "查询服务日志";
        }
        if (normalized.contains("record_final_reason")) {
            return "记录排查结论";
        }
        if (normalized.contains("submit_task_outcome")) {
            return "提交排查结果";
        }
        return "执行查询";
    }

    /** 将工具结果转成不包含原始输出的用户摘要。 */
    public static String summary(ToolExecutionResult result) {
        return switch (result.getStatus()) {
            case SUCCESS -> result.getEvidenceIds().isEmpty()
                ? "查询完成" : "查询完成，已记录 " + result.getEvidenceIds().size() + " 条证据";
            case SUCCESS_NO_DATA -> "查询完成，未找到匹配数据";
            case REJECTED -> rejectionSummary(result.getErrorType() == null ? null : result.getErrorType().name());
            case FAILED -> "查询失败，未获得有效结果";
            case UNKNOWN -> "查询结果未知";
        };
    }

    /** 按数据库生命周期状态转成前端统一状态。 */
    public static String status(String lifecycleStatus) {
        if (lifecycleStatus == null) {
            return "UNKNOWN";
        }
        return switch (lifecycleStatus) {
            case "SUCCEEDED" -> "SUCCEEDED";
            case "PENDING" -> "PENDING";
            case "RUNNING" -> "RUNNING";
            case "REJECTED" -> "REJECTED";
            case "CANCELLED" -> "CANCELLED";
            case "TIMEOUT", "UNKNOWN" -> "UNKNOWN";
            default -> "FAILED";
        };
    }

    /** 根据数据库状态和证据数量生成安全摘要，避免向前端返回 result_sent_to_model。 */
    public static String summary(String lifecycleStatus, int evidenceCount) {
        return summary(lifecycleStatus, evidenceCount, null);
    }

    /** 历史摘要使用已持久化错误类型，与实时事件展示一致；旧数据没有错误类型时保留通用描述。 */
    public static String summary(String lifecycleStatus, int evidenceCount, String errorType) {
        if ("SUCCEEDED".equals(lifecycleStatus)) {
            return evidenceCount == 0 ? "查询完成" : "查询完成，已记录 " + evidenceCount + " 条证据";
        }
        if ("PENDING".equals(lifecycleStatus)) {
            return "等待执行";
        }
        if ("RUNNING".equals(lifecycleStatus)) {
            return "正在查询";
        }
        if ("REJECTED".equals(lifecycleStatus)) {
            return rejectionSummary(errorType);
        }
        if ("CANCELLED".equals(lifecycleStatus)) {
            return "本次查询未执行";
        }
        if ("UNKNOWN".equals(lifecycleStatus) || "TIMEOUT".equals(lifecycleStatus)) {
            return "查询结果未知";
        }
        return "查询失败，未获得有效结果";
    }

    /** 只按固定错误类型输出安全文案，不透传原始异常、凭证或权限系统内部信息。 */
    private static String rejectionSummary(String errorType) {
        if (ToolErrorType.PERMISSION_DENIED.name().equals(errorType)) {
            return "无权限，查询未执行";
        }
        if (ToolErrorType.PERMISSION_CHECK_UNAVAILABLE.name().equals(errorType)) {
            return "权限校验暂不可用，查询未执行";
        }
        return "本次查询未执行";
    }
}
