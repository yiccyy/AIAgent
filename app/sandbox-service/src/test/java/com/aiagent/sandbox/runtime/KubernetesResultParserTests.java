package com.aiagent.sandbox.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.aiagent.sandbox.domain.SandboxExecutionStatus;
import com.aiagent.sandbox.domain.SandboxRunResult;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;

/** 验证执行镜像结果协议不会被用户输出中的换行和分隔符破坏。 */
class KubernetesResultParserTests {

    private final KubernetesResultParser parser = new KubernetesResultParser();

    @Test
    void shouldParseSuccessResult() {
        String logs = "AIA_SANDBOX_RESULT_V1|SUCCESS|0|" + encode("a|b\n") + "|" + encode("");

        SandboxRunResult result = parser.parse(logs, 0);

        assertThat(result.getStatus()).isEqualTo(SandboxExecutionStatus.SUCCESS);
        assertThat(result.getExitCode()).isZero();
        assertThat(result.getStandardOutput()).isEqualTo("a|b\n");
        assertThat(result.getFailureReason()).isNull();
    }

    @Test
    void shouldParseTimedOutResult() {
        String logs = "AIA_SANDBOX_RESULT_V1|TIMED_OUT||" + encode("partial") + "|" + encode("");

        SandboxRunResult result = parser.parse(logs, 124);

        assertThat(result.getStatus()).isEqualTo(SandboxExecutionStatus.TIMED_OUT);
        assertThat(result.getStandardOutput()).isEqualTo("partial");
        assertThat(result.getFailureReason()).isEqualTo("脚本执行超时");
    }

    @Test
    void shouldFailClosedWhenResultIsMissing() {
        SandboxRunResult result = parser.parse("user output", 137);

        assertThat(result.getStatus()).isEqualTo(SandboxExecutionStatus.FAILED);
        assertThat(result.getFailureReason()).contains("没有生成结构化结果");
    }

    private String encode(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
}
