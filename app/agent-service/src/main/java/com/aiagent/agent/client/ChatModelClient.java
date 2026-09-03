package com.aiagent.agent.client;

import com.aiagent.agent.config.properties.AppProperties.ModelExecutionProperties;
import com.aiagent.agent.common.exception.AgentException;
import com.aiagent.agent.config.model.ModelExecutionScheduler;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 模型调用客户端，负责把消息和工具列表提交给模型，并返回模型响应。
 *
 * 工具真正执行的位置在 Agent 循环服务，不在这里执行。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatModelClient {

    /** 延迟获取模型，避免服务启动时就依赖供应商连接。 */
    private final ObjectProvider<ChatModel> chatModelProvider;
    private final ModelExecutionScheduler modelExecutionScheduler;
    private final ModelExecutionProperties modelExecutionProperties;

    /** 检查模型是否已配置，尽早暴露模型依赖缺失。 */
    public void checkModelConfigured() {
        getChatModel();
    }

    /** 把当前消息和工具列表提交给模型，并以流的形式返回模型响应。 */
    public Flux<ChatResponse> streamModelResponse(String taskId, int modelRequestNumber, List<Message> messages,
        List<ToolCallback> tools) {
        ChatModel chatModel = getChatModel();
        ToolCallingChatOptions options = createToolOptions(chatModel, tools);
        Prompt prompt = new Prompt(List.copyOf(messages), options);
        logModelRequest(taskId, modelRequestNumber, prompt.getInstructions(), tools);
        return streamAndLogFirstTokenLatency(chatModel, prompt, taskId, modelRequestNumber);
    }

    /**
     * 同步调用一次模型，返回完整响应。
     *
     * <p>Agent 主循环使用这个普通返回值表达“消息 -> 模型 -> 判断工具调用”。
     * 真正的同步网络调用仍放在模型专用线程池，避免阻塞 WebFlux 事件线程。</p>
     */
    public ChatResponse callModelResponse(String taskId, int modelRequestNumber, List<Message> messages,
        List<ToolCallback> tools) {
        ChatModel chatModel = getChatModel();
        ToolCallingChatOptions options = createToolOptions(chatModel, tools);
        Prompt prompt = new Prompt(List.copyOf(messages), options);
        logModelRequest(taskId, modelRequestNumber, prompt.getInstructions(), tools);
        return modelExecutionScheduler.submitAndWait(() -> {
            long modelRequestStartNanos = System.nanoTime();
            ChatResponse response = chatModel.call(prompt);
            log.info("模型调用完成，taskId={}，modelRequestNumber={}，elapsedMs={}",
                taskId, modelRequestNumber,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - modelRequestStartNanos));
            if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
                throw AgentException.dependencyUnavailable("模型没有返回可处理的消息");
            }
            return response;
        });
    }

    /** 在线程池中生成会话摘要，避免同步模型调用阻塞 WebFlux 事件线程。 */
    public Mono<String> generateSummary(List<Message> messages) {
        return modelExecutionScheduler.submit(() -> {
            ChatResponse response = getChatModel().call(new Prompt(List.copyOf(messages)));
            if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
                throw AgentException.dependencyUnavailable("模型没有返回会话摘要");
            }
            String content = response.getResult().getOutput().getText();
            if (content == null || content.isBlank()) {
                throw AgentException.dependencyUnavailable("模型返回了空会话摘要");
            }
            return content.trim();
        }).timeout(modelExecutionProperties.getRequestTimeout())
            .onErrorMap(modelExecutionScheduler::isCapacityUnavailable,
                exception -> AgentException.dependencyUnavailable("摘要模型执行资源暂时繁忙", exception))
            .onErrorMap(TimeoutException.class,
                exception -> AgentException.dependencyUnavailable("摘要模型调用超时", exception));
    }

    /** 从真实订阅开始统计首 Token 延迟。 */
    private Flux<ChatResponse> streamAndLogFirstTokenLatency(ChatModel chatModel, Prompt prompt, String taskId,
        int modelRequestNumber) {
        // Spring AI 模型流是惰性执行，必须在订阅时开始计时，
        // 避免把等待订阅的时间算入模型耗时。
        return Flux.defer(() -> {
            long modelRequestStartNanos = System.nanoTime();
            AtomicBoolean firstTokenLogged = new AtomicBoolean();
            return chatModel.stream(prompt)
                .doOnNext(response -> logFirstTokenLatency(
                    response, taskId, modelRequestNumber, modelRequestStartNanos, firstTokenLogged));
        });
    }

    /** 只记录一次本轮模型首个响应耗时。 */
    private void logFirstTokenLatency(ChatResponse response, String taskId, int modelRequestNumber,
        long modelRequestStartNanos,
        AtomicBoolean firstTokenLogged) {
        if (!firstTokenLogged.compareAndSet(false, true)) {
            return;
        }
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - modelRequestStartNanos);
        log.info("模型首 Token 耗时，taskId={}，modelRequestNumber={}，elapsedMs={}",
            taskId, modelRequestNumber, elapsedMillis);
    }

    /** 记录请求规模和工具名称，帮助定位性能问题但不泄露提示词和业务内容。 */
    private void logModelRequest(String taskId, int modelRequestNumber, List<Message> messages,
        List<ToolCallback> mcpTools) {
        String toolNames = mcpTools.stream().map(tool -> tool.getToolDefinition().name())
            .collect(Collectors.joining(", "));
        log.info("模型请求，taskId={}，modelRequestNumber={}，messageCount={}，toolCount={}，toolNames={}",
            taskId, modelRequestNumber, messages.size(), mcpTools.size(), toolNames);
    }

    /** 在保留模型默认参数的前提下，创建本轮携带工具定义的请求选项。 */
    private ToolCallingChatOptions createToolOptions(ChatModel chatModel, List<ToolCallback> tools) {
        if (!(chatModel.getOptions() instanceof ToolCallingChatOptions defaultOptions)) {
            throw AgentException.dependencyUnavailable("当前聊天模型不支持工具调用参数");
        }
        // 从模型专属参数复制，避免通用参数被模型适配器强制转换时发生类型异常。
        return defaultOptions.mutate().toolCallbacks(List.copyOf(tools)).build();
    }

    /** 获取当前模型；模型未配置时转换为 Agent 统一依赖异常。 */
    private ChatModel getChatModel() {
        ChatModel chatModel = chatModelProvider.getIfAvailable();
        if (chatModel == null) {
            String message = "未启用聊天模型，请检查阿里云百炼模型配置";
            throw AgentException.dependencyUnavailable(message);
        }
        return chatModel;
    }
}
