# AIAgent

AIAgent 是一个 Java 排障智能体，支持问题排查（`PROBLEM`）和知识答疑（`KNOWLEDGE`）。模型决定下一步查什么，Harness 负责组装上下文、检查权限、执行工具、回填证据和保存任务状态。

## 技术基线

- JDK 17
- Gradle 8.14 Wrapper
- Spring Boot 4.1.0
- Spring AI 2.0.0
- MySQL 8、MyBatis 4；数据库结构由公司数据库平台发布 DDL
- Redis 7（会话缓存、权限缓存和任务事件流）
- Lombok
- JUnit Jupiter / JUnit Platform

## 服务与调用路径

| 服务 | 职责与调用关系 |
| --- | --- |
| `agent-service` | 用 Spring MVC 接收请求，通过 `SseEmitter` 推送事件。后台通过 Spring AI 的 OpenAI 兼容适配器流式调用模型，执行 Harness 内部工具或通过 MCP 调用外部工具。当前默认主模型和标题模型都是 DeepSeek 的 `deepseek-flash`。 |
| `mcp-server` | 用 Spring MVC 提供无状态 Streamable HTTP 工具入口。知识检索和服务入口定位经这里调用 `rag-service`；DevOps 和代码读取默认使用 Mock 数据。 |
| `rag-service` | 提供文档入库、检索和重排的内部 HTTP 接口，用 `RestClient` 访问 Elasticsearch 和硅基流动。 |
| `rag-manager` | 提供知识库管理接口，通过 HTTP 调用 `rag-service` 读写文档。 |
| `sandbox-service` | 接收 MCP 提交的 Python 脚本任务，持久化执行状态，在一次性 Docker 容器或 Kubernetes Job 中执行。[运行说明](app/sandbox-service/README.md) |

五个应用位于 `app/`，可独立构建和部署。它们共用 `lib/observability` 提供的观测基础设施。评测用例和执行器在 `eval/`，压测数据准备和执行脚本在 `loadtest/`。

## 一个排障任务如何执行

1. 客户端在会话中提交当前消息、上一条助手消息 ID 和 `Idempotency-Key`。`TaskLifecycleService.submitTask()` 创建或识别已有任务；新任务与消息占位写入 MySQL，HTTP 请求返回 `taskId`。
2. `AgentTaskRunner.runTask()` 在后台取得执行权，恢复本次问题的上下文。`AgentLoopService.runMainLoop()` 将提示词、历史消息和可用工具组成请求，通过 `Llm.stream()` 接收文本增量和工具调用。
3. 模型一次返回多个工具调用时，Harness 先校验参数、权限、限额和依赖关系，再并发执行相互独立的调用。等本批全部结束，按原调用顺序和 `toolCallId` 回填结果；单个工具失败也有自己的结果。
4. 下一轮模型根据工具结果继续取证或结束任务。大结果以预览和快照回读入口返回；排障任务可将假设、证据及其引用持久化，供后续判断和结论校验。
5. 任务事件先写 MySQL，再按任务内顺序投递 Redis Stream，由独立 SSE 接口发送。关闭页面只断开订阅。显式取消写入 MySQL；执行实例失联且租约过期时，任务收尾为 `INTERRUPTED`。

### 模型与上下文预算

模型连接由 `app.llm` 配置。排障上下文的设计参考是 **Qwen 3.x 的 128K 部署窗口**。每次请求前，Harness 按实际消息和工具定义估算输入，超过 `app.conversation.max-context-tokens=64000` 时依次尝试工具结果老化、旧工具交互折叠和全量摘要，满足预算即停止。

单条工具结果按 4,096 个字符做展示预算，约合 2K 估算 token。一轮最多 4 个工具，共享 8,192 估算 token 的结果预算。设计目标是让前半段推理保留原始证据，带较长会话历史时可能在第 5～6 轮取证后触发压缩。实际轮次取决于历史长度和结果大小，单个任务最多调用工具 12 次。[阈值推算与验证边界](docs/上下文预算上线验收方案.md)

### 配置与源码入口

- `agent-prompt.yml` 通过 `spring.config.import` 加载，用 `app.prompt` 分别配置知识答疑与问题排查的提示词。
- `app.agent-loop` 控制模型轮次和时长预算，`app.tool-call` 控制任务及单轮工具限额、重试和结果预览。
- `app.task` 控制后台任务、心跳和事件保留时间；`app.conversation` 控制会话保留、最近消息和上下文预算。
- 代码从 `web/controller/AgentTaskController` 进入，沿 `task/service`、`core/AgentLoopService` 阅读。模型适配在 `llm/adapter`，工具执行在 `tool/`，上下文组装与压缩在 `context/`。[Reactor 代码阅读说明](docs/Reactor代码阅读说明.md)

## 会话历史与缓存

MySQL 保存会话、消息、任务执行权、取消状态、工具执行记录、排障证据及待投递事件。新 Agent 库使用[完整建表脚本](app/agent-service/src/main/resources/db/agent-service-schema.sql)；已有环境按已发布版本核对[增量脚本](app/agent-service/src/main/resources/db/)，当前目录包含 v2 至 v18。任务提交指纹从 v11 引入，无法核对完整参数的旧幂等键会被拒绝。

Redis 的会话消息列表和元数据 Hash 以租户、用户和会话 ID 分区，问题上下文在相同分区下按 `problemId` 隔离。缓存默认保留 7 天，缺失时可从 MySQL 恢复。SSE 事件使用独立的 `aiagent:task:{taskId}:events` Stream，默认保留 24 小时。

MCP 端点是 `/api/mcp`。`agent-service` 优先读取 Caffeine 中的工具列表，快照缺失或过期时重新发现工具，后台也会定期刷新。多个 Agent 实例各自维护本地快照，工具发布后可能短暂看到不同版本。

## 构建与运行

构建使用 JDK 17。macOS 可用以下命令设置当前终端并运行测试：

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 17)
./gradlew clean test
```

生产部署按环境配置 MySQL、Redis、MCP 地址及业务参数。
主模型与标题模型共用环境变量 `APP_LLM_API_KEY`，RAG 的向量化和重排使用 `SILICON_FLOW_API_KEY`。
本地运行和 Docker Compose 使用相同的变量名。仓库配置中的密钥注入位置统一用 `# API_KEY` 标记，便于扫描。

本机开发先启动依赖并按上节说明准备 Agent 数据库：

```bash
docker compose up -d mysql redis elasticsearch
```

设置所需的模型环境变量后，在不同终端分别启动要联调的服务。沙箱直接启动时默认使用 `kubernetes-local`，需要先准备 kind；使用本机 Docker 的启动参数见[沙箱运行说明](app/sandbox-service/README.md)。

```bash
./gradlew :app:agent-service:bootRun
./gradlew :app:mcp-server:bootRun
./gradlew :app:rag-manager:bootRun
./gradlew :app:rag-service:bootRun
./gradlew :app:sandbox-service:bootRun
```

`localhost:8000` 是 Agent 后端 API。工作台在相邻的 `AIAgentWeb` 工程，安装其依赖后运行 `pnpm dev`，默认访问 `http://localhost:5173`。如需连同观测面板、Prometheus 和 Grafana 一起启动，可按[本地观测环境](docs/观测面板/本地运行.md)操作。

也可直接调用 API。先创建排障会话，响应中的 `id` 用来替换下一步 URL 中的 `{conversationId}`。

```bash
curl --request POST http://localhost:8000/api/v1/conversations \
  --header 'Content-Type: application/json' \
  --data '{"mode":"PROBLEM"}'
```

前端使用返回的会话 ID 创建后台任务，请求中不上传历史消息；同一次提交重试必须复用
`Idempotency-Key`：

```bash
curl --request POST http://localhost:8000/api/v1/conversations/{conversationId}/tasks/submit \
  --header 'Content-Type: application/json' \
  --header 'Idempotency-Key: 84eeb586-d874-47e8-9c8a-37d8e18a9217' \
  --data '{"content":"检查 order-service 当前状态并说明异常原因","previousAssistantMessageId":null}'
```

将响应中的 `taskId` 填入订阅地址：

```bash
curl --no-buffer http://localhost:8000/api/v1/tasks/{taskId}/events \
  --header 'Accept: text/event-stream'
```

断线重连时通过 `Last-Event-ID` 请求头传入最后处理成功的事件 ID，后端从 Redis Stream 的下一条事件继续读取。
Redis 不可用时后台任务继续执行，事件留在数据库等待有序补发；事件连接定期核对数据库终态。
页面通过 `GET /api/v1/tasks/{taskId}/status` 轻量核对终态，结束后才读取时间线和完整消息。
任务已经结束时，事件接口返回数据库终态；完整回答仍可通过会话消息接口读取。
如果创建请求的响应丢失，客户端用同一请求体和同一 `Idempotency-Key` 重试提交；
服务端在会话事务内核对参数并返回原任务标识，不会重复触发模型和工具。

以下为同一任务的 SSE 事件节选。并发工具事件用 `toolCallId` 关联。

```text
event: task_started
data: {"type":"TASK_STARTED","taskId":"c8da65b5-67a8-4e2a-b0ac-fbc2e6e868cb","conversationId":"...","userMessageId":1,"assistantMessageId":2}

event: content_delta
data: {"type":"CONTENT_DELTA","taskId":"c8da65b5-67a8-4e2a-b0ac-fbc2e6e868cb","content":"正在检查"}

event: task_completed
data: {"type":"TASK_COMPLETED","taskId":"c8da65b5-67a8-4e2a-b0ac-fbc2e6e868cb","answer":"服务状态正常。","modelRequestCount":2,"toolExecutions":[]}
```

示例使用本机默认身份（仓库配置 `app.user-context.local-default-enabled=true`）。生产环境须关闭该开关，由可信网关注入 `X-Tenant-Id` 和 `X-User-Id`。

## 本地 RAG 检索开发

本地 RAG 使用根 Compose 中的单节点 Elasticsearch。

```bash
docker compose up -d elasticsearch
# 先在当前环境设置 SILICON_FLOW_API_KEY
./gradlew :app:rag-service:bootRun
```

API Key 不写入仓库。RAG 服务默认使用以下模型和地址：

```text
Embedding：BAAI/bge-large-zh-v1.5
Reranker：BAAI/bge-reranker-v2-m3
Base URL：https://api.siliconflow.cn/v1
Elasticsearch：http://localhost:9200
```

ES Index Template 位于 `app/rag-service/src/main/resources/es/rag-knowledge-chunk-template.json`。
服务第一次访问索引时会先幂等写入 `rag-knowledge-chunk-template`，再创建索引；模板负责 Dense Vector、CJK
分词、原文不索引和严格字段映射。

文档入库接口会依次执行结构感知分块、递归切分、固定窗口兜底、Embedding 和 ES Bulk 写入：

```bash
curl --request POST http://localhost:8201/internal/v1/rag/documents/index \
  --header 'Content-Type: application/json' \
  --data '{
    "knowledgeBaseId":"troubleshooting",
    "documentId":"connection-pool-001",
    "title":"连接池排障手册",
    "sourceUri":"docs/connection-pool.md",
    "content":"## 连接池排查\n\n检查活跃连接数、等待线程数和数据库慢查询。"
  }'
```

检索先并行执行关键词召回与查询向量化，再用查询向量执行 Dense KNN，将两路候选按 RRF 融合后调用 Reranker 精排。

```bash
curl --request POST http://localhost:8201/internal/v1/rag/search \
  --header 'Content-Type: application/json' \
  --data '{
    "knowledgeBaseId":"troubleshooting",
    "query":"数据库连接一直拿不到怎么办",
    "topK":5
  }'
```

也可以独立生成某个服务的可执行 JAR：

```bash
./gradlew :app:agent-service:bootJar
./gradlew :app:mcp-server:bootJar
./gradlew :app:rag-manager:bootJar
./gradlew :app:rag-service:bootJar
./gradlew :app:sandbox-service:bootJar
```

### 服务端口

各服务的健康检查路径均为 `/actuator/health`。运行方式决定 MCP 的访问地址：

| 服务 | 本机 bootRun | 根 compose.yml 宿主机 → 容器 |
| --- | ---: | --- |
| agent-service | 8000 | 8000 → 8000 |
| mcp-server | 8100 | 8101 → 8081 |
| rag-manager | 8200 | 8200 → 8200 |
| rag-service | 8201 | 8201 → 8201 |
| sandbox-service | 8300 | 根 Compose 未定义该服务 |

本机直接运行时，Agent 连接 `http://localhost:8100/api/mcp`。在根 Compose 网络内，Agent 连接 `http://mcp-server:8081/api/mcp`；宿主机访问该容器用 `http://localhost:8101/api/mcp`。

## 服务数据边界

- `agent-service` 负责会话、消息、后台任务和 Agent 执行状态。
- `mcp-server` 负责工具注册、工具配置以及工具执行相关数据。
- `rag-service` 负责知识库、文档、切片、向量索引和检索配置，并完整保存 RAG 业务数据。
- `sandbox-service` 保存脚本任务状态、执行租约与结果。
- `rag-manager` 不能直接访问 `rag-service` 的数据库；它通过远程接口完成知识库管理。

### `knowledgeBaseId` 的职责

`knowledgeBaseId` 是本次 RAG 检索的目标知识库逻辑标识，不是用户 ID、文档 ID，也不是向量切片 ID。
它解决的是“同一个问题应该到哪一个知识域里检索”：例如订单服务手册、支付服务手册和公司通用排障规范
可以分别属于不同知识库。保留这个字段可以保证检索范围明确、知识域相互隔离、权限校验有落点，
并且让调用链能够审计本次回答使用了哪个知识库。

当前知识答疑暂时复用入口定位配置中的 `service-description` 知识库。该标识由 MCP 服务端配置注入，
不会出现在模型可见的工具参数中；RAG 内部请求仍保留该字段，用于检索范围隔离和结果审计。
后续增加多个知识库时，应在 Harness 中增加服务端知识库路由，不应把真实标识直接交给用户或模型填写。

服务可以拥有自己的数据库，但不能跨服务直接读写其他服务的数据。无状态服务不需要为了形式上的独立而强制建库。

## 后续演进建议

### 问题排查优化点

入口服务确认门禁：`findServiceEntry` 仅返回候选。若召回错误，Agent 可能沿错误 `appId` 继续排查。
后续由 Harness 保存候选状态，先执行低成本实时验证；获得关联证据后才确认并深入排查，验证失败则切换候选、
重新检索或向用户补充提问，避免错误路径持续放大。

只有出现稳定且被至少两个领域复用的代码时，再增加 `shared/shared-kernel`。不要先建立泛化的 `common`，
否则领域对象、异常和工具类容易无边界地堆积。

RAG 内部先在 `rag-service` 中按 ingestion、retrieval、rerank 等包隔离。只有扩缩容、数据一致性或团队归属
明显不同，再将它们升级为独立微服务。
