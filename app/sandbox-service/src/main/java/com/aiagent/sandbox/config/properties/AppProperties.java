package com.aiagent.sandbox.config.properties;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** 沙箱服务应用配置，业务自定义项统一使用 app 前缀。 */
@Getter
@Setter
@Validated
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    @Valid
    private SandboxWorkerProperties sandboxWorker = new SandboxWorkerProperties();

    @Valid
    private SandboxRuntimeProperties sandboxRuntime = new SandboxRuntimeProperties();

    @Valid
    private ExecutionLimitProperties executionLimit = new ExecutionLimitProperties();

    @Valid
    private DockerRuntimeProperties dockerRuntime = new DockerRuntimeProperties();

    @Valid
    private KubernetesRuntimeProperties kubernetesRuntime = new KubernetesRuntimeProperties();

    @Valid
    private ApiSecurityProperties apiSecurity = new ApiSecurityProperties();

    /** Kubernetes 模式必须显式满足镜像、运行时和专用节点三项生产安全前提。 */
    @AssertTrue(message = "Kubernetes 沙箱的镜像、RuntimeClass 或专用节点配置不安全")
    public boolean isKubernetesSecurityConfigurationValid() {
        if (sandboxRuntime.getType() != SandboxRuntimeType.KUBERNETES) {
            return true;
        }
        boolean imageSafe = kubernetesRuntime.isAllowMutableRunnerImage()
            || kubernetesRuntime.hasRunnerImageDigest();
        boolean runtimeSafe = kubernetesRuntime.isAllowStandardRuntime()
            || (kubernetesRuntime.getRuntimeClassName() != null
                && !kubernetesRuntime.getRuntimeClassName().isBlank());
        return imageSafe && runtimeSafe && !kubernetesRuntime.getNodeSelector().isEmpty();
    }

    /** 沙箱工作线程和任务租约配置，修改后需要重启服务。 */
    @Getter
    @Setter
    public static class SandboxWorkerProperties {

        @Min(1)
        @Max(64)
        private int workerCount = 2;

        @NotNull
        private Duration scanInterval = Duration.ofMillis(200);

        @NotNull
        private Duration leaseDuration = Duration.ofSeconds(10);

        @NotNull
        private Duration heartbeatInterval = Duration.ofSeconds(2);

        @NotNull
        private Duration shutdownTimeout = Duration.ofSeconds(30);

        /**
         * 1、校验扫描和心跳为正数；
         * 2、保证心跳早于租约到期，避免正常任务被其他实例接管。
         */
        @AssertTrue(message = "沙箱工作线程的扫描、心跳和租约配置不合法")
        public boolean isLeaseConfigurationValid() {
            return positive(scanInterval) && positive(heartbeatInterval) && positive(leaseDuration)
                && heartbeatInterval.compareTo(leaseDuration) < 0;
        }

        /** 检查时长是否为严格正数。 */
        private boolean positive(Duration value) {
            return value != null && !value.isZero() && !value.isNegative();
        }
    }

    /** 沙箱运行时选择，本地默认 Docker，K8s 环境通过配置显式切换。 */
    @Getter
    @Setter
    public static class SandboxRuntimeProperties {

        @NotNull
        private SandboxRuntimeType type = SandboxRuntimeType.DOCKER;
    }

    /** Docker 与 Kubernetes 共用的单任务资源和输入输出边界。 */
    @Getter
    @Setter
    public static class ExecutionLimitProperties {

        @Min(16 * 1024 * 1024)
        @Max(2L * 1024 * 1024 * 1024)
        private long memoryLimitBytes = 128L * 1024 * 1024;

        @DecimalMin("0.1")
        @DecimalMax("4.0")
        private double cpuLimit = 0.5D;

        @Min(16)
        @Max(512)
        private int processLimit = 64;

        @Min(1024 * 1024)
        @Max(256 * 1024 * 1024)
        private long temporaryDirectoryBytes = 16L * 1024 * 1024;

        @Min(1024)
        @Max(1024 * 1024)
        private int maximumOutputBytes = 64 * 1024;

        @Min(1024)
        @Max(256 * 1024)
        private int maximumSourceBytes = 32 * 1024;

        @Min(1)
        @Max(120)
        private int maximumTimeoutSeconds = 30;
    }

    /** Docker 隔离运行时配置，生产环境需要将镜像固定到可信摘要。 */
    @Getter
    @Setter
    public static class DockerRuntimeProperties {

        @NotBlank
        private String command = "docker";

        @NotBlank
        private String pythonImage = "python:3.12-alpine";

        @NotBlank
        private String workDirectory = java.nio.file.Path.of(
            System.getProperty("java.io.tmpdir"), "aiagent-sandbox-work").toString();

        private String runtimeName = "";

        @NotNull
        private Duration commandTimeout = Duration.ofSeconds(15);

        @NotNull
        private Duration availabilityCheckInterval = Duration.ofSeconds(5);

        /** Docker 管理命令必须有明确超时，避免工作线程永久等待 Docker 守护进程。 */
        @AssertTrue(message = "Docker 管理命令超时必须在一秒到两分钟之间")
        public boolean isCommandTimeoutValid() {
            return commandTimeout != null && commandTimeout.compareTo(Duration.ofSeconds(1)) >= 0
                && commandTimeout.compareTo(Duration.ofMinutes(2)) <= 0
                && availabilityCheckInterval != null && !availabilityCheckInterval.isZero()
                && !availabilityCheckInterval.isNegative();
        }
    }

    /** Kubernetes Job 执行配置，公司环境的节点和 RuntimeClass 约束全部由部署参数注入。 */
    @Getter
    @Setter
    public static class KubernetesRuntimeProperties {

        @NotBlank
        private String namespace = "aiagent-sandbox";

        @NotBlank
        private String runnerImage = "aiagent/sandbox-python-runner:local";

        @NotBlank
        private String imagePullPolicy = "IfNotPresent";

        private boolean allowMutableRunnerImage;

        private boolean allowStandardRuntime;

        private String runtimeClassName = "";

        @NotNull
        private Map<String, String> nodeSelector = new LinkedHashMap<>();

        @NotNull
        private Duration pollInterval = Duration.ofMillis(200);

        @NotNull
        private Duration availabilityCheckInterval = Duration.ofSeconds(5);

        @NotNull
        private Duration controlGracePeriod = Duration.ofSeconds(15);

        @Min(60)
        @Max(604800)
        private int safetyCleanupSeconds = 86400;

        /** K8s 轮询必须为正数，避免工作线程忙等或永久不检查任务状态。 */
        @AssertTrue(message = "Kubernetes 运行时轮询配置必须为正数")
        public boolean isPollingConfigurationValid() {
            return positive(pollInterval) && positive(availabilityCheckInterval)
                && controlGracePeriod != null
                && controlGracePeriod.compareTo(Duration.ofSeconds(5)) >= 0
                && controlGracePeriod.compareTo(Duration.ofSeconds(60)) <= 0;
        }

        private boolean positive(Duration value) {
            return value != null && !value.isZero() && !value.isNegative();
        }

        /** 固定摘要格式用于阻止生产环境因镜像标签漂移而执行未经验证的内容。 */
        public boolean hasRunnerImageDigest() {
            return runnerImage != null && runnerImage.matches(".+@sha256:[a-f0-9]{64}");
        }
    }

    /** 支持的沙箱运行时，禁止通过任意字符串选择未注册实现。 */
    public enum SandboxRuntimeType {
        DOCKER,
        KUBERNETES
    }

    /** 沙箱内部接口鉴权配置，令牌必须由部署环境注入。 */
    @Getter
    @Setter
    public static class ApiSecurityProperties {

        @NotBlank
        private String authToken;
    }
}
