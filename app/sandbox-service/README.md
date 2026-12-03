# 脚本沙箱服务

该服务是脚本执行的独立控制面。MCP 只负责提交和查询任务，真正的脚本始终在一次性隔离容器中运行。

## 执行流程

1. MCP 使用 `taskId + toolCallId` 构造稳定幂等键并提交任务。
2. 沙箱服务依靠数据库唯一约束原子创建 `PENDING` 记录。
3. 工作线程领取任务并写入 `RUNNING`、工作实例和租约。
4. 当前运行时创建确定名称的 Docker 容器或 Kubernetes Job。
5. 工作线程观察取消、超时和运行资源状态，并持续续租。
6. 最终结果先持久化，再删除容器或 Job、Pod、源码 Secret。
7. MCP 中断或重启后，使用原幂等键可读取同一任务及其结果。

## 本地运行

```bash
docker compose up -d mysql
docker pull python:3.12-alpine@sha256:4c47124a8391cb7a9f571164147d154777cf012a4ece5f86097130d7a4478111
./gradlew :app:sandbox-service:bootRun --args='--spring.profiles.active=default'
```

本地配置提供测试令牌；生产环境必须通过 `SANDBOX_SERVICE_TOKEN` 覆盖。

## 本地 Kubernetes 验证

需要本机已经启动 Docker，并安装 `kind` 和 `kubectl`。

```bash
app/sandbox-service/scripts/prepare-kind.sh
docker compose up -d mysql
./gradlew :app:sandbox-service:bootRun
```

准备脚本按以下步骤工作：

1. 创建或复用 `aiagent-sandbox` kind 集群。
2. 构建受控 Python 执行镜像并直接载入 kind。
3. 创建独立命名空间、最小权限 RBAC 和默认拒绝网络策略。
4. 为本地节点增加沙箱专用标签，验证节点选择规则。

本地 `sandbox-service` 通过 kubeconfig 调用 kind API，实际链路为
`sandbox-service -> Job -> Pod -> 执行镜像 -> 结构化结果 -> 清理资源`。本地验证覆盖 K8s API、
任务生命周期和故障恢复，但不等同于生产 gVisor/Kata 安全边界。

## 运行时配置

- `app.sandbox-runtime.type=docker`：本地快速开发，直接调用 Docker。
- `app.sandbox-runtime.type=kubernetes`：通过 Kubernetes API 管理一次性 Job。
- `app.kubernetes-runtime.runtime-class-name`：生产环境填写运维提供的 gVisor/Kata RuntimeClass。
- `app.kubernetes-runtime.node-selector`：生产环境填写沙箱专用节点标签。
- `app.kubernetes-runtime.runner-image`：生产环境填写公司镜像仓库中的固定摘要地址。

除 `kubernetes-local` 配置外，Kubernetes 模式会拒绝可变镜像标签、空 RuntimeClass 或空节点选择器，
防止普通 K8s Pod 被误当作生产安全沙箱。若公司采用等价的虚拟机节点隔离，必须经过安全评审后显式配置
`allow-standard-runtime=true`。

Kubernetes 模式使用不可变 Secret 只读挂载源码。生产集群必须为 etcd 启用静态加密，
并将 RBAC 严格限制在独立沙箱命名空间。节点级进程数量上限需要由运维在沙箱节点配置
`podPidsLimit`，不能仅依靠业务 Pod 模板实现。

## 当前隔离边界

- 容器内使用非特权用户 `65534:65534`。
- 禁止网络。
- 根文件系统只读，仅提供容量受限且不可执行的 `/tmp`。
- 删除全部 Linux capabilities，并启用 `no-new-privileges`。
- 限制 CPU、内存、进程数、执行时间和日志大小。
- 不向容器传递宿主机环境变量、密钥和项目目录。
- 脚本使用单文件只读挂载，不出现在 Docker 命令参数中。

本地 Docker 和 kind 都主要用于流程验证。生产环境执行不可信代码时，应将执行 Pod 调度到
专用沙箱节点，并配置 gVisor、Kata Containers 或独立虚拟机运行时。禁止把 Docker Socket
或 Kubernetes 管理凭据暴露给 Agent、MCP 服务及执行 Pod。
