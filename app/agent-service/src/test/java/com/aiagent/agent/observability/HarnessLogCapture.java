package com.aiagent.agent.observability;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 捕获实际格式化日志，验证跨线程事件关联和日志平台可解析性。 */
public final class HarnessLogCapture extends AppenderBase<ILoggingEvent> implements AutoCloseable {

    private final Logger logger = (Logger) LoggerFactory.getLogger(HarnessLog.class);
    private final Level previousLevel = logger.getLevel();
    private final List<String> messages = new CopyOnWriteArrayList<>();
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 1、启用本次捕获；2、连接统一日志分类；关闭时恢复原有配置。 */
    public HarnessLogCapture() {
        start();
        logger.setLevel(Level.INFO);
        logger.addAppender(this);
    }

    /** 在日志发生时保存格式化内容，避免异步线程后续状态变化影响断言。 */
    @Override
    protected void append(ILoggingEvent event) {
        messages.add(event.getFormattedMessage());
    }

    /** 返回只读原始日志，用于校验前缀、正文泄漏和单行约束。 */
    public List<String> messages() {
        return List.copyOf(messages);
    }

    /** 模拟日志平台按固定前缀提取 JSON。 */
    public List<JsonNode> events() {
        return messages.stream().map(message -> objectMapper.readTree(message.substring(HarnessLog.PREFIX.length())))
            .toList();
    }

    /** 按事件名选择日志，避免测试依赖其他普通业务日志。 */
    public List<JsonNode> events(String name) {
        return events().stream().filter(event -> name.equals(event.path("event").asText())).toList();
    }

    /** 移除捕获并恢复日志级别，避免测试间污染。 */
    @Override
    public void close() {
        logger.detachAppender(this);
        logger.setLevel(previousLevel);
        stop();
    }
}
