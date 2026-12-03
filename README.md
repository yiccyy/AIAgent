# AIAgent

AIAgent 是一个采用 Gradle 多模块大仓模式的 Java Agent 微服务项目。每个叶子模块都是独立的 Spring Boot
应用，可以分别构建、测试、发布和扩缩容。`agent-service` 已实现模型、工具、会话持久化、会话缓存和后台任务管理。

## 技术基线

- JDK 17
- Gradle 8.14 Wrapper
- Spring Boot 4.1.0
- Spring AI 2.0.0
- MySQL 8、MyBatis 4；数据库结构由公司数据库平台发布 DDL
- Redis 7（Reactive Redis）
- Lombok
- JUnit 5

## 依赖边界

- 所有微服务共享 Spring Boot、Spring AI BOM、Actuator、Validation 和测试基础依赖。
- `agent-service` 使用 WebFlux、模型无关的 ChatClient API 和 MCP WebFlux Client。
- `mcp-server` 使用 Spring AI MCP Server WebFlux Starter，并采用 Streamable-HTTP 协议。
- `rag-manager` 使用 WebMVC，不依赖 Agent 或 RAG 的实现代码。
- `rag-service` 使用 WebMVC 暴露内部接口，使用 Reactor WebClient 调用硅基流动模型和 Elasticsearch。

`agent-service` 已接入阿里云百炼。百炼通过 OpenAI 兼容协议提供流式输出和工具调用，项目继续使用 Spring AI
2.0 的统一模型 API。会话、消息、任务、工具执行、取消状态和待投递事件保存在 MySQL；Redis 保存七天会话缓存
和二十四小时 SSE 事件副本。任务执行和最终结果不以 Redis 可用性为前提。

## 目录结构

```text
AIAgent/
├── app/
│   ├── agent-service/    # 会话、后台任务、模型调用与工具执行
│   ├── mcp-server/       # MCP 协议接入、工具暴露与资源发布
│   ├── rag-manager/      # 知识库管理后台的服务端接口
│   └── rag-service/      # 文档处理、检索、重排与上下文组装
├── build.gradle          # 全仓 Java、Spring Boot 和测试约定
└── settings.gradle       # 微服务模块清单与仓库策略
```

## 核心调用步骤

在线 Agent 调用链与知识库管理调用链保持分离：

1. 客户端请求进入 `agent-service`，由它管理会话、调用模型并执行 Agent 主循环。
2. `agent-service` 直接远程调用 `rag-service` 获取上下文，不经过 `rag-manager`。
3. `agent-service` 通过 MCP 协议调用 `mcp-server` 暴露的工具和资源。
4. 管理页面请求进入 `rag-manager`，再由它远程调用 `rag-service` 完成知识库管理操作。

四个可运行模块之间不建立 Java 工程依赖。这样做是为了保持真实的进程边界，服务之间通过 HTTP、MCP
或事件格式约定通信，并可以分别拥有自己的数据和发布周期。

## 最小 Harness 闭环

`agent-service` 当前已经实现首个可运行闭环：

```text
conversationId + previousAssistantMessageId + 当前消息
  -> MySQL 事务创建 USER、ASSISTANT 和 agent_task
  -> Redis 会话缓存或 MySQL 组装历史上下文
  -> ChatModel.call() 返回一轮完整模型响应
  -> tool_calls
  -> Harness 从本次任务的 MCP 工具列表中定位并执行工具
  -> ToolResponseMessage 把工具结果返回给模型
  -> while 循环进入下一轮 ChatModel.call()
  -> SSE 最终完成事件
```

`agent-service` 内部按照传统 Java 分层组织，建议按以下顺序阅读：

```text
com.aiagent.agent
├── controller      # HTTP 接口和统一异常处理
├── dto             # 请求与响应对象
├── service         # Agent 主循环，核心阅读入口
├── client          # ChatModel 和 MCP 外部调用
├── model           # 单次执行上下文和内部结果
├── config          # Agent 业务配置和独立提示词配置
└── exception       # 统一业务异常与错误码
```

会话入口是 `TaskLifecycleService.submitTask()`，模型闭环入口是 `AgentLoopService.executeTask()`。MyBatis 阻塞调用统一在专用
线程池执行，不占用 WebFlux 事件线程。

Reactor 链的阅读方法、操作符翻译和当前 Agent 主链图，见
[`docs/Reactor代码阅读说明.md`](docs/Reactor代码阅读说明.md)。

配置按照职责分开管理：

- `app.tool-call` 保存任务总调用次数、单次模型响应调用次数、重复调用次数和重试参数。
- `app.task` 保存任务事件保留时间、心跳超时时间、心跳间隔和失联任务检查间隔。
- `app.conversation` 保存会话缓存、摘要、最近消息和已删除会话的保留参数。
- `agent-prompt.yml` 独立保存知识答疑和问题排查两套系统提示词，`AgentPromptProperties` 使用 `app.prompt` 前缀完成映射；
  Agent 每次创建任务时读取配置中心下发的当前值，支持灰度、回滚和热更新。
- `application.yml` 保存模型连接、MCP 连接、请求超时和服务端口等基础设施配置。

核心执行步骤如下：

1. 后端校验租户、用户、重复请求标识和上一条助手消息，再在事务中创建任务及消息占位。
2. Harness 注入本次任务使用的系统提示词、摘要、最近成功消息和当前用户消息，并读取 MCP 工具列表。
3. 模型输出文本增量或 `tool_calls`；Harness 执行工具并把脱敏结果返回给模型。
4. USER、ASSISTANT、SYSTEM、工具执行记录、任务结果和事件先写入 MySQL；事件按任务内顺序异步投递 Redis Stream。
5. 失败或取消的部分回答会被保留，但不进入后续上下文；服务实例失联后任务会被标记为失败，工具不会自动再次执行。

## 会话历史与缓存

MySQL 业务表由公司数据库平台发布 DDL，完整建表语句维护在
`app/agent-service/src/main/resources/db/agent-service-schema.sql`，包括：`conversation`、
`conversation_message`、`agent_task`、`tool_execution`、`conversation_summary`、
`possible_reason`、`evidence`、`reason_evidence_relation`、`agent_event`。应用启动不负责创建或变更数据库表。
已有环境发布本次任务交互改造前，需先执行 `app/agent-service/src/main/resources/db/agent-service-v11-task-request-hash.sql`；
新环境使用完整建表语句即可。旧任务没有完整提交参数指纹，重复提交同一旧幂等键会明确拒绝，不会猜测并返回可能不对应的答案。

这里的“长期”表示会话完整历史会长期保存，并不等同于用户画像或跨会话偏好记录；后者需要单独建模。

Redis 使用同一 Cluster 数据分区保存每个会话的缓存：

```text
aiagent:conversation:{tenant_id:user_id:conversation_id}:messages  -> List
aiagent:conversation:{tenant_id:user_id:conversation_id}:metadata  -> Hash
aiagent:conversation:{tenant_id:user_id:conversation_id}:task-lock -> String
```

消息通过 `RPUSH` 增量追加；Hash 保存 `user_message_count`、`summary`、`tool_summary`、
`last_summarized_sequence` 和 `last_updated`。
Lua 脚本原子更新消息、轮次及两个 Key 的七天 TTL。缓存缺失或损坏时从 MySQL 自动重新生成。

`mcp-server` 使用无状态 Streamable HTTP 地址 `http://localhost:8081/api/mcp`。服务端不保存 MCP 会话状态，
每个请求都可以由任意服务实例独立处理，适合多实例部署和水平扩展。服务端配置如下：

```yaml
spring:
  ai:
    mcp:
      server:
        protocol: STATELESS
        stateless:
          mcp-endpoint: /api/mcp
```

连接采用延迟初始化：`agent-service` 可以先启动，第一次 Agent 请求才连接 MCP。流开始后的依赖异常通过
`task_failed` SSE 事件返回，不会将底层异常堆栈暴露给调用方。

MCP 工具列表由 `agent-service` 使用 Caffeine 本地注册表缓存。每个 Agent 任务优先读取本地快照，
快照缺失、超过最大陈旧时间或发生 Schema 拒绝时再重新拉取；无状态模式不依赖服务端会话。

后续优化项：多实例部署时，各实例拥有独立的本地工具注册表，短时间内可能存在工具列表不完全一致；
可通过 Redis Pub/Sub 广播工具列表失效通知，让各实例及时失效本地缓存并重新拉取。

## 构建与运行

先确认终端使用 JDK 17：

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 17)
./gradlew clean test
```

生产启动前由配置中心下发完整的 `application.yml`，其中必须明确设置百炼 API Key、MySQL、Redis、MCP
地址及所有 `app` 业务配置。RAG 的本地开发章节单独使用环境变量注入硅基流动 API Key，避免密钥进入仓库。

百炼配置位于 `spring.ai.openai` 下，是因为 Spring AI 2.0 使用 OpenAI 兼容适配器发送请求；实际 Base URL
和模型均指向阿里云百炼，不会请求 OpenAI 服务。

分别启动四个应用：

```bash
./gradlew :app:agent-service:bootRun
./gradlew :app:mcp-server:bootRun
./gradlew :app:rag-manager:bootRun
./gradlew :app:rag-service:bootRun
```

`agent-service` 启动后，浏览器打开 `http://localhost:8000` 即可使用排障工作台。先创建会话：

```bash
curl --request POST http://localhost:8000/api/v1/conversations \
  --header 'Content-Type: application/json' \
  --data '{}'
```

前端使用返回的会话 ID 创建后台任务，请求中不上传历史消息；同一次提交重试必须复用
`Idempotency-Key`：

```bash
curl --request POST http://localhost:8000/api/v1/conversations/{conversationId}/tasks/submit \
  --header 'Content-Type: application/json' \
  --header 'Idempotency-Key: 84eeb586-d874-47e8-9c8a-37d8e18a9217' \
  --data '{"content":"检查 order-service 当前状态并说明异常原因","previousAssistantMessageId":null}'
```

响应中的 `taskId` 用于独立订阅事件：

```bash
curl --no-buffer http://localhost:8000/api/v1/tasks/{taskId}/events \
  --header 'Accept: text/event-stream'
```

断线后重连时携带最后处理成功的事件 ID，后端从 Redis Stream 的下一条事件继续读取。
Redis 不可用时后台任务继续执行，事件留在数据库等待有序补发；事件连接定期核对数据库终态。
页面通过 `GET /api/v1/tasks/{taskId}/status` 轻量核对终态，结束后才读取时间线和完整消息。
任务已经结束时，事件接口返回数据库终态；完整回答仍可通过会话消息接口读取。
如果创建请求的响应丢失，客户端用同一请求体和同一 `Idempotency-Key` 重试提交；
服务端在会话事务内核对参数并返回原任务标识，不会重复触发模型和工具。

事件接口按照真实执行顺序持续返回 SSE。以下示例省略了部分文本增量：

```text
event: task_started
data: {"type":"TASK_STARTED","taskId":"...","conversationId":"...","userMessageId":1,"assistantMessageId":2}

event: content_delta
data: {"type":"CONTENT_DELTA","taskId":"c8da65b5-67a8-4e2a-b0ac-fbc2e6e868cb","content":"正在检查"}

event: task_completed
data: {"type":"TASK_COMPLETED","taskId":"c8da65b5-67a8-4e2a-b0ac-fbc2e6e868cb","answer":"服务状态正常。","modelRequestCount":2,"toolExecutions":[]}
```

生产环境必须由可信网关注入 `X-Tenant-Id` 和 `X-User-Id`，并在配置中心关闭本地默认身份。本地环境如需
默认身份，也必须由对应环境的配置中心显式开启。

## 本地 RAG 检索开发

本地 RAG 使用 Docker 单节点 Elasticsearch，仅用于开发和测试。Elastic 官方也明确说明本地快速启动配置
不适合生产环境。

```bash
docker compose up -d elasticsearch
export SILICON_FLOW_API_KEY='替换为你自己的硅基流动 API Key'
./gradlew :app:rag-service:bootRun
```

API Key 不写入仓库。RAG 服务默认使用以下模型和地址：

```text
Embedding：BAAI/bge-large-zh-v1.5
Reranker：BAAI/bge-reranker-v2-m3
Base URL：https://api.siliconflow.cn/v1
Elasticsearch：http://localhost:9200
```

ES Index Template 位于 `app/rag-service/src/main/resources/elasticsearch/rag-knowledge-chunk-template.json`。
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

检索接口会并行执行 ES BM25 和 Dense KNN，经 RRF 合并后调用硅基流动 Reranker：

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
```

默认端口如下：

| 应用 | 端口 | 健康检查 |
| --- | ---: | --- |
| agent-service | 8000 | `http://localhost:8000/actuator/health` |
| mcp-server | 8101 | `http://localhost:8101/actuator/health` |
| rag-manager | 8200 | `http://localhost:8200/actuator/health` |
| rag-service | 8201 | `http://localhost:8201/actuator/health` |

## 服务数据边界

- `agent-service` 负责会话、消息、后台任务和 Agent 执行状态。
- `mcp-server` 负责工具注册、工具配置以及工具执行相关数据。
- `rag-service` 负责知识库、文档、切片、向量索引和检索配置，并完整保存 RAG 业务数据。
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
