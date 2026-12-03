package com.aiagent.sandbox.api;

import com.aiagent.sandbox.domain.SandboxLanguage;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/** 创建沙箱执行任务的内部请求。 */
@Getter
@Setter
public class SandboxExecutionRequest {

    @NotBlank
    @Size(max = 64)
    @Pattern(regexp = "[a-zA-Z0-9._:-]+")
    private String tenantId;

    @NotBlank
    @Size(max = 160)
    @Pattern(regexp = "[a-zA-Z0-9._:-]+")
    private String idempotencyKey;

    @NotNull
    private SandboxLanguage language = SandboxLanguage.PYTHON;

    @NotBlank
    private String sourceCode;

    @Min(1)
    @Max(120)
    private int timeoutSeconds = 10;
}
