package com.aiagent.rag.service.config.web;

import com.aiagent.rag.service.config.properties.AppProperties.RagIngestionProperties;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** 限制 RAG 文档 JSON 请求体大小，避免请求解码阶段先消耗过多堆内存。 */
@Component
public class RagRequestBodySizeFilter extends OncePerRequestFilter {

    private static final String DOCUMENT_PATH = "/internal/v1/rag/documents";

    private final long maxRequestBodyBytes;

    public RagRequestBodySizeFilter(RagIngestionProperties properties) {
        this.maxRequestBodyBytes = properties.getMaxRequestBodySize().toBytes();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
        FilterChain filterChain) throws ServletException, IOException {
        if (!shouldLimit(request)) {
            filterChain.doFilter(request, response);
            return;
        }
        if (request.getContentLengthLong() > maxRequestBodyBytes) {
            reject(response);
            return;
        }
        try {
            filterChain.doFilter(new LimitedBodyRequest(request, maxRequestBodyBytes), response);
        } catch (RequestBodyLimitException exception) {
            reject(response);
        }
    }

    /** 1、只匹配文档写入接口；2、避免限制查询和删除请求。 */
    private boolean shouldLimit(HttpServletRequest request) {
        String method = request.getMethod();
        String path = request.getRequestURI();
        return (HttpMethod.POST.matches(method) || HttpMethod.PUT.matches(method))
            && path.startsWith(DOCUMENT_PATH);
    }

    /** 1、返回标准 413；2、不让过大请求进入 JSON 反序列化和业务处理。 */
    private void reject(HttpServletResponse response) throws IOException {
        response.sendError(HttpStatus.PAYLOAD_TOO_LARGE.value(), "RAG 文档请求体超过允许的大小限制");
    }

    private static final class LimitedBodyRequest extends HttpServletRequestWrapper {

        private final long maxBytes;
        private ServletInputStream inputStream;

        private LimitedBodyRequest(HttpServletRequest request, long maxBytes) {
            super(request);
            this.maxBytes = maxBytes;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (inputStream == null) {
                inputStream = new LimitedInputStream(super.getInputStream(), maxBytes);
            }
            return inputStream;
        }

        @Override
        public java.io.BufferedReader getReader() throws IOException {
            Charset charset = getCharacterEncoding() == null
                ? Charset.defaultCharset() : Charset.forName(getCharacterEncoding());
            return new java.io.BufferedReader(new java.io.InputStreamReader(getInputStream(), charset));
        }
    }

    private static final class LimitedInputStream extends ServletInputStream {

        private final InputStream delegate;
        private final long maxBytes;
        private long readBytes;

        private LimitedInputStream(InputStream delegate, long maxBytes) {
            this.delegate = delegate;
            this.maxBytes = maxBytes;
        }

        @Override
        public int read() throws IOException {
            if (readBytes >= maxBytes) {
                if (delegate.read() >= 0) {
                    throw new RequestBodyLimitException();
                }
                return -1;
            }
            int value = delegate.read();
            if (value >= 0) {
                readBytes++;
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            if (readBytes >= maxBytes) {
                return read() < 0 ? -1 : throwLimit();
            }
            int allowedLength = (int) Math.min(length, maxBytes - readBytes);
            int count = delegate.read(buffer, offset, allowedLength);
            if (count > 0) {
                readBytes += count;
            }
            return count;
        }

        @Override
        public boolean isFinished() {
            return false;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(jakarta.servlet.ReadListener listener) {
            throw new UnsupportedOperationException("RAG 文档请求不支持异步 Servlet 读取");
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }

        private int throwLimit() {
            throw new RequestBodyLimitException();
        }
    }

    private static final class RequestBodyLimitException extends RuntimeException {

        private static final long serialVersionUID = 1L;
    }
}
