package com.aiagent.sandbox.runtime;

import com.aiagent.sandbox.config.properties.AppProperties.DockerRuntimeProperties;
import com.aiagent.sandbox.config.properties.AppProperties.ExecutionLimitProperties;
import com.aiagent.sandbox.config.properties.AppProperties.SandboxWorkerProperties;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 以参数数组调用 Docker CLI，禁止通过 Shell 拼接模型生成的脚本。 */
@Component
@ConditionalOnProperty(prefix = "app.sandbox-runtime", name = "type", havingValue = "docker",
    matchIfMissing = true)
public class DockerCommandRunner implements AutoCloseable {

    private static final String TRUNCATED_MARKER = "\n...[输出已截断]";

    private final DockerRuntimeProperties properties;
    private final ExecutionLimitProperties executionLimitProperties;
    private final ThreadPoolExecutor streamExecutor;

    public DockerCommandRunner(DockerRuntimeProperties properties,
        SandboxWorkerProperties workerProperties, ExecutionLimitProperties executionLimitProperties) {
        this.properties = properties;
        this.executionLimitProperties = executionLimitProperties;
        int streamThreads = workerProperties.getWorkerCount() * 2;
        this.streamExecutor = new ThreadPoolExecutor(streamThreads, streamThreads, 0L,
            TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(streamThreads), createThreadFactory(),
            new ThreadPoolExecutor.AbortPolicy());
    }

    /**
     * 执行步骤：1、直接创建进程；2、并发排空输出流；
     * 3、超时强制终止；4、返回有界结果。
     */
    public DockerCommandResult execute(List<String> command) {
        Process process = start(command);
        Future<String> outputFuture = streamExecutor.submit(() -> readLimited(process.getInputStream()));
        Future<String> errorFuture = streamExecutor.submit(() -> readLimited(process.getErrorStream()));
        boolean finished = waitFor(process, properties.getCommandTimeout());
        if (!finished) {
            process.destroyForcibly();
            waitFor(process, Duration.ofSeconds(2));
            throw new IllegalStateException("Docker 管理命令执行超时");
        }
        return new DockerCommandResult(process.exitValue(), readFuture(outputFuture), readFuture(errorFuture));
    }

    @Override
    public void close() {
        streamExecutor.shutdownNow();
    }

    private Process start(List<String> command) {
        try {
            return new ProcessBuilder(command).start();
        } catch (IOException exception) {
            throw new IllegalStateException("无法启动 Docker 管理命令", exception);
        }
    }

    private boolean waitFor(Process process, Duration timeout) {
        try {
            return process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待 Docker 管理命令时被中断", exception);
        }
    }

    private String readFuture(Future<String> future) {
        try {
            return future.get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("读取 Docker 命令输出时被中断", exception);
        } catch (ExecutionException exception) {
            throw new IllegalStateException("读取 Docker 命令输出失败", exception.getCause());
        }
    }

    /** 持续排空进程输出，只保留允许的最大字节数，避免子进程阻塞或内存失控。 */
    private String readLimited(InputStream inputStream) throws IOException {
        int maximumBytes = executionLimitProperties.getMaximumOutputBytes();
        ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(maximumBytes, 8192));
        byte[] buffer = new byte[4096];
        boolean truncated = false;
        int read;
        while ((read = inputStream.read(buffer)) >= 0) {
            int remaining = maximumBytes - output.size();
            if (remaining > 0) {
                output.write(buffer, 0, Math.min(read, remaining));
            }
            truncated |= read > remaining;
        }
        String value = output.toString(StandardCharsets.UTF_8);
        return truncated ? value + TRUNCATED_MARKER : value;
    }

    private ThreadFactory createThreadFactory() {
        AtomicInteger sequence = new AtomicInteger();
        return runnable -> new Thread(runnable, "sandbox-docker-stream-" + sequence.incrementAndGet());
    }
}
