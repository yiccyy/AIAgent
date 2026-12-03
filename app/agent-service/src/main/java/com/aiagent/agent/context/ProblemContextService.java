package com.aiagent.agent.context;

import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.database.DatabaseOperationExecutor;
import com.aiagent.agent.conversation.cache.ProblemContextData;
import com.aiagent.agent.conversation.entity.ConversationEventEntity;
import com.aiagent.agent.conversation.entity.ProblemContextEntity;
import com.aiagent.agent.conversation.repository.ConversationMapper;
import com.aiagent.agent.conversation.repository.ProblemContextMapper;
import com.aiagent.agent.conversation.service.ProblemContextCacheService;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.model.AgentExecutionContext;
import com.aiagent.agent.task.entity.AgentTaskEntity;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.publisher.Mono;

/** 沿用短期记忆的读写顺序：Redis 优先，MySQL 持久保存，每个问题仅保留最新压缩结果。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProblemContextService {
    private static final int EVENT_PAGE_SIZE = 200;
    private final ProblemContextMapper mapper;
    private final ConversationMapper conversationMapper;
    private final DatabaseOperationExecutor database;
    private final TransactionTemplate transactionTemplate;
    private final ProblemContextCacheService cache;
    private final ProblemContextCodec codec;
    private final ProblemHistoryBuilder historyBuilder;
    private final Clock clock;

    private ProblemSummaryService summaryService;

    /** 接入原有两类摘要的备用读取路径，不改变完整压缩记录的优先级。 */
    @Autowired
    public void setSummaryService(ProblemSummaryService summaryService) {
        this.summaryService = summaryService;
    }

    /** 1、优先读取完整缓存；2、缺失或损坏时读取数据库；3、补回缓存。 */
    public ProblemContextData load(UserRequestContext user, AgentTaskEntity task) {
        return loadCache(user, task).orElseGet(() -> database.execute(() -> loadDatabase(user, task)));
    }

    /** 响应式兼容入口，阻塞数据库操作仍使用数据库专用执行资源。 */
    public Mono<ProblemContextData> loadReactive(UserRequestContext user, AgentTaskEntity task) {
        return Mono.defer(() -> loadCache(user, task).map(Mono::just)
            .orElseGet(() -> database.executeReactive(() -> loadDatabase(user, task))));
    }

    /** 验证问题归属、格式和事件位置，缓存命中时不额外查询数据库。 */
    private Optional<ProblemContextData> loadCache(UserRequestContext user, AgentTaskEntity task) {
        Optional<ProblemContextData> result = cache.load(user, task.getConversationId(), task.getProblemId(),
            task.getContextEventSequence());
        try {
            result.ifPresent(data -> validateData(data, task));
            return result;
        } catch (RuntimeException exception) {
            log.warn("问题上下文缓存校验失败，将从数据库恢复，problemId={}", task.getProblemId(), exception);
            cache.invalidate(user, task.getConversationId(), task.getProblemId());
            return Optional.empty();
        }
    }

    /** 1、优先完整压缩记录；2、缺失时复用原有摘要；3、读取未覆盖事件并缓存。 */
    private ProblemContextData loadDatabase(UserRequestContext user, AgentTaskEntity task) {
        var problem = conversationMapper.findProblem(task.getProblemId(), user.tenantId(), user.userId());
        if (problem == null || !task.getConversationId().equals(problem.getConversationId())) {
            throw AgentException.notFound("问题不存在");
        }
        long until = task.getContextEventSequence() > 0 ? task.getContextEventSequence()
            : mapper.latestSequence(task.getConversationId(), task.getProblemId());
        ProblemContextEntity saved = mapper.find(task.getConversationId(), task.getProblemId());
        ProblemContextEntity context = readableContext(saved, task, until);
        List<ConversationEventEntity> events = readEvents(task, context.getCoveredEventSequence(), until);
        ProblemContextData result = new ProblemContextData(context, events, until);
        if (context != saved && summaryService != null) {
            result = summaryService.restore(result);
        }
        validateData(result, task);
        cache.replace(user, result);
        return result;
    }

    /** 损坏记录从原始事件重建；保留版本用于下次条件更新，不静默接受未来格式。 */
    private ProblemContextEntity readableContext(ProblemContextEntity saved, AgentTaskEntity task, long until) {
        if (saved != null && saved.getFormatVersion() != 1) {
            throw AgentException.conflict("问题压缩历史版本不兼容，请先完成服务升级");
        }
        if (saved != null && saved.getCoveredEventSequence() <= until) {
            try {
                codec.decode(saved.getHistoryJson());
                return saved;
            } catch (RuntimeException exception) {
                log.warn("问题压缩历史损坏，将从原始事件恢复，problemId={}", task.getProblemId(), exception);
            }
        }
        ProblemContextEntity empty = new ProblemContextEntity();
        empty.setProblemId(task.getProblemId());
        empty.setConversationId(task.getConversationId());
        empty.setVersion(saved == null ? 0 : saved.getVersion());
        return empty;
    }

    /** 按事件序号前进，避免数据库一次返回全部历史以及偏移分页重复扫描。 */
    private List<ConversationEventEntity> readEvents(AgentTaskEntity task, long after, long until) {
        List<ConversationEventEntity> events = new ArrayList<>();
        long cursor = after;
        while (cursor < until) {
            List<ConversationEventEntity> page = mapper.listEvents(task.getConversationId(), task.getProblemId(),
                cursor, until, EVENT_PAGE_SIZE);
            if (page.isEmpty()) {
                break;
            }
            events.addAll(page);
            cursor = page.get(page.size() - 1).getSequenceNo();
        }
        return List.copyOf(events);
    }

    /** 验证读取范围和顺序；同会话中的其他问题会占用序号，因此不要求问题事件连续编号。 */
    private void validateData(ProblemContextData data, AgentTaskEntity task) {
        ProblemContextEntity context = data.getContext();
        if (!Objects.equals(context.getProblemId(), task.getProblemId())
            || !Objects.equals(context.getConversationId(), task.getConversationId())
            || context.getFormatVersion() != 1 || context.getCoveredEventSequence() > data.getLastSequence()) {
            throw new IllegalArgumentException("压缩历史的归属或处理位置不正确");
        }
        codec.decode(context.getHistoryJson());
        long previous = context.getCoveredEventSequence();
        for (ConversationEventEntity event : data.getEvents()) {
            if (!Objects.equals(event.getProblemId(), task.getProblemId())
                || !Objects.equals(event.getConversationId(), task.getConversationId())
                || event.getSequenceNo() <= previous || event.getSequenceNo() > data.getLastSequence()) {
                throw new IllegalArgumentException("新增历史事件的归属或顺序不正确");
            }
            previous = event.getSequenceNo();
        }
        if (previous != data.getLastSequence()) {
            throw new IllegalArgumentException("问题上下文缺少最新事件");
        }
    }

    /** 合并压缩历史和新增事件，仅恢复消息，不触发工具执行或摘要模型。 */
    public List<LlmMessage> messages(ProblemContextData data) {
        List<LlmMessage> messages = new ArrayList<>(codec.decode(data.getContext().getHistoryJson()));
        messages.addAll(historyBuilder.build(data.getEvents()));
        codec.validate(messages);
        return List.copyOf(messages);
    }

    /**
     * 保存已经通过预算检查的完整压缩结果。
     * 步骤：1、移除运行信息并校验工具交互；2、事务中校验执行权并更新内容和位置；
     * 3、数据库成功后更新 Redis；4、更新任务内保存版本。
     */
    public void save(AgentExecutionContext context, List<LlmMessage> messages) {
        if (context.getHistoryUser() == null || context.getHistoryEventSequence() <= 0) {
            return;
        }
        ProblemContextEntity candidate = new ProblemContextEntity();
        candidate.setProblemId(context.getProblemId());
        candidate.setConversationId(context.getConversationId());
        candidate.setHistoryJson(codec.encode(messages));
        candidate.setToolSummary(context.getToolSummary());
        candidate.setCoveredEventSequence(context.getHistoryEventSequence());
        candidate.setVersion(context.getHistoryVersion() + 1);
        candidate.setUpdatedAt(clock.instant());
        database.execute(() -> transactionTemplate.execute(status -> {
            saveInTransaction(context, candidate);
            return true;
        }));
        context.setHistoryVersion(candidate.getVersion());
        cache.replace(context.getHistoryUser(), new ProblemContextData(candidate, List.of(),
            candidate.getCoveredEventSequence()));
        log.info("问题压缩历史保存成功，problemId={}，version={}，sequence={}", candidate.getProblemId(),
            candidate.getVersion(), candidate.getCoveredEventSequence());
    }

    /** 先锁任务再锁会话，与任务收尾保持同一顺序，防止旧实例迟到写入。 */
    private void saveInTransaction(AgentExecutionContext context, ProblemContextEntity candidate) {
        AgentTaskEntity task = conversationMapper.lockTask(context.getTaskId());
        validateWriter(task, context);
        conversationMapper.lockConversationById(context.getConversationId());
        ProblemContextEntity current = mapper.find(context.getConversationId(), context.getProblemId());
        long version = current == null ? 0 : current.getVersion();
        if (version != context.getHistoryVersion()) {
            throw AgentException.conflict("问题压缩历史已更新，当前任务不能覆盖新结果");
        }
        int changed = current == null ? mapper.insert(candidate) : mapper.update(candidate, version);
        if (changed != 1) {
            throw AgentException.conflict("问题压缩历史保存冲突，未覆盖已有结果");
        }
    }

    /** 只允许拥有有效执行权的当前任务保存所属问题的历史。 */
    private void validateWriter(AgentTaskEntity task, AgentExecutionContext context) {
        if (task == null || !"RUNNING".equals(task.getStatus()) || task.isCancelRequested()
            || !Objects.equals(task.getCurrentExecutorId(), context.getExecutorId())
            || task.getExecutionVersion() != context.getExecutionVersion()
            || !Objects.equals(task.getProblemId(), context.getProblemId())
            || !Objects.equals(task.getConversationId(), context.getConversationId())
            || !Objects.equals(task.getTenantId(), context.getHistoryUser().tenantId())
            || !Objects.equals(task.getUserId(), context.getHistoryUser().userId())
            || task.getExecutionDeadlineAt() == null || !task.getExecutionDeadlineAt().isAfter(clock.instant())
            || task.getHeartbeatDeadlineAt() == null || !task.getHeartbeatDeadlineAt().isAfter(clock.instant())) {
            throw AgentException.conflict("任务已停止或失去执行权，不能保存问题压缩历史");
        }
    }
}
