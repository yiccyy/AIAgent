package com.aiagent.agent.observability;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 输出带统一前缀的 Harness 结构化日志，供公司日志平台直接采集。
 *
 * <p>步骤：1、创建事件独立的字段容器；2、只加入白名单元数据；3、输出单行 JSON。
 * 每条事件单独创建，跨线程显式传递任务和调用编号，避免线程复用造成日志串任务。</p>
 */
public final class HarnessLog {

    public static final String PREFIX = "[HARNESS] ";
    private static final Logger LOGGER = LoggerFactory.getLogger(HarnessLog.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_TEXT_LENGTH = 256;

    private HarnessLog() {
    }

    /** 创建一次事件；任务编号未知时保留 null，不能使用其他任务的线程上下文代替。 */
    public static Entry event(String event, String taskId) {
        return new Entry(event, taskId);
    }

    /** 单条日志的字段构建器，只能由创建它的调用过程使用，不能放入共享执行上下文。 */
    public static final class Entry {

        private final ObjectNode fields = MAPPER.createObjectNode();

        private Entry(String event, String taskId) {
            fields.put("schemaVersion", 1);
            field("event", event);
            field("taskId", taskId);
        }

        /**
         * 添加短小的标量字段；禁止传入消息、工具参数、结果正文和异常消息。
         * 只接受标量是为了防止误传业务对象后递归输出敏感内容，JSON 转义保证日志不被换行拆分。
         */
        public Entry field(String name, Object value) {
            if (value == null) {
                fields.putNull(name);
            } else if (value instanceof Boolean flag) {
                fields.put(name, flag);
            } else if (value instanceof Integer || value instanceof Long) {
                fields.put(name, ((Number) value).longValue());
            } else if (value instanceof String text) {
                fields.put(name, text.substring(0, Math.min(text.length(), MAX_TEXT_LENGTH)));
            } else if (value instanceof Enum<?> enumeration) {
                fields.put(name, enumeration.name());
            } else {
                fields.put(name, "UNSUPPORTED_VALUE");
            }
            return this;
        }

        /** 正常执行节点使用 INFO，不按文本增量打印。 */
        public void info() {
            if (LOGGER.isInfoEnabled()) {
                LOGGER.info("{}{}", PREFIX, fields);
            }
        }

        /** 拒绝、超时、未知结果和可恢复失败使用 WARN。 */
        public void warn() {
            if (LOGGER.isWarnEnabled()) {
                LOGGER.warn("{}{}", PREFIX, fields);
            }
        }

        /** 系统异常使用 ERROR；异常堆栈由原有业务日志保存，结构化事件只记录异常类型。 */
        public void error() {
            if (LOGGER.isErrorEnabled()) {
                LOGGER.error("{}{}", PREFIX, fields);
            }
        }
    }
}
