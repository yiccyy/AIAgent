# AIAgent

AIAgent 是一个采用 Gradle 多模块大仓模式的 Java Agent 微服务项目骨架。每个叶子模块都是独立的 Spring Boot
应用，可以分别构建、测试、发布和扩缩容。当前只建立服务边界、启动入口和健康检查，不提前绑定具体模型、
数据库、向量库或消息中间件。

## 技术基线

- JDK 17
- Gradle 8.14 Wrapper
- Spring Boot 4.1.0
- Spring AI 2.0.0
- JUnit 5

## 依赖边界

- 所有微服务共享 Spring Boot、Spring AI BOM、Actuator、Validation 和测试基础依赖。
- `agent-service` 使用 WebFlux、模型无关的 ChatClient API 和 MCP WebFlux Client。
- `mcp-server` 使用 Spring AI MCP Server WebFlux Starter，并采用 Streamable-HTTP 协议。
- `rag-manager` 使用 WebMVC，不依赖 Agent 或 RAG 的实现代码。
- `rag-service` 使用 WebMVC 和模型无关的 Spring AI RAG 编排 API。

模型供应商、向量数据库和业务数据库的 Starter 暂不引入。这样做是为了避免服务在缺少密钥或数据库连接时启动失败，
等完成具体选型后再由对应微服务独立添加。

## 目录结构

```text
AIAgent/
├── app/
│   ├── agent-service/    # 会话、模型调用、计划执行与工具编排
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
或事件契约通信，并可以分别拥有自己的数据和发布周期。

## 构建与运行

先确认终端使用 JDK 17：

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 17)
./gradlew clean test
```

分别启动四个应用：

```bash
./gradlew :app:agent-service:bootRun
./gradlew :app:mcp-server:bootRun
./gradlew :app:rag-manager:bootRun
./gradlew :app:rag-service:bootRun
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

- `agent-service` 负责会话、消息、运行记录和 Agent 状态。
- `mcp-server` 负责工具注册、工具配置以及工具执行相关数据。
- `rag-service` 负责知识库、文档、切片、向量索引和检索配置，是 RAG 数据的唯一事实来源。
- `rag-manager` 不能直接访问 `rag-service` 的数据库；它通过远程接口完成知识库管理。

服务可以拥有自己的数据库，但不能跨服务直接读写其他服务的数据。无状态服务不需要为了形式上的独立而强制建库。

## 后续演进建议

只有出现稳定且被至少两个领域复用的代码时，再增加 `shared/shared-kernel`。不要先建立泛化的 `common`，
否则领域对象、异常和工具类容易无边界地堆积。

RAG 内部先在 `rag-service` 中按 ingestion、retrieval、rerank 等包隔离。只有扩缩容、数据一致性或团队归属
明显不同，再将它们升级为独立微服务。
