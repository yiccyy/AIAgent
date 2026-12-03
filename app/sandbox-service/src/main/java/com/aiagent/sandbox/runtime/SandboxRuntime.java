package com.aiagent.sandbox.runtime;

import com.aiagent.sandbox.domain.SandboxExecution;
import com.aiagent.sandbox.domain.SandboxRunResult;
import java.util.function.BooleanSupplier;

/** 隔离运行时边界，便于本地 Docker 与生产 gVisor、Kata 等实现替换。 */
public interface SandboxRuntime {

    /** 返回健康检查和日志使用的稳定运行时名称。 */
    String getName();

    /** 检查运行时和固定脚本镜像是否已经准备完成。 */
    boolean isAvailable();

    SandboxRunResult execute(SandboxExecution execution, Runnable heartbeat,
        BooleanSupplier cancelRequested);

    void cleanup(String resourceName);
}
