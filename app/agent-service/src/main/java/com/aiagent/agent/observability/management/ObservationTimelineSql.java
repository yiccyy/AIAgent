package com.aiagent.agent.observability.management;

import java.util.List;

/** 时间线只联合白名单元数据，不读取消息、参数、工具结果或模型内部思考。 */
final class ObservationTimelineSql {
    private final String batches;

    /** 复用已经区分真实记录与历史推导的批次查询。 */
    ObservationTimelineSql(String batches) {
        this.batches = "(" + batches + ") b";
    }

    /** 所有来源统一投影后再进行有界排序，禁止在内存加载全量执行记录。 */
    String query() {
        return String.join(" UNION ALL ", List.of(taskStart(), taskEnd(), models(), tools(), stages(), batch(),
            appended(), firstAnswer()));
    }

    /** 任务进入是事实点，不将运行中的任务状态解释为开始失败。 */
    private String taskStart() {
        return "SELECT 'task:start' AS id,'TASK_START' AS kind,'任务开始' AS label,NULL AS parentId,"
            + "NULL AS modelRound,NULL AS batchNo,NULL AS toolCallId,'SUCCEEDED' AS status,"
            + "t.started_at AS startedAt,t.started_at AS completedAt,NULL AS durationMs,NULL AS errorClass,"
            + "t.started_at AS sortAt,t.started_at AS observedAt,JSON_OBJECT('mode',t.mode_snapshot) AS detailsJson "
            + "FROM agent_task t WHERE t.tenant_id=:tenant AND t.id=:task";
    }

    /** 任务终态与SSE写出独立记录，生成结束不冒充回答已送达。 */
    private String taskEnd() {
        return "SELECT 'task:end','TASK_END','任务结束',NULL,NULL,NULL,NULL,t.status,"
            + "t.completed_at,t.completed_at,NULL,t.error_code,t.completed_at,t.completed_at,"
            + "JSON_OBJECT('outcome',t.outcome,'currentStage',t.current_stage) "
            + "FROM agent_task t WHERE t.tenant_id=:tenant AND t.id=:task AND t.completed_at IS NOT NULL";
    }

    /** 主循环使用原始轮次，辅助模型保留用途及独立标识，不猜测其父阶段。 */
    private String models() {
        return "SELECT " + ObservationTaskFilter.modelNodeId("m") + ",'MODEL','模型调用','task:start',"
            + "m.model_round,NULL,NULL,m.status,m.started_at,m.completed_at,m.duration_ms,m.error_class,"
            + "m.started_at,m.started_at,JSON_OBJECT('callId',m.call_id,'purpose',m.purpose,"
            + "'provider',m.provider,'model',m.model,'modelVersion',m.model_version,'promptHash',m.prompt_hash,"
            + "'configHash',m.config_hash,'usageSource',m.usage_source,'promptTokens',m.prompt_tokens,"
            + "'completionTokens',m.completion_tokens,'totalTokens',m.total_tokens,'firstTextMs',m.first_text_ms) "
            + "FROM observation_model_view m WHERE m.tenant_id=:tenant AND m.task_id=:task "
            + "AND m.purpose<>'EVALUATION'";
    }

    /** 工具直接关联真实批次，检索仅作为对应调用的子信息，不重复增加串行节点。 */
    private String tools() {
        String batch = "COALESCE(x.batch_no,(SELECT MIN(e.tool_batch_no) FROM conversation_event e "
            + "WHERE e.task_id=x.task_id AND e.tool_call_id=x.tool_call_id))";
        return "SELECT CONCAT('tool:',x.tool_call_id),'TOOL','工具调用',CONCAT('batch:'," + batch + "),"
            + batch + "," + batch + ",x.tool_call_id,x.status,x.started_at,x.completed_at,"
            + "CASE WHEN x.started_at IS NULL THEN NULL ELSE x.duration_ms END,x.error_type,"
            + "x.created_at,x.created_at,JSON_OBJECT('toolName',x.tool_name,"
            + "'attempts',x.attempts,'callIndex',x.call_index,'queueMs',x.queue_ms,"
            + "'searchType'," + searchField("stage_type") + ",'resultCount'," + searchField("result_count") + ") "
            + "FROM tool_execution x JOIN agent_task t ON t.id=x.task_id "
            + "WHERE t.tenant_id=:tenant AND t.id=:task";
    }

    /** 只按明确toolCallId读取检索元数据，旧记录缺少关联时不按时间猜测。 */
    private String searchField(String column) {
        return "(SELECT s." + column + " FROM task_stage_observation s WHERE s.tenant_id=:tenant "
            + "AND s.task_id=x.task_id AND s.tool_call_id=x.tool_call_id "
            + "AND s.stage_type IN ('KNOWLEDGE_SEARCH','SERVICE_ENTRY_SEARCH') ORDER BY s.id DESC LIMIT 1)";
    }

    /** 1、保留真实端点；2、对任务结束后仍运行的阶段标记未知；3、不覆盖原始记录或补造终点。 */
    private String stages() {
        String unknown = "s.status='RUNNING' AND t.status IN ('COMPLETED','FAILED','CANCELLED','INTERRUPTED')";
        return "SELECT CONCAT('stage:',COALESCE(s.node_id,CAST(s.id AS CHAR))),s.stage_type,'执行阶段',"
            + "CASE WHEN s.tool_call_id IS NOT NULL THEN CONCAT('tool:',s.tool_call_id) "
            + "WHEN s.model_round IS NOT NULL THEN CONCAT('model:',s.model_round) "
            + "WHEN s.stage_type='CONTEXT_PREPARE' THEN 'task:start' ELSE NULL END,"
            + "s.model_round,NULL,s.tool_call_id,CASE WHEN " + unknown + " THEN 'UNKNOWN' ELSE s.status END,"
            + "s.started_at,s.completed_at,s.duration_ms,CASE WHEN " + unknown
            + " THEN 'STAGE_RESULT_UNKNOWN' ELSE s.error_class END,"
            + "COALESCE(s.started_at,s.created_at),s.created_at,JSON_OBJECT('tokenBefore',s.token_before,"
            + "'tokenAfter',s.token_after,'tokenBudget',s.token_budget,'resultCount',s.result_count,"
            + "'recordedStatus',s.status,'taskStatus',t.status) "
            + "FROM task_stage_observation s JOIN agent_task t ON t.id=s.task_id AND t.tenant_id=s.tenant_id "
            + "WHERE s.tenant_id=:tenant AND s.task_id=:task "
            + "AND s.status<>'NOT_APPLICABLE' AND NOT (s.stage_type IN ('KNOWLEDGE_SEARCH','SERVICE_ENTRY_SEARCH') "
            + "AND s.tool_call_id IS NOT NULL "
            + "AND EXISTS (SELECT 1 FROM tool_execution x WHERE x.task_id=s.task_id "
            + "AND x.tool_call_id=s.tool_call_id))";
    }

    /** 批次时间采用真实墙钟端点，历史无法确认回填的记录保留UNKNOWN。 */
    private String batch() {
        return "SELECT CONCAT('batch:',b.batchNo),'BATCH','工具批次',CONCAT('model:',b.batchNo),"
            + "b.batchNo,b.batchNo,NULL,b.barrierStatus,b.startedAt,b.allTerminalAt,b.wallMs,NULL,"
            + "COALESCE(b.plannedAt,b.createdAt),COALESCE(b.plannedAt,b.createdAt),"
            + "JSON_OBJECT('plannedCount',b.plannedCount,'terminalCount',b.terminalCount,'plannedAt',"
            + utcTime("b.plannedAt") + ",'allTerminalAt'," + utcTime("b.allTerminalAt")
            + ",'resultsAppendedAt'," + utcTime("b.resultsAppendedAt") + ","
            + "'barrierStatus',b.barrierStatus,'source',b.source) FROM " + batches;
    }

    /** 明确存储UTC的时间进入JSON时补全Z，避免浏览器把无偏移字符串按本地时区解释。 */
    private String utcTime(String column) {
        return "DATE_FORMAT(" + column + ",'%Y-%m-%dT%H:%i:%s.%fZ')";
    }

    /** 只有汇聚回填记录存在才生成结果回填节点，工具全部终态不能替代该事实。 */
    private String appended() {
        return "SELECT CONCAT('append:',b.batchNo),'RESULT_APPEND','工具结果完整回填',CONCAT('batch:',b.batchNo),"
            + "b.batchNo,b.batchNo,NULL,'SUCCEEDED',b.resultsAppendedAt,b.resultsAppendedAt,NULL,NULL,"
            + "b.resultsAppendedAt,b.resultsAppendedAt,JSON_OBJECT('plannedCount',b.plannedCount,"
            + "'terminalCount',b.terminalCount) FROM " + batches + " WHERE b.resultsAppendedAt IS NOT NULL";
    }

    /** 首段耗时来自服务端实际写出，不从模型文本或任务结束倒推。 */
    private String firstAnswer() {
        return "SELECT 'answer:first','FIRST_ANSWER','首段回答写出','task:start',NULL,NULL,NULL,'SUCCEEDED',"
            + "o.first_answer_at,o.first_answer_at,o.first_answer_ms,NULL,o.first_answer_at,o.first_answer_at,"
            + "JSON_OBJECT('measurement','SERVER_SSE_WRITE') FROM task_observation o "
            + "WHERE o.tenant_id=:tenant AND o.task_id=:task AND o.first_answer_at IS NOT NULL";
    }
}
