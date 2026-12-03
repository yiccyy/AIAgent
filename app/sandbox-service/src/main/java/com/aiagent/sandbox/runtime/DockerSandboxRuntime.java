package com.aiagent.sandbox.runtime;

import com.aiagent.sandbox.config.properties.AppProperties.DockerRuntimeProperties;
import com.aiagent.sandbox.config.properties.AppProperties.ExecutionLimitProperties;
import com.aiagent.sandbox.config.properties.AppProperties.SandboxWorkerProperties;
import com.aiagent.sandbox.domain.SandboxExecution;
import com.aiagent.sandbox.domain.SandboxExecutionStatus;
import com.aiagent.sandbox.domain.SandboxRunResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 使用无网络、只读根目录、无 Linux 能力的 Docker 容器执行 Python 脚本。 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "app.sandbox-runtime", name = "type", havingValue = "docker",
    matchIfMissing = true)
public class DockerSandboxRuntime implements SandboxRuntime {

    private static final Duration POLL_INTERVAL = Duration.ofMillis(200);

    private final DockerRuntimeProperties properties;
    private final ExecutionLimitProperties executionLimitProperties;
    private final DockerCommandRunner commandRunner;
    private final Clock clock;
    private final Duration heartbeatInterval;
    private volatile long nextAvailabilityCheckNanos;
    private volatile boolean available;

    public DockerSandboxRuntime(DockerRuntimeProperties properties,
        DockerCommandRunner commandRunner,
        SandboxWorkerProperties workerProperties, ExecutionLimitProperties executionLimitProperties,
        Clock clock) {
        this.properties = properties;
        this.executionLimitProperties = executionLimitProperties;
        this.commandRunner = commandRunner;
        this.clock = clock;
        this.heartbeatInterval = workerProperties.getHeartbeatInterval();
    }

    @Override
    public String getName() {
        return "docker";
    }

    /** Docker 守护进程和固定镜像都可用时才允许调度，失败任务继续保留在 PENDING。 */
    @Override
    public boolean isAvailable() {
        long now = System.nanoTime();
        if (now < nextAvailabilityCheckNanos) {
            return available;
        }
        synchronized (this) {
            if (now < nextAvailabilityCheckNanos) {
                return available;
            }
            available = checkAvailability();
            nextAvailabilityCheckNanos = now + properties.getAvailabilityCheckInterval().toNanos();
            return available;
        }
    }

    /**
     * 执行步骤：1、按确定名称创建或接管容器；
     * 2、轮询取消、超时和状态；3、收集最终输出。
     */
    @Override
    public SandboxRunResult execute(SandboxExecution execution, Runnable heartbeat,
        BooleanSupplier cancelRequested) {
        try {
            ContainerState state = ensureContainer(execution);
            if (state == ContainerState.CREATED) {
                runRequired(command("start", execution.getRuntimeResourceName()), "启动沙箱容器失败");
            }
            return waitForTerminal(execution, heartbeat, cancelRequested);
        } catch (RuntimeException exception) {
            log.warn("Docker 沙箱执行结果无法确认，executionId={}", execution.getExecutionId(), exception);
            return new SandboxRunResult(SandboxExecutionStatus.UNKNOWN, null, null, null,
                "沙箱执行结果无法确认");
        }
    }

    /** 结果持久化后删除容器；容器不存在时也视为清理成功。 */
    @Override
    public void cleanup(String containerName) {
        DockerCommandResult result = commandRunner.execute(command("rm", "--force", containerName));
        if (!result.isSuccess() && !isMissingContainer(result)) {
            throw new IllegalStateException("删除沙箱容器失败: " + result.getStandardError());
        }
        deleteWorkDirectory(containerName);
    }

    private ContainerState ensureContainer(SandboxExecution execution) {
        DockerCommandResult inspectResult = inspect(execution.getRuntimeResourceName());
        if (inspectResult.isSuccess()) {
            return parseState(inspectResult.getStandardOutput());
        }
        if (!isMissingContainer(inspectResult)) {
            throw new IllegalStateException("查询沙箱容器失败: " + inspectResult.getStandardError());
        }
        prepareSourceFile(execution);
        runRequired(createCommand(execution), "创建沙箱容器失败");
        return ContainerState.CREATED;
    }

    private boolean checkAvailability() {
        try {
            DockerCommandResult server = commandRunner.execute(command("info", "--format", "{{.ServerVersion}}"));
            DockerCommandResult image = commandRunner.execute(
                command("image", "inspect", properties.getPythonImage()));
            return server.isSuccess() && image.isSuccess();
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private SandboxRunResult waitForTerminal(SandboxExecution execution, Runnable heartbeat,
        BooleanSupplier cancelRequested) {
        Instant deadline = execution.getStartedAt().plusSeconds(execution.getTimeoutSeconds());
        Instant nextHeartbeat = clock.instant();
        while (true) {
            if (cancelRequested.getAsBoolean()) {
                stopContainer(execution.getRuntimeResourceName());
                return terminalResult(execution.getRuntimeResourceName(), SandboxExecutionStatus.CANCELLED, null);
            }
            if (!clock.instant().isBefore(deadline)) {
                stopContainer(execution.getRuntimeResourceName());
                return terminalResult(execution.getRuntimeResourceName(), SandboxExecutionStatus.TIMED_OUT, null);
            }
            if (!clock.instant().isBefore(nextHeartbeat)) {
                heartbeat.run();
                nextHeartbeat = clock.instant().plus(heartbeatInterval);
            }
            ContainerState state = readState(execution.getRuntimeResourceName());
            if (state == ContainerState.EXITED || state == ContainerState.DEAD) {
                return completedResult(execution.getRuntimeResourceName());
            }
            sleep();
        }
    }

    private SandboxRunResult completedResult(String containerName) {
        DockerCommandResult inspectResult = commandRunner.execute(
            command("inspect", "--format", "{{.State.ExitCode}}", containerName));
        if (!inspectResult.isSuccess()) {
            return new SandboxRunResult(SandboxExecutionStatus.UNKNOWN, null, null, null,
                "容器结束后无法读取退出码");
        }
        int exitCode = Integer.parseInt(inspectResult.getStandardOutput().trim());
        SandboxExecutionStatus status = exitCode == 0
            ? SandboxExecutionStatus.SUCCESS : SandboxExecutionStatus.FAILED;
        return terminalResult(containerName, status, exitCode);
    }

    private SandboxRunResult terminalResult(String containerName, SandboxExecutionStatus status,
        Integer exitCode) {
        DockerCommandResult logs = commandRunner.execute(command("logs", containerName));
        String reason = status == SandboxExecutionStatus.SUCCESS ? null : failureReason(status, exitCode);
        return new SandboxRunResult(status, exitCode, logs.getStandardOutput(),
            logs.getStandardError(), reason);
    }

    private ContainerState readState(String containerName) {
        DockerCommandResult result = inspect(containerName);
        if (!result.isSuccess()) {
            throw new IllegalStateException("执行期间无法确认沙箱容器状态");
        }
        return parseState(result.getStandardOutput());
    }

    private DockerCommandResult inspect(String containerName) {
        return commandRunner.execute(command("inspect", "--format", "{{.State.Status}}", containerName));
    }

    private ContainerState parseState(String value) {
        try {
            return ContainerState.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("Docker 返回了未知容器状态: " + value, exception);
        }
    }

    private void stopContainer(String containerName) {
        DockerCommandResult result = commandRunner.execute(command("kill", containerName));
        if (!result.isSuccess() && !isMissingContainer(result)) {
            throw new IllegalStateException("终止沙箱容器失败: " + result.getStandardError());
        }
    }

    private List<String> createCommand(SandboxExecution execution) {
        String resourceName = execution.getRuntimeResourceName();
        String sourcePath = sourceFile(resourceName).toAbsolutePath().toString();
        List<String> command = new ArrayList<>(command("create", "--name", resourceName,
            "--network", "none", "--read-only", "--cap-drop", "ALL",
            "--security-opt", "no-new-privileges:true", "--pids-limit",
            String.valueOf(executionLimitProperties.getProcessLimit()), "--memory",
            String.valueOf(executionLimitProperties.getMemoryLimitBytes()), "--cpus",
            String.valueOf(executionLimitProperties.getCpuLimit()), "--user", "65534:65534",
            "--tmpfs", "/tmp:rw,nosuid,nodev,noexec,size="
                + executionLimitProperties.getTemporaryDirectoryBytes(),
            "--mount", "type=bind,source=" + sourcePath + ",target=/sandbox.py,readonly",
            "--log-driver", "local", "--log-opt", "max-size=1m", "--log-opt", "max-file=1",
            "--log-opt", "compress=false",
            "--label", "aiagent.sandbox.execution-id=" + execution.getExecutionId()));
        if (!properties.getRuntimeName().isBlank()) {
            command.add("--runtime");
            command.add(properties.getRuntimeName());
        }
        command.add(properties.getPythonImage());
        command.addAll(List.of("python", "-I", "-S", "-B", "/sandbox.py"));
        return command;
    }

    /**
     * 创建任务专属只读脚本文件；
     * 容器只挂载该文件，不暴露工作目录和其他宿主机内容。
     */
    private void prepareSourceFile(SandboxExecution execution) {
        Path workDirectory = workDirectory(execution.getRuntimeResourceName());
        Path sourceFile = sourceFile(execution.getRuntimeResourceName());
        try {
            Files.createDirectories(workDirectory);
            Files.setPosixFilePermissions(workDirectory, Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE));
            Files.writeString(sourceFile, execution.getSourceCode(), StandardCharsets.UTF_8);
            Files.setPosixFilePermissions(sourceFile, Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.GROUP_READ,
                PosixFilePermission.OTHERS_READ));
        } catch (IOException exception) {
            throw new IllegalStateException("准备沙箱脚本文件失败", exception);
        }
    }

    /** 只删除由确定容器名定位的脚本和空目录，禁止递归删除不确定路径。 */
    private void deleteWorkDirectory(String containerName) {
        Path sourceFile = sourceFile(containerName);
        Path workDirectory = workDirectory(containerName);
        try {
            Files.deleteIfExists(sourceFile);
            Files.deleteIfExists(workDirectory);
        } catch (IOException exception) {
            throw new IllegalStateException("删除沙箱脚本文件失败", exception);
        }
    }

    private Path sourceFile(String containerName) {
        return workDirectory(containerName).resolve("sandbox.py");
    }

    private Path workDirectory(String containerName) {
        Path root = Path.of(properties.getWorkDirectory()).toAbsolutePath().normalize();
        Path workDirectory = root.resolve(containerName).normalize();
        if (!workDirectory.startsWith(root)) {
            throw new IllegalArgumentException("沙箱工作目录超出允许范围");
        }
        return workDirectory;
    }

    private List<String> command(String... arguments) {
        List<String> command = new ArrayList<>();
        command.add(properties.getCommand());
        command.addAll(List.of(arguments));
        return command;
    }

    private void runRequired(List<String> command, String message) {
        DockerCommandResult result = commandRunner.execute(command);
        if (!result.isSuccess()) {
            throw new IllegalStateException(message + ": " + result.getStandardError());
        }
    }

    private boolean isMissingContainer(DockerCommandResult result) {
        String error = (result.getStandardError() + result.getStandardOutput()).toLowerCase(Locale.ROOT);
        return error.contains("no such object") || error.contains("no such container");
    }

    private String failureReason(SandboxExecutionStatus status, Integer exitCode) {
        if (status == SandboxExecutionStatus.TIMED_OUT) {
            return "脚本执行超时";
        }
        if (status == SandboxExecutionStatus.CANCELLED) {
            return "脚本执行已取消";
        }
        return "脚本退出码非零: " + exitCode;
    }

    private void sleep() {
        try {
            Thread.sleep(POLL_INTERVAL.toMillis());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("沙箱执行等待被中断", exception);
        }
    }

    private enum ContainerState {
        CREATED,
        RUNNING,
        RESTARTING,
        PAUSED,
        EXITED,
        DEAD,
        REMOVING
    }
}
