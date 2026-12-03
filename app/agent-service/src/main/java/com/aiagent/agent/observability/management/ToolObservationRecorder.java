package com.aiagent.agent.observability.management;

import com.aiagent.agent.tool.model.PreparedToolExecution;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 工具计划是执行前的持久事实；可选时序采集失败只记录缺口，绝不重放工具。 */
@Component
@ConditionalOnProperty(name = "app.observability.enabled", havingValue = "true")
public class ToolObservationRecorder {
    private final JdbcTemplate jdbc;
    private final ObservationQueryExecutor executor;
    private final Clock clock;

    public ToolObservationRecorder(JdbcTemplate jdbc, ObservationQueryExecutor executor, Clock clock) {
        this.jdbc = jdbc;
        this.executor = executor;
        this.clock = clock;
    }

    /** 1、复用 PENDING 事务；2、保存批次；3、关联全部成员；4、成功提交后才允许执行。 */
    public void planInTransaction(String taskId, int batchNo, Instant plannedAt,
        List<PreparedToolExecution> executions) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("工具批次计划必须与 PENDING 记录使用同一事务");
        }
        int created = jdbc.update("INSERT INTO tool_batch_observation"
            + "(tenant_id,task_id,batch_no,planned_count,planned_at,terminal_count,barrier_status) "
            + "SELECT tenant_id,id,?,?,?,0,'PLANNED' FROM agent_task WHERE id=?",
            batchNo, executions.size(), Timestamp.from(plannedAt), taskId);
        if (created != 1) {
            throw new IllegalStateException("工具批次所属任务不存在");
        }
        for (int index = 0; index < executions.size(); index++) {
            int changed = jdbc.update("UPDATE tool_execution SET batch_no=?,call_index=? "
                + "WHERE task_id=? AND tool_call_id=? AND batch_no IS NULL", batchNo, index, taskId,
                executions.get(index).toolCall().id());
            if (changed != 1) {
                throw new IllegalStateException("工具批次成员尚未持久化或已关联其他批次");
            }
        }
    }

    /** 保留实际进入工作线程时的排队样本，拒绝提交或预检拒绝不虚构零排队。 */
    public void queued(String taskId, String toolCallId, long queueNanos) {
        long milliseconds = TimeUnit.NANOSECONDS.toMillis(Math.max(0, queueNanos));
        executor.observe(() -> jdbc.update("UPDATE tool_execution SET queue_ms=? "
            + "WHERE task_id=? AND tool_call_id=? AND queue_ms IS NULL", milliseconds, taskId, toolCallId));
    }

    /** 仅事务提交的 RUNNING 转移才能成为批次实际开始，回滚不得产生开始端点。 */
    public void runningInTransaction(String taskId, String toolCallId, Instant startedAt) {
        afterCommit(() -> jdbc.update("UPDATE tool_batch_observation b JOIN tool_execution x "
            + "ON x.task_id=b.task_id AND x.batch_no=b.batch_no "
            + "SET b.started_at=IF(b.started_at IS NULL,?,LEAST(b.started_at,?)),"
            + "b.barrier_status=IF(b.barrier_status='PLANNED','RUNNING',b.barrier_status),"
            + "b.duration_ms=IF(b.all_terminal_at IS NULL,NULL,GREATEST(0,"
            + "TIMESTAMPDIFF(MICROSECOND,COALESCE(b.started_at,b.planned_at),b.all_terminal_at)/1000)) "
            + "WHERE x.task_id=? AND x.tool_call_id=?", Timestamp.from(startedAt), Timestamp.from(startedAt),
            taskId, toolCallId));
    }

    /** 单工具终态与任务取消收口均在事务提交后更新批次，不依赖汇聚日志顺序。 */
    public void terminalInTransaction(String taskId) {
        afterCommit(() -> refresh(taskId));
    }

    /** 业务已统一回填后才记 APPENDED；成员状态不完整时不虚报屏障成功。 */
    public void appended(String taskId, int batchNo) {
        Instant at = clock.instant();
        executor.observe(() -> {
            refresh(taskId);
            jdbc.update("UPDATE tool_batch_observation SET results_appended_at=COALESCE(results_appended_at,?),"
                + "completed_at=COALESCE(completed_at,?),barrier_status='APPENDED' "
                + "WHERE task_id=? AND batch_no=? AND all_terminal_at IS NOT NULL "
                + "AND terminal_count=planned_count", Timestamp.from(at), Timestamp.from(at), taskId, batchNo);
        });
    }

    /** 异常退出不等于回填成功，已确认的 APPENDED 端点不能被迟到异常覆盖。 */
    public void stopped(String taskId, int batchNo) {
        Instant at = clock.instant();
        executor.observe(() -> {
            refresh(taskId);
            jdbc.update("UPDATE tool_batch_observation SET completed_at=COALESCE(completed_at,?),"
                + "barrier_status=IF(results_appended_at IS NULL,'STOPPED','APPENDED') "
                + "WHERE task_id=? AND batch_no=?", Timestamp.from(at), taskId, batchNo);
        });
    }

    /** 进程失联只还原已持久化终态，不创建执行计划或重放任何远端动作。 */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 30000)
    public void recoverStoppedBatches() {
        executor.observe(() -> {
            List<String> tasks = jdbc.queryForList("SELECT DISTINCT b.task_id FROM tool_batch_observation b "
                + "JOIN agent_task t ON t.id=b.task_id WHERE t.status<>'RUNNING' "
                + "AND b.results_appended_at IS NULL "
                + "AND b.barrier_status IN ('PLANNED','RUNNING','TERMINAL','STOPPED') "
                + "AND (b.terminal_count IS NULL OR b.terminal_count<b.planned_count OR b.all_terminal_at IS NULL) "
                + "ORDER BY b.task_id LIMIT 100", String.class);
            tasks.forEach(task -> {
                refresh(task);
                jdbc.update("UPDATE tool_batch_observation SET barrier_status='STOPPED' "
                    + "WHERE task_id=? AND results_appended_at IS NULL", task);
            });
        });
    }

    /** 所有成员都已进入持久化终态时，最大完成时间才是可确认的最后终态端点。 */
    private void refresh(String taskId) {
        jdbc.update("UPDATE tool_batch_observation b JOIN (SELECT task_id,batch_no,COUNT(*) AS members,"
            + "SUM(status NOT IN ('PENDING','RUNNING')) AS terminals,COUNT(completed_at) AS completed_count,"
            + "MIN(started_at) AS first_started_at,MAX(completed_at) AS terminal_at "
            + "FROM tool_execution WHERE task_id=? AND batch_no IS NOT NULL GROUP BY task_id,batch_no) x "
            + "ON x.task_id=b.task_id AND x.batch_no=b.batch_no SET b.terminal_count=x.terminals,"
            + "b.started_at=COALESCE(LEAST(b.started_at,x.first_started_at),b.started_at,x.first_started_at),"
            + "b.all_terminal_at=IF(x.members=b.planned_count AND x.terminals=b.planned_count "
            + "AND x.completed_count=b.planned_count,"
            + "COALESCE(b.all_terminal_at,x.terminal_at),b.all_terminal_at),"
            + "b.duration_ms=IF(b.all_terminal_at IS NULL,NULL,GREATEST(0,"
            + "TIMESTAMPDIFF(MICROSECOND,COALESCE(b.started_at,b.planned_at),b.all_terminal_at)/1000)),"
            + "b.barrier_status=IF(b.barrier_status IN ('APPENDED','STOPPED'),b.barrier_status,"
            + "IF(b.all_terminal_at IS NOT NULL,'TERMINAL',b.barrier_status)) WHERE b.task_id=?", taskId, taskId);
    }

    /** 注册提交回调只提交不可变标识；真正 JDBC 写入始终使用观测专用有界执行器。 */
    private void afterCommit(Runnable operation) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("工具生命周期观测需要事务提交边界");
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                executor.observe(operation);
            }
        });
    }
}
