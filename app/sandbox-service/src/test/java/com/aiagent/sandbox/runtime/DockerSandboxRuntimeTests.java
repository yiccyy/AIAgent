package com.aiagent.sandbox.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.aiagent.sandbox.config.properties.AppProperties.DockerRuntimeProperties;
import com.aiagent.sandbox.config.properties.AppProperties.ExecutionLimitProperties;
import com.aiagent.sandbox.config.properties.AppProperties.SandboxWorkerProperties;
import com.aiagent.sandbox.domain.SandboxExecution;
import com.aiagent.sandbox.domain.SandboxExecutionStatus;
import com.aiagent.sandbox.domain.SandboxRunResult;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

/** 验证 Docker 命令使用参数数组并包含关键隔离边界。 */
class DockerSandboxRuntimeTests {

    @TempDir
    private Path temporaryDirectory;

    @Test
    void shouldCreateRestrictedContainerWithoutShellConcatenation() {
        DockerCommandRunner commandRunner = mock(DockerCommandRunner.class);
        when(commandRunner.execute(anyList())).thenReturn(
            result(1, "", "No such object"),
            result(0, "container-id", ""),
            result(0, "container-id", ""),
            result(0, "exited", ""),
            result(0, "0", ""),
            result(0, "ok\n", ""));
        DockerRuntimeProperties properties = new DockerRuntimeProperties();
        properties.setWorkDirectory(temporaryDirectory.toString());
        SandboxWorkerProperties workerProperties = new SandboxWorkerProperties();
        Clock clock = Clock.fixed(Instant.parse("2026-09-23T00:00:00Z"), ZoneOffset.UTC);
        DockerSandboxRuntime runtime = new DockerSandboxRuntime(
            properties, commandRunner, workerProperties, new ExecutionLimitProperties(), clock);

        SandboxRunResult result = runtime.execute(execution(), () -> { }, () -> false);

        assertThat(result.getStatus()).isEqualTo(SandboxExecutionStatus.SUCCESS);
        assertThat(result.getStandardOutput()).isEqualTo("ok\n");
        ArgumentCaptor<List<String>> captor = ArgumentCaptor.forClass(List.class);
        org.mockito.Mockito.verify(commandRunner, org.mockito.Mockito.times(6)).execute(captor.capture());
        List<String> createCommand = captor.getAllValues().get(1);
        assertThat(createCommand).contains("--network", "none", "--read-only", "--cap-drop", "ALL");
        assertThat(createCommand).contains("--security-opt", "no-new-privileges:true");
        assertThat(createCommand).doesNotContain("sh", "bash", "/bin/sh");
        assertThat(createCommand).doesNotContain("print('ok')");
        assertThat(createCommand.get(createCommand.size() - 1)).isEqualTo("/sandbox.py");
        assertThat(createCommand).anyMatch(value -> value.contains("target=/sandbox.py,readonly"));
    }

    private SandboxExecution execution() {
        SandboxExecution execution = new SandboxExecution();
        execution.setExecutionId("execution-1");
        execution.setRuntimeResourceName("aiagent-sandbox-execution1");
        execution.setSourceCode("print('ok')");
        execution.setTimeoutSeconds(10);
        execution.setStartedAt(Instant.parse("2026-09-23T00:00:00Z"));
        return execution;
    }

    private DockerCommandResult result(int exitCode, String output, String error) {
        return new DockerCommandResult(exitCode, output, error);
    }
}
