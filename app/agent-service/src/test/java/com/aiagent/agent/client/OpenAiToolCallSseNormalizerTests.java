package com.aiagent.agent.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 验证 OpenAI 兼容 SSE 工具调用片段的归一化行为。
 */
@SuppressWarnings("deprecation")
class OpenAiToolCallSseNormalizerTests {

    private static final String FIRST_TOOL_CALL = "data: {\"choices\":[{\"index\":0,\"delta\":{"
        + "\"tool_calls\":[{\"index\":0,\"id\":\"call-1\",\"type\":\"function\","
        + "\"function\":{\"name\":\"service_status\",\"arguments\":\"{\"}}]}}]}";
    private static final String CONTINUED_TOOL_CALL = "data: {\"choices\":[{\"index\":0,\"delta\":{"
        + "\"tool_calls\":[{\"index\":0,\"id\":\"\",\"function\":{\"arguments\":\"}\"}}]}}]}";
    private static final String SECOND_TOOL_CALL = "data: {\"choices\":[{\"index\":0,\"delta\":{"
        + "\"tool_calls\":[{\"index\":1,\"id\":\"call-2\",\"type\":\"function\","
        + "\"function\":{\"name\":\"query_logs\",\"arguments\":\"{}\"}}]}}]}";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldRemoveIdFromContinuationWithSameChoiceAndToolIndex() {
        // 1. 接收首个完整工具片段；2. 接收带空 id 的续传参数；3. 验证只移除续传 id。
        OpenAiToolCallSseNormalizer normalizer = new OpenAiToolCallSseNormalizer(objectMapper);

        String firstResult = normalizer.normalize(FIRST_TOOL_CALL);
        String continuedResult = normalizer.normalize(CONTINUED_TOOL_CALL);

        assertThat(firstResult).isEqualTo(FIRST_TOOL_CALL);
        assertThat(readFirstToolCall(continuedResult).has("id")).isFalse();
        assertThat(readFirstToolCall(continuedResult).path("function").path("arguments").asText())
            .isEqualTo("}");
    }

    @Test
    void shouldKeepIdForDifferentToolCallIndex() {
        // 1. 记录第一个工具索引；2. 接收同一候选中的第二个工具；
        // 3. 验证新工具标识保持不变。
        OpenAiToolCallSseNormalizer normalizer = new OpenAiToolCallSseNormalizer(objectMapper);

        normalizer.normalize(FIRST_TOOL_CALL);
        String secondResult = normalizer.normalize(SECOND_TOOL_CALL);

        assertThat(readFirstToolCall(secondResult).path("id").asText()).isEqualTo("call-2");
    }

    @Test
    void shouldAddStableIdWhenProviderStartsWithIdlessFragment() {
        // 1. 接收没有 id 的首个参数片段；2. 接收后续补充的真实 id；
        // 3. 验证适配层补充内部 id，并把后续 id 识别为同一调用的续传信息。
        String initialIdlessFragment = "data: {\"choices\":[{\"index\":0,\"delta\":{"
            + "\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"{\"}}]}}]}";
        String idAddedFragment = "data: {\"choices\":[{\"index\":0,\"delta\":{"
            + "\"tool_calls\":[{\"index\":0,\"id\":\"call-1\",\"function\":{"
            + "\"name\":\"service_status\",\"arguments\":\"\"}}]}}]}";
        OpenAiToolCallSseNormalizer normalizer = new OpenAiToolCallSseNormalizer(objectMapper);

        String initialResult = normalizer.normalize(initialIdlessFragment);
        String result = normalizer.normalize(idAddedFragment);

        assertThat(readFirstToolCall(initialResult).path("id").asText()).isEqualTo("call-0-0");
        assertThat(readFirstToolCall(result).has("id")).isFalse();
    }

    @Test
    void shouldKeepProtocolAndMalformedLinesUnchanged() {
        // 1. 输入结束标记、注释和非法 JSON；2. 验证兼容层不吞掉协议数据或覆盖 SDK 校验。
        OpenAiToolCallSseNormalizer normalizer = new OpenAiToolCallSseNormalizer(objectMapper);

        assertThat(normalizer.normalize("data: [DONE]")).isEqualTo("data: [DONE]");
        assertThat(normalizer.normalize(": heartbeat")).isEqualTo(": heartbeat");
        assertThat(normalizer.normalize("data: {invalid")).isEqualTo("data: {invalid");
    }

    @Test
    void shouldKeepToolCallWithoutProtocolIndexUnchanged() {
        // 1. 输入缺少协议索引的工具片段；2. 重复输入；
        // 3. 验证兼容层不猜测错误的调用关联。
        String missingIndex = "data: {\"choices\":[{\"delta\":{"
            + "\"tool_calls\":[{\"id\":\"call-1\"}]}}]}";
        OpenAiToolCallSseNormalizer normalizer = new OpenAiToolCallSseNormalizer(objectMapper);

        normalizer.normalize(missingIndex);
        String secondResult = normalizer.normalize(missingIndex);

        assertThat(secondResult).isEqualTo(missingIndex);
    }

    @Test
    void shouldNormalizeStreamingResponseWithoutBufferingEntireBody() throws IOException {
        // 1. 模拟聊天 SSE 响应；2. 通过 HTTP 拦截器逐行读取；
        // 3. 验证续传 id 被移除且协议结束标记保留。
        String responseContent = FIRST_TOOL_CALL + "\n\n" + CONTINUED_TOOL_CALL + "\n\ndata: [DONE]\n\n";
        Request request = new Request.Builder().url("https://example.com/v1/chat/completions").build();
        Response response = createResponse(request, responseContent, "text/event-stream; charset=utf-8");
        Interceptor.Chain chain = mock(Interceptor.Chain.class);
        when(chain.request()).thenReturn(request);
        when(chain.proceed(request)).thenReturn(response);

        Response normalizedResponse = new OpenAiToolCallStreamInterceptor(objectMapper).intercept(chain);
        String normalizedContent = normalizedResponse.body().string();

        assertThat(normalizedResponse.body().contentLength()).isEqualTo(-1);
        assertThat(normalizedContent).contains("\"id\":\"call-1\"").doesNotContain("\"id\":\"\"")
            .contains("data: [DONE]");
    }

    @Test
    void shouldNotChangeNonStreamingResponse() throws IOException {
        // 1. 模拟普通 JSON 响应；2. 通过拦截器读取；3. 验证非 SSE 内容完全保持原样。
        String responseContent = "{\"choices\":[]}";
        Request request = new Request.Builder().url("https://example.com/v1/chat/completions").build();
        Response response = createResponse(request, responseContent, "application/json");
        Interceptor.Chain chain = mock(Interceptor.Chain.class);
        when(chain.request()).thenReturn(request);
        when(chain.proceed(request)).thenReturn(response);

        Response interceptedResponse = new OpenAiToolCallStreamInterceptor(objectMapper).intercept(chain);

        assertThat(interceptedResponse).isSameAs(response);
        assertThat(interceptedResponse.body().string()).isEqualTo(responseContent);
    }

    /**
     * 读取步骤：1. 去除 SSE 数据前缀；2. 解析 JSON；3. 返回首个工具调用节点。
     */
    private JsonNode readFirstToolCall(String line) {
        JsonNode rootNode = objectMapper.readTree(line.substring("data:".length()).trim());
        return rootNode.path("choices").get(0).path("delta").path("tool_calls").get(0);
    }

    /**
     * 构造步骤：1. 创建指定媒体类型的响应体；2. 组装成功 HTTP 响应。
     */
    private Response createResponse(Request request, String content, String mediaType) {
        MediaType contentType = MediaType.Companion.get(mediaType);
        ResponseBody body = ResponseBody.Companion.create(content, contentType);
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
            .message("OK").body(body).build();
    }
}
