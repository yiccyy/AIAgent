package com.aiagent.agent.conversation.repository;

import com.aiagent.agent.conversation.entity.ConversationEventEntity;
import com.aiagent.agent.conversation.entity.ProblemContextEntity;
import com.aiagent.agent.conversation.entity.ConversationMessageEntity;
import com.aiagent.agent.conversation.entity.ConversationSummaryEntity;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 问题压缩历史的持久化入口，不改变原始事件。 */
@Mapper
public interface ProblemContextMapper {
    /** 按会话和问题读取最新压缩结果。 */
    @Select("SELECT * FROM problem_context WHERE conversation_id = #{conversationId} AND problem_id = #{problemId}")
    ProblemContextEntity find(@Param("conversationId") String conversationId, @Param("problemId") String problemId);

    /** 首次压缩时创建记录，问题主键阻止重复插入。 */
    @Insert("""
        INSERT INTO problem_context (problem_id, conversation_id, history_json, tool_summary,
            covered_event_sequence, version, format_version, updated_at)
        VALUES (#{problemId}, #{conversationId}, #{historyJson}, #{toolSummary},
            #{coveredEventSequence}, #{version}, #{formatVersion}, #{updatedAt})
        """)
    int insert(ProblemContextEntity context);

    /** 原子替换内容和位置，旧版本或倒退的位置不得覆盖新结果。 */
    @Update("""
        UPDATE problem_context SET history_json = #{data.historyJson}, tool_summary = #{data.toolSummary},
            covered_event_sequence = #{data.coveredEventSequence}, version = #{data.version},
            format_version = #{data.formatVersion}, updated_at = #{data.updatedAt}
        WHERE problem_id = #{data.problemId} AND conversation_id = #{data.conversationId}
          AND version = #{expectedVersion} AND covered_event_sequence <= #{data.coveredEventSequence}
        """)
    int update(@Param("data") ProblemContextEntity context, @Param("expectedVersion") long expectedVersion);

    /** 只读取当前问题在指定位置之后的事件，按序号分页而不是按最近轮次截断。 */
    @Select("""
        SELECT ce.*, te.result_path AS snapshot_key
        FROM conversation_event ce LEFT JOIN tool_execution te
          ON te.task_id = ce.task_id AND te.tool_call_id = ce.tool_call_id
        WHERE ce.conversation_id = #{conversationId} AND ce.problem_id = #{problemId}
          AND ce.sequence_no > #{afterSequence} AND ce.sequence_no <= #{untilSequence}
        ORDER BY ce.sequence_no LIMIT #{limit}
        """)
    List<ConversationEventEntity> listEvents(@Param("conversationId") String conversationId,
        @Param("problemId") String problemId, @Param("afterSequence") long afterSequence,
        @Param("untilSequence") long untilSequence, @Param("limit") int limit);

    /** 只复用来源全部属于当前问题的会话摘要，消息序号不直接当成事件序号使用。 */
    @Select("""
        SELECT summary.* FROM conversation_summary summary
        WHERE summary.conversation_id = #{conversationId} AND TRIM(summary.content) <> ''
          AND EXISTS (
            SELECT 1 FROM conversation_message message
            WHERE message.conversation_id = summary.conversation_id AND message.problem_id = #{problemId}
              AND message.sequence_no <= summary.last_summarized_sequence
              AND message.role IN ('USER', 'ASSISTANT'))
          AND NOT EXISTS (
            SELECT 1 FROM conversation_message message
            WHERE message.conversation_id = summary.conversation_id
              AND message.sequence_no <= summary.last_summarized_sequence
              AND message.role IN ('USER', 'ASSISTANT')
              AND (message.problem_id IS NULL OR message.problem_id <> #{problemId}))
          AND NOT EXISTS (
            SELECT 1 FROM conversation_message message JOIN conversation_event event ON event.task_id = message.task_id
            WHERE message.conversation_id = summary.conversation_id
              AND message.sequence_no <= summary.last_summarized_sequence
              AND message.role IN ('USER', 'ASSISTANT') AND event.sequence_no > #{untilSequence})
        ORDER BY summary.last_summarized_sequence DESC LIMIT 1
        """)
    ConversationSummaryEntity findReusableSummary(@Param("conversationId") String conversationId,
        @Param("problemId") String problemId, @Param("untilSequence") long untilSequence);

    /** 读取摘要覆盖的普通消息，通过任务、角色和原文关联事件，避免混用两套序号。 */
    @Select("""
        SELECT * FROM conversation_message
        WHERE conversation_id = #{conversationId} AND problem_id = #{problemId}
          AND sequence_no <= #{lastSequence} AND included_in_context = 1 AND status = 'COMPLETED'
          AND role IN ('USER', 'ASSISTANT')
        ORDER BY sequence_no
        """)
    List<ConversationMessageEntity> listSummarizedMessages(@Param("conversationId") String conversationId,
        @Param("problemId") String problemId, @Param("lastSequence") long lastSequence);

    /** 兼容非任务创建入口，在数据库中固定本次恢复上界。 */
    @Select("""
        SELECT COALESCE(MAX(sequence_no), 0) FROM conversation_event
        WHERE conversation_id = #{conversationId} AND problem_id = #{problemId}
        """)
    long latestSequence(@Param("conversationId") String conversationId, @Param("problemId") String problemId);
}
