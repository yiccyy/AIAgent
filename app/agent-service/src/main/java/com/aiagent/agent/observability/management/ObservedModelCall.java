package com.aiagent.agent.observability.management;

import com.aiagent.agent.llm.model.ModelCallScope;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import lombok.Getter;

/** 每次调用独享的元数据；并发分支只提交不可变快照，不修改任务上下文。 */
@Getter
public class ObservedModelCall {
    private final String id;
    private final ModelCallScope scope;
    private final String model;
    private final String promptHash;
    private final String configHash;
    private final String provider;
    private final Integer round;
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean finished = new AtomicBoolean();
    private final AtomicReference<String> terminalStatus = new AtomicReference<>();
    private final AtomicReference<String> responseVersion = new AtomicReference<>();
    private volatile Instant startedAt;
    private volatile long startedNanos;

    /** 装配单次模型调用的独立元数据快照。 */
    public ObservedModelCall(ModelCallScope scope, String model, String promptHash, Integer round) {
        this(scope, model, promptHash, null, null, round);
    }

    /** 从实际供应商请求捕获不可变摘要，旧测试构造仍保持兼容。 */
    public ObservedModelCall(ModelCallScope scope, ModelObservationMetadata metadata, Integer round) {
        this(scope, metadata.getModel(), metadata.getPromptHash(), metadata.getConfigHash(),
            metadata.getProvider(), round);
    }

    private ObservedModelCall(ModelCallScope scope, String model, String promptHash, String configHash,
        String provider, Integer round) {
        this.scope = scope;
        this.model = model;
        this.promptHash = promptHash;
        this.configHash = configHash;
        this.provider = provider;
        this.round = round;
        id = round == null ? UUID.randomUUID().toString() : UUID.nameUUIDFromBytes(
            (scope.getTaskId() + "|MAIN_LOOP|" + round).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    /** 仅真正进入供应商调用的操作才计入调用量，排队中取消不伪造已调用记录。 */
    public synchronized void start() {
        if (started.get()) {
            return;
        }
        startedAt = Instant.now();
        startedNanos = System.nanoTime();
        started.set(true);
    }

    /** 最后有效供应商版本只从明确元数据读取；未提供时保持未知。 */
    public void response(org.springframework.ai.chat.model.ChatResponse response) {
        String version = ModelObservationMetadata.responseVersion(response);
        if (version != null) {
            responseVersion.set(version);
        }
    }

    /** 返回明确的供应商版本，缺失时保持空值。 */
    public String getModelVersion() {
        return responseVersion.get();
    }

    /** 原子收口只允许 UNKNOWN 被迟到的真实确认替换，已确认终态不受取消或开始事件影响。 */
    public boolean acceptTerminal(String status) {
        while (true) {
            String previous = terminalStatus.get();
            if (previous != null && !("UNKNOWN".equals(previous)
                && java.util.Set.of("SUCCEEDED", "FAILED", "TIMEOUT").contains(status))) {
                return false;
            }
            if (terminalStatus.compareAndSet(previous, status)) {
                finished.set(true);
                return true;
            }
        }
    }
}
