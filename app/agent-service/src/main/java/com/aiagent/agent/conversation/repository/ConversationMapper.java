package com.aiagent.agent.conversation.repository;

import com.aiagent.agent.conversation.entity.ConversationEntity;
import com.aiagent.agent.conversation.entity.ConversationEventEntity;
import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.entity.ConversationSummaryEntity;
import com.aiagent.agent.problem.entity.EvidenceEntity;
import com.aiagent.agent.problem.entity.PossibleReasonEntity;
import com.aiagent.agent.problem.entity.ProblemEntity;
import com.aiagent.agent.problem.entity.ReasonEvidenceRelationEntity;
import com.aiagent.agent.task.entity.AgentEventEntity;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import com.aiagent.agent.task.entity.AnswerClaimEntity;
import com.aiagent.agent.task.entity.ModelCallUsageEntity;
import com.aiagent.agent.task.entity.ToolExecutionEntity;

import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 会话、消息、任务和摘要的 MyBatis 数据库映射器。
 */
@Mapper
public interface ConversationMapper {

    /** 1、写入新会话；2、初始状态固定为 ACTIVE。 */
    @Insert("""
        INSERT INTO conversation (
            id, tenant_id, user_id, title, title_source, status, mode, active_problem_id,
            next_sequence, version, created_at, updated_at
        ) VALUES (
            #{id}, #{tenantId}, #{userId}, #{title}, #{titleSource}, #{status}, #{mode}, #{activeProblemId},
            #{nextSequence}, #{version}, #{createdAt}, #{updatedAt}
        )
        """)
    int insertConversation(ConversationEntity conversation);

    /** 1、按所有者查询会话；2、排除已删除记录。 */
    @Select("""
        SELECT * FROM conversation
        WHERE id = #{id} AND tenant_id = #{tenantId} AND user_id = #{userId} AND status != 'DELETED'
        """)
    ConversationEntity findConversation(@Param("id") String id, @Param("tenantId") String tenantId,
        @Param("userId") String userId);

    /** 1、锁定会话行；2、为上一条助手消息校验和序号分配提供事务边界。 */
    @Select("""
        SELECT * FROM conversation
        WHERE id = #{id} AND tenant_id = #{tenantId} AND user_id = #{userId}
        FOR UPDATE
        """)
    ConversationEntity lockConversation(@Param("id") String id, @Param("tenantId") String tenantId,
        @Param("userId") String userId);

    /** 锁定会话并分配事件序号，供任务内事件追加使用。 */
    @Select("""
        SELECT * FROM conversation WHERE id = #{conversationId} FOR UPDATE
        """)
    ConversationEntity lockConversationById(@Param("conversationId") String conversationId);

    /** 更新下一条事件序号，必须在会话行锁范围内调用。 */
    @Update("""
        UPDATE conversation SET next_event_sequence = #{nextSequence}, updated_at = #{updatedAt}
        WHERE id = #{conversationId}
        """)
    int updateNextEventSequence(@Param("conversationId") String conversationId,
        @Param("nextSequence") long nextSequence, @Param("updatedAt") Instant updatedAt);

    /** 1、读取当前问题；2、限定租户和用户，避免跨问题访问。 */
    @Select("""
        SELECT * FROM problem
        WHERE id = #{id} AND tenant_id = #{tenantId} AND user_id = #{userId}
        """)
    ProblemEntity findProblem(@Param("id") String id, @Param("tenantId") String tenantId,
        @Param("userId") String userId);

    /** 1、锁定当前问题；2、为任务创建和问题状态更新提供事务边界。 */
    @Select("""
        SELECT * FROM problem
        WHERE id = #{id} AND conversation_id = #{conversationId}
          AND tenant_id = #{tenantId} AND user_id = #{userId}
        FOR UPDATE
        """)
    ProblemEntity lockProblem(@Param("id") String id, @Param("conversationId") String conversationId,
        @Param("tenantId") String tenantId, @Param("userId") String userId);

    /** 1、创建持续问题；2、初始状态固定为 OPEN。 */
    @Insert("""
        INSERT INTO problem (
            id, conversation_id, tenant_id, user_id, title, status, current_stage, timezone,
            version, created_at, updated_at
        ) VALUES (
            #{id}, #{conversationId}, #{tenantId}, #{userId}, #{title}, #{status}, #{currentStage}, #{timezone},
            #{version}, #{createdAt}, #{updatedAt}
        )
        """)
    int insertProblem(ProblemEntity problem);

    /** 1、清除等待用户信息；2、按问题版本原子恢复为 OPEN。 */
    @Update("""
        UPDATE problem
        SET status = 'OPEN', waiting_type = NULL, waiting_data = NULL,
            waiting_task_id = NULL, waiting_problem_version = NULL,
            version = version + 1, updated_at = #{updatedAt}
        WHERE id = #{id} AND version = #{version} AND status = 'WAITING_USER'
        """)
    int reopenProblem(@Param("id") String id, @Param("version") long version,
        @Param("updatedAt") Instant updatedAt);

    /** 1、暂停旧 Problem；2、按版本阻止并发请求覆盖问题关系。 */
    @Update("""
        UPDATE problem
        SET status = 'PAUSED', version = version + 1, updated_at = #{updatedAt}
        WHERE id = #{id} AND version = #{version} AND status IN ('OPEN', 'WAITING_USER', 'RESOLVED')
        """)
    int pauseProblem(@Param("id") String id, @Param("version") long version,
        @Param("updatedAt") Instant updatedAt);

    /** 1、按更新时间倒序分页；2、按归档开关筛选用户可见会话。 */
    @Select("""
        SELECT * FROM conversation
        WHERE tenant_id = #{tenantId} AND user_id = #{userId}
          AND status = #{status}
        ORDER BY updated_at DESC, id DESC
        LIMIT #{limit} OFFSET #{offset}
        """)
    List<ConversationEntity> listConversations(@Param("tenantId") String tenantId,
        @Param("userId") String userId, @Param("status") String status,
        @Param("limit") int limit, @Param("offset") long offset);

    /** 1、更新用户标题并标记来源；2、只允许操作未删除会话。 */
    @Update("""
        UPDATE conversation
        SET title = #{title}, title_source = 'USER', updated_at = #{updatedAt}, version = version + 1
        WHERE id = #{id} AND tenant_id = #{tenantId} AND user_id = #{userId} AND status != 'DELETED'
        """)
    int renameConversation(@Param("id") String id, @Param("tenantId") String tenantId,
        @Param("userId") String userId, @Param("title") String title,
        @Param("updatedAt") Instant updatedAt);

    /** 1、更新归档状态；2、禁止正在执行任务的会话切换生命周期。 */
    @Update("""
        UPDATE conversation
        SET status = #{status}, archived_at = #{archivedAt}, updated_at = #{updatedAt}, version = version + 1
        WHERE id = #{id} AND tenant_id = #{tenantId} AND user_id = #{userId}
          AND status != 'DELETED' AND active_task_id IS NULL
        """)
    int updateArchiveStatus(@Param("id") String id, @Param("tenantId") String tenantId,
        @Param("userId") String userId, @Param("status") String status,
        @Param("archivedAt") Instant archivedAt, @Param("updatedAt") Instant updatedAt);

    /** 1、软删除会话；2、保留删除时间供三十天后清理。 */
    @Update("""
        UPDATE conversation
        SET status = 'DELETED', deleted_at = #{deletedAt}, updated_at = #{deletedAt}, version = version + 1
        WHERE id = #{id} AND tenant_id = #{tenantId} AND user_id = #{userId}
          AND status != 'DELETED' AND active_task_id IS NULL
        """)
    int softDeleteConversation(@Param("id") String id, @Param("tenantId") String tenantId,
        @Param("userId") String userId, @Param("deletedAt") Instant deletedAt);

    /** 1、恢复软删除会话；2、恢复后统一回到 ACTIVE。 */
    @Update("""
        UPDATE conversation
        SET status = 'ACTIVE', deleted_at = NULL, archived_at = NULL,
            updated_at = #{updatedAt}, version = version + 1
        WHERE id = #{id} AND tenant_id = #{tenantId} AND user_id = #{userId} AND status = 'DELETED'
        """)
    int restoreConversation(@Param("id") String id, @Param("tenantId") String tenantId,
        @Param("userId") String userId, @Param("updatedAt") Instant updatedAt);

    /**
     * 1、首轮先写入兜底标题；2、标记活动任务；3、最后推进消息序号。
     *
     * <p>为什么标题必须先更新：MySQL 单表 UPDATE 按从左到右计算赋值，先递增序号会让首轮判断失效。</p>
     */
    @Update("""
        UPDATE conversation
        SET title = CASE
                WHEN next_sequence = 1 AND title_source = 'DEFAULT' THEN #{firstTitle}
                ELSE title
            END,
            title_source = CASE
                WHEN next_sequence = 1 AND title_source = 'DEFAULT' THEN 'FALLBACK'
                ELSE title_source
            END,
            active_task_id = #{taskId}, active_problem_id = #{problemId}, next_sequence = next_sequence + 3,
            updated_at = #{updatedAt}, version = version + 1
        WHERE id = #{id} AND active_task_id IS NULL AND status = 'ACTIVE'
        """)
    int activateTask(@Param("id") String id, @Param("taskId") String taskId,
        @Param("problemId") String problemId, @Param("firstTitle") String firstTitle,
        @Param("updatedAt") Instant updatedAt);

    /** 只允许模型覆盖自动兜底标题，用户手工标题和已生成标题都保持不变。 */
    @Update("""
        UPDATE conversation
        SET title = #{title}, title_source = 'MODEL', updated_at = #{updatedAt}, version = version + 1
        WHERE id = #{id} AND tenant_id = #{tenantId} AND user_id = #{userId}
          AND status != 'DELETED' AND title_source = 'FALLBACK'
        """)
    int updateGeneratedTitle(@Param("id") String id, @Param("tenantId") String tenantId,
        @Param("userId") String userId, @Param("title") String title,
        @Param("updatedAt") Instant updatedAt);

    /** 1、清除指定任务的执行中标记；2、防止旧任务清除新任务状态。 */
    @Update("""
        UPDATE conversation
        SET active_task_id = NULL, updated_at = #{updatedAt}, version = version + 1
        WHERE id = #{conversationId} AND active_task_id = #{taskId}
        """)
    int clearActiveTask(@Param("conversationId") String conversationId,
        @Param("taskId") String taskId, @Param("updatedAt") Instant updatedAt);

    /** 1、按执行权完成任务；2、阻止失去执行权的旧实例写入任务终态。 */
    @Update("""
        UPDATE agent_task
        SET status = #{status}, model_request_count = #{modelRequestCount}, error_code = #{errorCode},
            error_message = #{errorMessage}, outcome = #{outcome}, stop_reason = #{stopReason},
            current_executor_id = NULL, execution_deadline_at = NULL,
            completed_at = #{completedAt}, updated_at = #{completedAt}
        WHERE id = #{id} AND status = 'RUNNING'
          AND current_executor_id = #{executorId} AND execution_version = #{executionVersion}
        """)
    int completeTaskWithExecutor(@Param("id") String id, @Param("status") String status,
        @Param("modelRequestCount") int modelRequestCount, @Param("errorCode") String errorCode,
        @Param("errorMessage") String errorMessage, @Param("outcome") String outcome,
        @Param("stopReason") String stopReason, @Param("executorId") String executorId,
        @Param("executionVersion") long executionVersion, @Param("completedAt") Instant completedAt);

    /** 1、按任务结果推进 Problem；2、在同一事务中保存等待用户所需的版本信息。 */
    @Update("""
        UPDATE problem
        SET status = #{status}, current_stage = #{currentStage}, waiting_type = #{waitingType},
            waiting_data = #{waitingData}, waiting_task_id = #{waitingTaskId},
            waiting_problem_version = #{waitingProblemVersion},
            conclusion = CASE WHEN #{status} = 'RESOLVED' THEN #{conclusion} ELSE conclusion END,
            confidence = CASE WHEN #{status} = 'RESOLVED' THEN #{confidence} ELSE confidence END,
            next_step = CASE WHEN #{status} = 'RESOLVED' THEN #{nextStep} ELSE next_step END,
            updated_at = #{updatedAt},
            version = version + 1
        WHERE id = #{id} AND version = #{version}
        """)
    int updateProblemAfterTask(@Param("id") String id, @Param("version") long version,
        @Param("status") String status, @Param("currentStage") String currentStage,
        @Param("waitingType") String waitingType, @Param("waitingData") String waitingData,
        @Param("waitingTaskId") String waitingTaskId, @Param("waitingProblemVersion") Long waitingProblemVersion,
        @Param("conclusion") String conclusion, @Param("confidence") String confidence,
        @Param("nextStep") String nextStep,
        @Param("updatedAt") Instant updatedAt);

    /** 1、写入会话消息；2、回填数据库自增消息 ID。 */
    @Insert("""
        INSERT INTO conversation_message (
            conversation_id, sequence_no, task_id, problem_id, previous_message_id, role, status,
            content, included_in_context, created_at, completed_at
        ) VALUES (
            #{conversationId}, #{sequenceNo}, #{taskId}, #{problemId}, #{previousMessageId}, #{role}, #{status},
            #{content}, #{includedInContext}, #{createdAt}, #{completedAt}
        )
        """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertMessage(ConversationMessageEntity message);

    /** 写入一条可重放会话事件，并回填数据库事件主键。 */
    @Insert("""
        INSERT INTO conversation_event (
            conversation_id, sequence_no, task_id, problem_id, event_type, role,
            model_round, tool_batch_no, call_index, content, tool_call_id, tool_name,
            tool_arguments_json, tool_execution_id, status, created_at
        ) VALUES (
            #{conversationId}, #{sequenceNo}, #{taskId}, #{problemId}, #{eventType}, #{role},
            #{modelRound}, #{toolBatchNo}, #{callIndex}, #{content}, #{toolCallId}, #{toolName},
            #{toolArgumentsJson}, #{toolExecutionId}, #{status}, #{createdAt}
        )
        """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertConversationEvent(ConversationEventEntity event);

    /** 按会话顺序读取事件，供缓存重建和模型上下文构建使用。 */
    @Select("""
        SELECT ce.*, te.result_path AS snapshot_key
        FROM conversation_event ce
        LEFT JOIN tool_execution te
          ON te.task_id = ce.task_id AND te.tool_call_id = ce.tool_call_id
        WHERE ce.conversation_id = #{conversationId}
        ORDER BY ce.sequence_no ASC
        """)
    List<ConversationEventEntity> listConversationEvents(@Param("conversationId") String conversationId);

    /** 按任务读取事件，任务终态后用于追加 Redis 热缓存。 */
    @Select("""
        SELECT ce.*, te.result_path AS snapshot_key
        FROM conversation_event ce
        LEFT JOIN tool_execution te
          ON te.task_id = ce.task_id AND te.tool_call_id = ce.tool_call_id
        WHERE ce.task_id = #{taskId}
        ORDER BY ce.sequence_no ASC
        """)
    List<ConversationEventEntity> listTaskConversationEvents(@Param("taskId") String taskId);

    /** 1、读取最新完成的助手消息；2、作为新任务上一条消息的唯一合法值。 */
    @Select("""
        SELECT * FROM conversation_message
        WHERE conversation_id = #{conversationId} AND role = 'ASSISTANT'
          AND status = 'COMPLETED' AND included_in_context = 1
        ORDER BY sequence_no DESC LIMIT 1
        """)
    ConversationMessageEntity findLatestCompletedAssistantMessage(@Param("conversationId") String conversationId);

    /**
     * 1、分页读取公开历史；2、仅返回用户和助手消息；
     * 3、保留失败、取消状态供页面展示。
     */
    @Select("""
        SELECT * FROM conversation_message
        WHERE conversation_id = #{conversationId}
          AND role IN ('USER', 'ASSISTANT')
          AND (#{afterId} IS NULL OR id > #{afterId})
        ORDER BY id ASC LIMIT #{limit}
        """)
    List<ConversationMessageEntity> listMessages(@Param("conversationId") String conversationId,
        @Param("afterId") Long afterId, @Param("limit") int limit);

    /** 1、按主键读取消息；2、限定会话避免跨会话引用。 */
    @Select("""
        SELECT * FROM conversation_message WHERE id = #{id} AND conversation_id = #{conversationId}
        """)
    ConversationMessageEntity findMessage(@Param("conversationId") String conversationId,
        @Param("id") Long id);

    /** 1、读取可进入上下文的历史；2、排除失败、取消和未完成消息。 */
    @Select("""
        SELECT * FROM conversation_message
        WHERE conversation_id = #{conversationId} AND included_in_context = 1
          AND status = 'COMPLETED' AND role IN ('USER', 'ASSISTANT')
        ORDER BY sequence_no ASC
        """)
    List<ConversationMessageEntity> listContextMessages(@Param("conversationId") String conversationId);

    /** 1、按顺序读取完整会话历史；2、用于重新生成 Redis 缓存和会话摘要。 */
    @Select("""
        SELECT * FROM conversation_message
        WHERE conversation_id = #{conversationId}
        ORDER BY sequence_no ASC
        """)
    List<ConversationMessageEntity> listAllMessages(@Param("conversationId") String conversationId);

    /** 1、更新助手完整回答和消息状态；2、控制该消息是否可以进入后续上下文。 */
    @Update("""
        UPDATE conversation_message
        SET content = #{content}, status = #{status}, included_in_context = #{includedInContext},
            completed_at = #{completedAt}
        WHERE id = #{id} AND task_id = #{taskId}
        """)
    int completeAssistantMessage(@Param("id") Long id, @Param("taskId") String taskId,
        @Param("content") String content, @Param("status") String status,
        @Param("includedInContext") boolean includedInContext,
        @Param("completedAt") Instant completedAt);

    /** 1、周期性保存流式部分回答；2、仅更新仍在运行的助手占位消息。 */
    @Update("""
        UPDATE conversation_message SET content = #{content}
        WHERE id = #{id} AND task_id = #{taskId} AND role = 'ASSISTANT' AND status = 'PENDING'
        """)
    int savePartialAssistantMessage(@Param("id") Long id, @Param("taskId") String taskId,
        @Param("content") String content);

    /** 1、在成功时开放本轮用户消息；2、失败时继续保留但不加入上下文。 */
    @Update("""
        UPDATE conversation_message
        SET included_in_context = #{includedInContext}, completed_at = #{completedAt}
        WHERE id = #{id} AND task_id = #{taskId}
        """)
    int updateUserMessageContextUsage(@Param("id") Long id, @Param("taskId") String taskId,
        @Param("includedInContext") boolean includedInContext,
        @Param("completedAt") Instant completedAt);

    /** 1、写入任务记录；2、重复请求标识由数据库唯一索引保证。 */
    @Insert("""
        INSERT INTO agent_task (
            id, conversation_id, problem_id, tenant_id, user_id, user_message_id, assistant_message_id,
            idempotency_key, request_hash, status, system_prompt_hash, system_prompt_content,
            outcome, current_stage, checkpoint, query_timezone, query_start_at, query_end_at,
            current_executor_id, execution_version, execution_deadline_at, stop_reason,
            next_event_sequence, heartbeat_deadline_at, started_at, updated_at
        ) VALUES (
            #{id}, #{conversationId}, #{problemId}, #{tenantId}, #{userId}, #{userMessageId}, #{assistantMessageId},
            #{idempotencyKey}, #{requestHash}, #{status}, #{systemPromptHash}, #{systemPromptContent},
            #{outcome}, #{currentStage}, #{checkpoint}, #{queryTimezone}, #{queryStartAt}, #{queryEndAt},
            #{currentExecutorId}, #{executionVersion}, #{executionDeadlineAt}, #{stopReason},
            #{nextEventSequence}, #{heartbeatDeadlineAt}, #{startedAt}, #{updatedAt}
        )
        """)
    int insertTask(AgentTaskEntity task);

    /** 1、按用户读取任务；2、用于取消和事件续传授权。 */
    @Select("""
        SELECT * FROM agent_task
        WHERE id = #{id} AND tenant_id = #{tenantId} AND user_id = #{userId}
        """)
    AgentTaskEntity findTask(@Param("id") String id, @Param("tenantId") String tenantId,
        @Param("userId") String userId);

    /** 1、按主键读取任务并锁行；2、用于再次确认心跳超时状态。 */
    @Select("""
        SELECT * FROM agent_task WHERE id = #{id} FOR UPDATE
        """)
    AgentTaskEntity lockTask(@Param("id") String id);

    /** 1、按会话与重复请求标识查找已有任务；2、重复请求返回同一任务。 */
    @Select("""
        SELECT * FROM agent_task
        WHERE conversation_id = #{conversationId} AND idempotency_key = #{idempotencyKey}
        """)
    AgentTaskEntity findTaskByIdempotency(@Param("conversationId") String conversationId,
        @Param("idempotencyKey") String idempotencyKey);

    /** 1、按会话和用户查询任务；2、按用户消息顺序返回历史任务。 */
    @Select("""
        SELECT * FROM agent_task
        WHERE conversation_id = #{conversationId}
          AND tenant_id = #{tenantId} AND user_id = #{userId}
        ORDER BY user_message_id ASC, id ASC
        LIMIT #{limit}
        """)
    List<AgentTaskEntity> listTasks(@Param("conversationId") String conversationId,
        @Param("tenantId") String tenantId, @Param("userId") String userId, @Param("limit") int limit);

    /** 1、按已授权任务批量读取事件；2、按任务和事件序号保持阶段顺序。 */
    @Select("""
        <script>
        SELECT id, task_id, problem_id, event_sequence, event_type, target_type, target_id,
               event_source, event_data, publish_status, publish_attempts, publish_executor_id,
               publish_version, publish_deadline_at, next_publish_at, published_at, last_publish_error,
               created_at
        FROM agent_event
        WHERE event_type = 'TASK_EVENT'
          AND task_id IN
          <foreach collection="taskIds" item="taskId" open="(" separator="," close=")">
              #{taskId}
          </foreach>
        ORDER BY task_id ASC, event_sequence ASC
        </script>
        """)
    List<AgentEventEntity> listTaskEvents(@Param("taskIds") List<String> taskIds);

    /** 1、更新数据库心跳失效时间；2、只允许更新正在执行的任务。 */
    @Update("""
        UPDATE agent_task SET heartbeat_deadline_at = #{heartbeatDeadlineAt}, updated_at = #{updatedAt}
        WHERE id = #{id} AND status = 'RUNNING'
        """)
    int refreshTaskHeartbeat(@Param("id") String id,
        @Param("heartbeatDeadlineAt") Instant heartbeatDeadlineAt,
        @Param("updatedAt") Instant updatedAt);

    /** 1、只允许未被其他实例占用的任务取得执行权；2、原子刷新执行截止时间。 */
    @Update("""
        UPDATE agent_task
        SET current_executor_id = #{executorId}, execution_deadline_at = #{deadlineAt},
            heartbeat_deadline_at = #{deadlineAt}, updated_at = #{updatedAt}
        WHERE id = #{id} AND status = 'RUNNING'
          AND (current_executor_id IS NULL OR current_executor_id = #{executorId})
        """)
    int tryGetTaskExecutionPermission(@Param("id") String id, @Param("executorId") String executorId,
        @Param("deadlineAt") Instant deadlineAt, @Param("updatedAt") Instant updatedAt);

    /** 1、校验执行实例和版本；2、只更新当前实例持有的任务心跳。 */
    @Update("""
        UPDATE agent_task
        SET execution_deadline_at = #{deadlineAt}, heartbeat_deadline_at = #{deadlineAt}, updated_at = #{updatedAt}
        WHERE id = #{id} AND status = 'RUNNING'
          AND current_executor_id = #{executorId} AND execution_version = #{executionVersion}
        """)
    int refreshTaskExecution(@Param("id") String id, @Param("executorId") String executorId,
        @Param("executionVersion") long executionVersion, @Param("deadlineAt") Instant deadlineAt,
        @Param("updatedAt") Instant updatedAt);

    /** 1、记录跨实例取消请求；2、只有正在执行的任务接受取消。 */
    @Update("""
        UPDATE agent_task SET cancel_requested = 1, updated_at = #{updatedAt}
        WHERE id = #{id} AND tenant_id = #{tenantId} AND user_id = #{userId} AND status = 'RUNNING'
        """)
    int requestTaskCancellation(@Param("id") String id, @Param("tenantId") String tenantId,
        @Param("userId") String userId, @Param("updatedAt") Instant updatedAt);

    /** 1、读取任务取消标记；2、Redis 通知丢失时由执行实例查询 MySQL。 */
    @Select("""
        SELECT cancel_requested FROM agent_task WHERE id = #{id} AND status = 'RUNNING'
        """)
    Boolean isTaskCancellationRequested(@Param("id") String id);

    /** 1、写入任务结束状态；2、保留错误和模型请求次数供问题定位。 */
    @Update("""
        UPDATE agent_task
        SET status = #{status}, model_request_count = #{modelRequestCount}, error_code = #{errorCode},
            error_message = #{errorMessage}, outcome = #{outcome}, stop_reason = #{stopReason},
            completed_at = #{completedAt}, updated_at = #{completedAt}
        WHERE id = #{id} AND status = 'RUNNING'
        """)
    int completeTask(@Param("id") String id, @Param("status") String status,
        @Param("modelRequestCount") int modelRequestCount, @Param("errorCode") String errorCode,
        @Param("errorMessage") String errorMessage, @Param("outcome") String outcome,
        @Param("stopReason") String stopReason, @Param("completedAt") Instant completedAt);

    /** 1、查询心跳或执行租约超时任务；
     * 2、限制单批数量，避免数据库事务执行时间过长。 */
    @Select("""
        SELECT * FROM agent_task
        WHERE status = 'RUNNING'
          AND (heartbeat_deadline_at IS NULL
            OR heartbeat_deadline_at < #{now}
            OR (execution_deadline_at IS NOT NULL AND execution_deadline_at < #{now}))
        ORDER BY heartbeat_deadline_at ASC LIMIT #{limit}
        """)
    List<AgentTaskEntity> listUnresponsiveTasks(@Param("now") Instant now, @Param("limit") int limit);

    /** 1、写入工具执行生命周期记录；2、通过唯一键拒绝重复的工具调用记录。 */
    @Insert("""
        INSERT INTO tool_execution (
            task_id, problem_id, tool_call_id, idempotency_key, tool_name, arguments_json, result_sent_to_model,
            result_path, result_hash, result_size, result_expires_at,
            query_timezone, query_start_at, query_end_at,
            status, error_type, attempts, duration_ms, requested_schema_hash, actual_schema_hash,
            arguments_hash, error_message, started_at, completed_at, created_at, updated_at
        ) VALUES (
            #{taskId}, #{problemId}, #{toolCallId}, #{idempotencyKey}, #{toolName}, #{argumentsJson},
            #{resultSentToModel},
            #{resultPath}, #{resultHash}, #{resultSize}, #{resultExpiresAt},
            #{queryTimezone}, #{queryStartAt}, #{queryEndAt},
            #{status}, #{errorType}, #{attempts}, #{durationMs}, #{requestedSchemaHash}, #{actualSchemaHash},
            #{argumentsHash}, #{errorMessage}, #{startedAt}, #{completedAt}, #{createdAt}, #{updatedAt}
        )
        """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertToolExecution(ToolExecutionEntity execution);

    /** 1、只允许 PENDING 进入 RUNNING；2、记录真正开始调用工具的时间。 */
    @Update("""
        UPDATE tool_execution
        SET status = 'RUNNING', started_at = #{startedAt}, updated_at = #{startedAt}
        WHERE task_id = #{taskId} AND tool_call_id = #{toolCallId} AND status = 'PENDING'
        """)
    int markToolExecutionRunning(@Param("taskId") String taskId, @Param("toolCallId") String toolCallId,
        @Param("startedAt") Instant startedAt);

    /** 1、保存标准工具结果；2、只结束尚未完成的生命周期记录。 */
    @Update("""
        UPDATE tool_execution
        SET result_sent_to_model = #{resultSentToModel}, status = #{status}, error_type = #{errorType},
            error_message = #{errorMessage}, attempts = #{attempts}, duration_ms = #{durationMs},
            result_path = #{resultPath}, result_hash = #{resultHash}, result_size = #{resultSize},
            result_expires_at = #{resultExpiresAt},
            requested_schema_hash = COALESCE(#{requestedSchemaHash}, requested_schema_hash),
            actual_schema_hash = #{actualSchemaHash},
            completed_at = #{completedAt}, updated_at = #{updatedAt}
        WHERE task_id = #{taskId} AND tool_call_id = #{toolCallId}
          AND status IN ('PENDING', 'RUNNING')
        """)
    int completeToolExecution(ToolExecutionEntity execution);

    /** 1、按任务和模型调用标识读取审计记录；2、用于完成事务中的幂等兜底。 */
    @Select("""
        SELECT * FROM tool_execution WHERE task_id = #{taskId} AND tool_call_id = #{toolCallId}
        """)
    ToolExecutionEntity findToolExecution(@Param("taskId") String taskId,
        @Param("toolCallId") String toolCallId);

    /** 1、查找任务遗留的 PENDING 记录；2、确认未进入执行阶段后收敛为 CANCELLED。 */
    @Update("""
        UPDATE tool_execution
        SET status = #{status}, error_type = #{errorType}, error_message = #{errorMessage},
            completed_at = #{completedAt}, updated_at = #{completedAt}
        WHERE task_id = #{taskId} AND status = 'PENDING'
        """)
    int completePendingToolExecutions(@Param("taskId") String taskId, @Param("status") String status,
        @Param("errorType") String errorType, @Param("errorMessage") String errorMessage,
        @Param("completedAt") Instant completedAt);

    /** 1、查找任务遗留的 RUNNING 记录；2、无法确认远端是否执行后收敛为 UNKNOWN。 */
    @Update("""
        UPDATE tool_execution
        SET status = #{status}, error_type = #{errorType}, error_message = #{errorMessage},
            completed_at = #{completedAt}, updated_at = #{completedAt}
        WHERE task_id = #{taskId} AND status = 'RUNNING'
        """)
    int completeRunningToolExecutions(@Param("taskId") String taskId, @Param("status") String status,
        @Param("errorType") String errorType, @Param("errorMessage") String errorMessage,
        @Param("completedAt") Instant completedAt);

    /** 1、按任务读取工具执行记录；2、用于问题定位和集成测试。 */
    @Select("""
        SELECT * FROM tool_execution WHERE task_id = #{taskId} ORDER BY id ASC
        """)
    List<ToolExecutionEntity> listToolExecutions(@Param("taskId") String taskId);

    /** 1、按任务和模型轮次幂等写入；2、重试时使用最新终态覆盖未完整记录。 */
    @Insert("""
        INSERT INTO model_call_usage (
            task_id, model_request_number, usage_source, prompt_tokens, completion_tokens,
            total_tokens, first_token_duration_ms, duration_ms, status, error_type,
            started_at, completed_at, updated_at
        ) VALUES (
            #{taskId}, #{modelRequestNumber}, #{usageSource}, #{promptTokens}, #{completionTokens},
            #{totalTokens}, #{firstTokenDurationMs}, #{durationMs}, #{status}, #{errorType},
            #{startedAt}, #{completedAt}, #{updatedAt}
        )
        ON DUPLICATE KEY UPDATE
            usage_source = VALUES(usage_source),
            prompt_tokens = VALUES(prompt_tokens),
            completion_tokens = VALUES(completion_tokens),
            total_tokens = VALUES(total_tokens),
            first_token_duration_ms = VALUES(first_token_duration_ms),
            duration_ms = VALUES(duration_ms),
            status = VALUES(status),
            error_type = VALUES(error_type),
            started_at = VALUES(started_at),
            completed_at = VALUES(completed_at),
            updated_at = VALUES(updated_at)
        """)
    int upsertModelCallUsage(ModelCallUsageEntity usage);

    /** 按模型请求顺序返回任务的模型用量，供评测和故障复盘使用。 */
    @Select("""
        SELECT * FROM model_call_usage
        WHERE task_id = #{taskId}
        ORDER BY model_request_number ASC
        """)
    List<ModelCallUsageEntity> listModelCallUsages(@Param("taskId") String taskId);

    /** 1、保存模型提出的可能原因；2、由数据库生成原因主键。 */
    @Insert("""
        INSERT INTO possible_reason (
            task_id, problem_id, reason, why_possible, support_conditions, exclude_conditions,
            status, created_round, created_at, updated_at
        ) VALUES (
            #{taskId}, #{problemId}, #{reason}, #{whyPossible}, #{supportConditions}, #{excludeConditions},
            #{status}, #{createdRound}, #{createdAt}, #{updatedAt}
        )
        """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertPossibleReason(PossibleReasonEntity reason);

    /** 1、按任务读取可能原因；2、用于当前任务的本地审计视图。 */
    @Select("""
        SELECT * FROM possible_reason
        WHERE id = #{id} AND task_id = #{taskId}
        """)
    PossibleReasonEntity findPossibleReason(@Param("taskId") String taskId, @Param("id") Long id);

    /** 1、按问题读取可能原因；2、允许同一问题跨多个任务延续排查。 */
    @Select("""
        SELECT * FROM possible_reason
        WHERE id = #{id} AND problem_id = #{problemId}
        """)
    PossibleReasonEntity findPossibleReasonInProblem(@Param("taskId") String taskId,
        @Param("problemId") String problemId, @Param("id") Long id);

    /** 1、读取任务下全部可能原因；2、用于状态判断和最终原因门禁。 */
    @Select("""
        SELECT * FROM possible_reason
        WHERE task_id = #{taskId}
        ORDER BY id ASC
        """)
    List<PossibleReasonEntity> listPossibleReasons(@Param("taskId") String taskId);

    /** 1、按乐观锁更新假设状态；2、写入最终原因角色和排序。 */
    @Update("""
        UPDATE possible_reason
        SET status = #{status}, final_role = #{finalRole}, final_rank = #{finalRank},
            version = version + 1, updated_at = #{updatedAt}
        WHERE id = #{id} AND problem_id = #{problemId} AND version = #{version}
        """)
    int updatePossibleReasonStatus(PossibleReasonEntity reason);

    /** 1、保存从工具结果中提取的证据；2、由数据库生成证据主键。 */
    @Insert("""
        INSERT INTO evidence (
            task_id, problem_id, tool_execution_id, source_type, result_path, evidence_summary,
            query_start_at, query_end_at, data_start_time, data_end_time, content_hash, created_at
        ) VALUES (
            #{taskId}, #{problemId}, #{toolExecutionId}, #{sourceType}, #{resultPath}, #{evidenceSummary},
            #{queryStartAt}, #{queryEndAt}, #{dataStartTime}, #{dataEndTime}, #{contentHash}, #{createdAt}
        )
        """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertEvidence(EvidenceEntity evidence);

    /** 1、按任务和主键读取证据；2、用于当前任务的本地审计视图。 */
    @Select("""
        SELECT * FROM evidence
        WHERE id = #{id} AND task_id = #{taskId}
        """)
    EvidenceEntity findEvidence(@Param("taskId") String taskId, @Param("id") Long id);

    /** 1、按问题读取证据；2、允许同一问题跨多个任务复用观测结果。 */
    @Select("""
        SELECT * FROM evidence
        WHERE id = #{id} AND problem_id = #{problemId}
        """)
    EvidenceEntity findEvidenceInProblem(@Param("taskId") String taskId,
        @Param("problemId") String problemId, @Param("id") Long id);

    /** 按工具执行和结果路径查询已有证据，保证重复完成通知不会重复登记。 */
    @Select("""
        SELECT * FROM evidence
        WHERE task_id = #{taskId} AND tool_execution_id = #{toolExecutionId}
          AND result_path = #{resultPath}
        ORDER BY id ASC LIMIT 1
        """)
    EvidenceEntity findEvidenceByToolExecutionPath(@Param("taskId") String taskId,
        @Param("toolExecutionId") Long toolExecutionId, @Param("resultPath") String resultPath);

    /** 1、读取任务全部证据；2、由服务层筛选本次关系使用的证据。 */
    @Select("""
        SELECT * FROM evidence
        WHERE task_id = #{taskId}
        ORDER BY id ASC
        """)
    List<EvidenceEntity> listEvidence(@Param("taskId") String taskId);

    /** 1、写入已经通过回答协议校验的断言；2、由数据库生成断言主键。 */
    @Insert("""
        INSERT INTO task_answer_claim (
            task_id, problem_id, claim_no, claim_type, claim_text, created_at
        ) VALUES (
            #{taskId}, #{problemId}, #{claimNo}, #{claimType}, #{claimText}, #{createdAt}
        )
        """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertAnswerClaim(AnswerClaimEntity claim);

    /** 1、保存断言和证据的绑定；2、数据库外键阻断跨问题引用。 */
    @Insert("""
        INSERT INTO task_answer_claim_evidence (
            task_id, problem_id, claim_id, evidence_id, created_at
        ) VALUES (
            #{taskId}, #{problemId}, #{claimId}, #{evidenceId}, #{createdAt}
        )
        """)
    int insertAnswerClaimEvidence(@Param("taskId") String taskId, @Param("problemId") String problemId,
        @Param("claimId") Long claimId, @Param("evidenceId") Long evidenceId,
        @Param("createdAt") Instant createdAt);

    /** 1、按任务读取回答断言；2、按原始顺序恢复最终回答的证据结构。 */
    @Select("""
        SELECT * FROM task_answer_claim
        WHERE task_id = #{taskId} AND problem_id = #{problemId}
        ORDER BY claim_no ASC
        """)
    List<AnswerClaimEntity> listAnswerClaims(@Param("taskId") String taskId,
        @Param("problemId") String problemId);

    /** 读取单条回答断言的证据 ID，供断线恢复事件重建。 */
    @Select("""
        SELECT evidence_id FROM task_answer_claim_evidence
        WHERE claim_id = #{claimId} AND problem_id = #{problemId}
        ORDER BY evidence_id ASC
        """)
    List<Long> listAnswerClaimEvidenceIds(@Param("claimId") Long claimId,
        @Param("problemId") String problemId);

    /** 1、写入当前假设与证据关系；2、重复判断时覆盖当前关系并递增版本。 */
    @Insert("""
        INSERT INTO reason_evidence_relation (
            task_id, problem_id, reason_id, evidence_id, relation_type, relation_reason, model_round,
            created_at, updated_at
        ) VALUES (
            #{taskId}, #{problemId}, #{reasonId}, #{evidenceId}, #{relationType}, #{relationReason},
            #{modelRound}, #{createdAt}, #{updatedAt}
        ) ON DUPLICATE KEY UPDATE
            relation_type = VALUES(relation_type),
            relation_reason = VALUES(relation_reason),
            model_round = VALUES(model_round),
            version = version + 1,
            updated_at = VALUES(updated_at)
        """)
    int upsertReasonEvidenceRelation(ReasonEvidenceRelationEntity relation);

    /** 1、按问题读取假设关联的全部证据关系；2、允许跨任务延续判断。 */
    @Select("""
        SELECT * FROM reason_evidence_relation
        WHERE task_id = #{taskId} AND reason_id = #{reasonId}
        ORDER BY id ASC
        """)
    List<ReasonEvidenceRelationEntity> listReasonEvidenceRelations(@Param("taskId") String taskId,
        @Param("reasonId") Long reasonId);

    /** 1、按任务和 Problem 读取关系；2、避免旧任务关系被错误用于当前问题。 */
    @Select("""
        SELECT * FROM reason_evidence_relation
        WHERE problem_id = #{problemId} AND reason_id = #{reasonId}
        ORDER BY id ASC
        """)
    List<ReasonEvidenceRelationEntity> listReasonEvidenceRelationsInProblem(
        @Param("taskId") String taskId, @Param("problemId") String problemId, @Param("reasonId") Long reasonId);

    /** 1、原子递增任务事件序号；2、执行中事件校验执行权；
     * 3、终态事件允许补写结束通知。 */
    @Update("""
        <script>
        UPDATE agent_task
        SET next_event_sequence = next_event_sequence + 1
        WHERE id = #{taskId}
        <choose>
          <when test="executorId != null">
            AND status = 'RUNNING'
            AND current_executor_id = #{executorId} AND execution_version = #{executionVersion}
          </when>
          <otherwise>
            AND status IN ('RUNNING', 'COMPLETED', 'FAILED', 'CANCELLED', 'INTERRUPTED')
          </otherwise>
        </choose>
        </script>
        """)
    int increaseTaskEventSequence(@Param("taskId") String taskId, @Param("executorId") String executorId,
        @Param("executionVersion") long executionVersion);

    /** 读取已递增的下一个序号，当前事件序号等于该值减一。 */
    @Select("SELECT next_event_sequence FROM agent_task WHERE id = #{taskId}")
    long findNextEventSequence(@Param("taskId") String taskId);

    /** 每个任务只取最早未发布事件，避免单个积压任务占满补偿扫描批次。 */
    @Select("""
        SELECT current_event.* FROM agent_event current_event
        WHERE current_event.event_type = 'TASK_EVENT'
          AND (current_event.publish_status = 'PENDING'
            OR (current_event.publish_status = 'PUBLISHING'
              AND current_event.publish_deadline_at < #{now}))
          AND (current_event.next_publish_at IS NULL OR current_event.next_publish_at <= #{now})
          AND NOT EXISTS (
            SELECT 1 FROM agent_event earlier_event
            WHERE earlier_event.task_id = current_event.task_id
              AND earlier_event.event_type = 'TASK_EVENT'
              AND earlier_event.event_sequence < current_event.event_sequence
              AND earlier_event.publish_status != 'PUBLISHED')
        ORDER BY current_event.id ASC LIMIT #{limit}
        """)
    List<AgentEventEntity> listPendingTaskEvents(@Param("now") Instant now, @Param("limit") int limit);

    /** 按任务内序号读取最早未发布事件，后续事件必须等待它进入 Redis。 */
    @Select("""
        SELECT * FROM agent_event
        WHERE task_id = #{taskId} AND event_type = 'TASK_EVENT'
          AND publish_status != 'PUBLISHED'
        ORDER BY event_sequence ASC LIMIT 1
        """)
    AgentEventEntity findFirstUnpublishedTaskEvent(@Param("taskId") String taskId);

    /** 1、取得事件发布权；2、阻止多实例重复处理；3、保证同任务事件顺序。 */
    @Update("""
        UPDATE agent_event current_event
        LEFT JOIN agent_event earlier_event
          ON earlier_event.task_id = current_event.task_id
          AND earlier_event.event_type = 'TASK_EVENT'
          AND earlier_event.event_sequence < current_event.event_sequence
          AND earlier_event.publish_status != 'PUBLISHED'
        SET current_event.publish_status = 'PUBLISHING', current_event.publish_executor_id = #{executorId},
            current_event.publish_version = current_event.publish_version + 1,
            current_event.publish_attempts = current_event.publish_attempts + 1,
            current_event.publish_deadline_at = #{deadlineAt}, current_event.last_publish_error = NULL
        WHERE current_event.id = #{id} AND earlier_event.id IS NULL
          AND (current_event.next_publish_at IS NULL OR current_event.next_publish_at <= #{now})
          AND (current_event.publish_status = 'PENDING'
            OR (current_event.publish_status = 'PUBLISHING' AND current_event.publish_deadline_at < #{now}))
        """)
    int tryGetEventPublishPermission(@Param("id") Long id, @Param("executorId") String executorId,
        @Param("deadlineAt") Instant deadlineAt, @Param("now") Instant now);

    /** 1、记录 Redis Stream 发布成功；2、使用发布实例和版本阻止旧实例覆盖新状态。 */
    @Update("""
        UPDATE agent_event
        SET publish_status = 'PUBLISHED', published_at = #{publishedAt},
            publish_deadline_at = NULL, last_publish_error = NULL
        WHERE id = #{id} AND publish_status = 'PUBLISHING'
          AND publish_executor_id = #{executorId} AND publish_version = #{publishVersion}
        """)
    int markTaskEventPublished(@Param("id") Long id, @Param("executorId") String executorId,
        @Param("publishVersion") long publishVersion, @Param("publishedAt") Instant publishedAt);

    /** 1、记录发布异常；2、按退避时间安排自动重试。 */
    @Update("""
        UPDATE agent_event
        SET publish_status = 'PENDING', publish_deadline_at = NULL,
            next_publish_at = #{nextPublishAt}, last_publish_error = #{error}
        WHERE id = #{id} AND publish_status = 'PUBLISHING'
          AND publish_executor_id = #{executorId} AND publish_version = #{publishVersion}
        """)
    int markTaskEventPublishFailed(@Param("id") Long id, @Param("executorId") String executorId,
        @Param("publishVersion") long publishVersion, @Param("nextPublishAt") Instant nextPublishAt,
        @Param("error") String error);

    /** 1、保存任务级最终结论字段；2、只允许仍在执行的任务写入。 */
    @Update("""
        UPDATE agent_task
        SET confidence = #{confidence}, next_step = #{nextStep},
            unconfirmed_items = #{unconfirmedItems}, updated_at = #{updatedAt}
        WHERE id = #{taskId} AND status = 'RUNNING'
        """)
    int updateTaskFinalResult(@Param("taskId") String taskId, @Param("confidence") String confidence,
        @Param("nextStep") String nextStep, @Param("unconfirmedItems") String unconfirmedItems,
        @Param("updatedAt") Instant updatedAt);

    /** 1、确认任务仍在执行；2、确认存在主原因候选；3、作为最终回答的数据库门禁。 */
    @Select("""
        SELECT CASE WHEN EXISTS (
            SELECT 1 FROM agent_task task
            JOIN possible_reason reason ON reason.problem_id = task.problem_id
            WHERE task.id = #{taskId} AND task.status = 'RUNNING'
              AND task.confidence IS NOT NULL
              AND reason.status = 'FINAL_CANDIDATE' AND reason.final_role = 'MAIN'
        ) THEN 1 ELSE 0 END
        """)
    boolean hasAcceptedFinalReason(@Param("taskId") String taskId);

    /** 1、保存 Agent 运行事件；2、事件时间由应用 UTC 时钟生成，
     * 避免依赖数据库会话时区。 */
    @Insert("""
        INSERT INTO agent_event (
            task_id, problem_id, event_sequence, event_type, target_type, target_id, event_source, event_data,
            publish_status, publish_attempts, publish_version, created_at
        ) VALUES (
            #{taskId}, #{problemId}, #{eventSequence}, #{eventType}, #{targetType}, #{targetId}, #{eventSource},
            #{eventData}, COALESCE(#{publishStatus}, 'PENDING'), COALESCE(#{publishAttempts}, 0),
            COALESCE(#{publishVersion}, 0), #{createdAt}
        )
        """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertAgentEvent(AgentEventEntity event);

    /** 1、写入摘要和最后一条已摘要消息序号；2、保留历史摘要供问题定位。 */
    @Insert("""
        INSERT INTO conversation_summary (
            conversation_id, content, tool_summary, last_summarized_sequence, summarized_message_count, created_at
        ) VALUES (
            #{conversationId}, #{content}, #{toolSummary}, #{lastSummarizedSequence},
            #{summarizedMessageCount}, #{createdAt}
        )
        """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertSummary(ConversationSummaryEntity summary);

    /** 1、读取处理消息范围最大的摘要；2、作为下一次摘要生成起点。 */
    @Select("""
        SELECT * FROM conversation_summary
        WHERE conversation_id = #{conversationId}
        ORDER BY last_summarized_sequence DESC LIMIT 1
        """)
    ConversationSummaryEntity findLatestSummary(@Param("conversationId") String conversationId);

    /** 只更新工具摘要，保持原有文本摘要和摘要游标不变。 */
    @Update("""
        UPDATE conversation_summary SET tool_summary = #{toolSummary}
        WHERE id = #{id}
        """)
    int updateToolSummary(@Param("id") Long id, @Param("toolSummary") String toolSummary);

    /** 1、删除超过保留期的软删除会话；2、由数据库级联清理关联数据。 */
    @Delete("""
        DELETE FROM conversation
        WHERE status = 'DELETED' AND deleted_at < #{deleteBefore}
        LIMIT #{limit}
        """)
    int deleteConversationsPastRetention(@Param("deleteBefore") Instant deleteBefore,
        @Param("limit") int limit);
}
