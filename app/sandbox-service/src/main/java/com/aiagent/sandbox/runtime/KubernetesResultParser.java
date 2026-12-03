package com.aiagent.sandbox.runtime;

import com.aiagent.sandbox.domain.SandboxExecutionStatus;
import com.aiagent.sandbox.domain.SandboxRunResult;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.springframework.stereotype.Component;

/** 解析执行镜像输出的单行结果协议，用户输出经过 Base64 后不会破坏字段边界。 */
@Component
public class KubernetesResultParser {

    static final String RESULT_PREFIX = "AIA_SANDBOX_RESULT_V1|";

    public SandboxRunResult parse(String logs, Integer podExitCode) {
        String resultLine = lastResultLine(logs);
        if (resultLine == null) {
            return missingResult(podExitCode);
        }
        try {
            String[] fields = resultLine.substring(RESULT_PREFIX.length()).split("\\|", -1);
            if (fields.length != 4) {
                return invalidResult(podExitCode);
            }
            SandboxExecutionStatus status = SandboxExecutionStatus.valueOf(fields[0]);
            Integer exitCode = fields[1].isBlank() ? null : Integer.valueOf(fields[1]);
            return new SandboxRunResult(status, exitCode, decode(fields[2]), decode(fields[3]),
                failureReason(status, exitCode));
        } catch (IllegalArgumentException exception) {
            return invalidResult(podExitCode);
        }
    }

    private String lastResultLine(String logs) {
        if (logs == null || logs.isBlank()) {
            return null;
        }
        List<String> lines = logs.lines().toList();
        for (int index = lines.size() - 1; index >= 0; index--) {
            if (lines.get(index).startsWith(RESULT_PREFIX)) {
                return lines.get(index);
            }
        }
        return null;
    }

    private String decode(String value) {
        return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
    }

    private SandboxRunResult missingResult(Integer exitCode) {
        return new SandboxRunResult(SandboxExecutionStatus.FAILED, exitCode, null, null,
            "执行 Pod 已结束，但没有生成结构化结果");
    }

    private SandboxRunResult invalidResult(Integer exitCode) {
        return new SandboxRunResult(SandboxExecutionStatus.FAILED, exitCode, null, null,
            "执行 Pod 返回了无法解析的结构化结果");
    }

    private String failureReason(SandboxExecutionStatus status, Integer exitCode) {
        if (status == SandboxExecutionStatus.SUCCESS) {
            return null;
        }
        if (status == SandboxExecutionStatus.TIMED_OUT) {
            return "脚本执行超时";
        }
        return "脚本退出码非零: " + exitCode;
    }
}
