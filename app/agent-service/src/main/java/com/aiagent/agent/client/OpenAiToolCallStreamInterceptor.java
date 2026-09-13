package com.aiagent.agent.client;

import com.aiagent.agent.observability.HarnessLog;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.BufferedSource;
import okio.Okio;
import okio.Source;
import okio.Timeout;
import tools.jackson.databind.ObjectMapper;

/**
 * 在 OpenAI SDK 解析前修正不规范的流式工具调用片段。
 */
@RequiredArgsConstructor
public final class OpenAiToolCallStreamInterceptor implements Interceptor {

    private static final String CHAT_COMPLETIONS_PATH = "/chat/completions";
    private static final String EVENT_STREAM_TYPE = "text/event-stream";

    private final ObjectMapper objectMapper;

    /** 拦截 OpenAI 兼容模型的流式响应，为工具调用片段归一化提供统一输入。
     *
     * 执行步骤：1. 发起原始 HTTP 请求；2. 识别聊天流式响应；
     * 3. 使用逐行响应体完成透明归一化。
     */
    @Override
    public Response intercept(Chain chain) throws IOException {
        long startedNanos = System.nanoTime();
        Response response = chain.proceed(chain.request());
        ResponseBody responseBody = response.body();
        if (responseBody == null || !isChatCompletionStream(chain.request(), responseBody)) {
            return response;
        }
        HarnessLog.event("MODEL_HTTP_HEADERS", null)
            .field("path", chain.request().url().encodedPath()).field("status", response.code())
            .field("durationMs", elapsedMillis(startedNanos)).info();
        OpenAiToolCallSseNormalizer normalizer = new OpenAiToolCallSseNormalizer(objectMapper);
        ResponseBody normalizedBody = new NormalizingResponseBody(responseBody, normalizer, System.nanoTime());
        return response.newBuilder().body(normalizedBody).build();
    }

    /** 判断请求是否属于需要处理的聊天 SSE，避免拦截普通 JSON 接口。 */
    private boolean isChatCompletionStream(Request request, ResponseBody responseBody) {
        MediaType contentType = responseBody.contentType();
        String mediaType = contentType == null ? "" : contentType.type() + "/" + contentType.subtype();
        return request.url().encodedPath().endsWith(CHAT_COMPLETIONS_PATH)
            && EVENT_STREAM_TYPE.equalsIgnoreCase(mediaType);
    }

    /**
     * 响应体长度会因字段归一化发生变化，因此统一声明为未知长度并保留原媒体类型。
     */
    private static final class NormalizingResponseBody extends ResponseBody {

        private final ResponseBody delegate;
        private final BufferedSource normalizedSource;

        /** 1、保存原响应体；2、创建逐行处理后的响应数据源。 */
        private NormalizingResponseBody(ResponseBody delegate, OpenAiToolCallSseNormalizer normalizer,
            long responseHeadersNanos) {
            this.delegate = delegate;
            this.normalizedSource = Okio.buffer(new NormalizingSseSource(delegate.source(), normalizer,
                responseHeadersNanos));
        }

        /** 1、读取原响应媒体类型；2、保持对外协议不变。 */
        @Override
        public MediaType contentType() {
            return delegate.contentType();
        }

        /** 1、字段处理后长度可能变化；2、返回未知长度。 */
        @Override
        public long contentLength() {
            return -1;
        }

        /** 1、返回逐行处理的数据源；2、保持流式读取。 */
        @Override
        public BufferedSource source() {
            return normalizedSource;
        }
    }

    /**
     * 逐行读取 SSE，避免为了兼容工具调用而缓存完整模型响应并破坏实时输出。
     */
    private static final class NormalizingSseSource implements Source {

        private final BufferedSource upstream;
        private final OpenAiToolCallSseNormalizer normalizer;
        private final Buffer pendingBuffer = new Buffer();
        private final long responseHeadersNanos;
        private final AtomicBoolean firstDataLogged = new AtomicBoolean();
        private final AtomicBoolean firstReasoningLogged = new AtomicBoolean();
        private final AtomicBoolean firstToolCallLogged = new AtomicBoolean();

        /** 1、保存上游数据源；2、保存当前响应专用的片段处理器。 */
        private NormalizingSseSource(BufferedSource upstream, OpenAiToolCallSseNormalizer normalizer,
            long responseHeadersNanos) {
            this.upstream = upstream;
            this.normalizer = normalizer;
            this.responseHeadersNanos = responseHeadersNanos;
        }

        /** 将上游 SSE 数据逐行转换为归一化输出，避免工具调用片段被拆散或重复传递。
         *
         * 执行步骤：1. 按需读取一行上游数据；2. 写入归一化结果；
         * 3. 按下游请求大小返回字节。
         */
        @Override
        public long read(Buffer sink, long byteCount) throws IOException {
            if (byteCount == 0) {
                return 0;
            }
            while (pendingBuffer.size() == 0) {
                String line = upstream.readUtf8Line();
                if (line == null) {
                    return -1;
                }
                logFirstStreamMilestones(line);
                pendingBuffer.writeUtf8(normalizer.normalize(line));
                pendingBuffer.writeByte('\n');
            }
            return pendingBuffer.read(sink, Math.min(byteCount, pendingBuffer.size()));
        }

        /** 1、返回上游超时配置；2、保持原连接行为。 */
        @Override
        public Timeout timeout() {
            return upstream.timeout();
        }

        /** 1、关闭上游数据源；2、释放网络资源。 */
        @Override
        public void close() throws IOException {
            upstream.close();
        }

        /** 记录原始流关键节点，区分网络首包、模型思考和工具调用之间的耗时。 */
        private void logFirstStreamMilestones(String line) {
            if (!line.startsWith("data:")) {
                return;
            }
            if (firstDataLogged.compareAndSet(false, true)) {
                HarnessLog.event("MODEL_RAW_FIRST_CHUNK", null)
                    .field("durationMs", elapsedSinceHeadersMillis()).info();
            }
            if (containsNonEmptyReasoning(line) && firstReasoningLogged.compareAndSet(false, true)) {
                HarnessLog.event("MODEL_RAW_FIRST_REASONING", null)
                    .field("durationMs", elapsedSinceHeadersMillis()).info();
            }
            if (line.contains("\"tool_calls\"") && firstToolCallLogged.compareAndSet(false, true)) {
                HarnessLog.event("MODEL_RAW_FIRST_TOOL", null)
                    .field("durationMs", elapsedSinceHeadersMillis()).info();
            }
        }

        /** 判断思考字段是否真的有内容，避免把首个空角色分片误记为思考开始。 */
        private boolean containsNonEmptyReasoning(String line) {
            return line.contains("\"reasoning_content\":\"")
                && !line.contains("\"reasoning_content\":\"\"");
        }

        /** 计算响应头到当前流节点的单调时钟耗时。 */
        private long elapsedSinceHeadersMillis() {
            return elapsedMillis(responseHeadersNanos);
        }
    }

    /** 计算 HTTP 请求阶段耗时，避免系统时间调整影响诊断结果。 */
    private static long elapsedMillis(long startedNanos) {
        return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
    }
}
