# 系统压测准备包

当前阶段已补齐数据、功能验收、独立运行环境和安全施压/回收器。**默认仍不执行压测；只有显式传入 `--execute` 才会提交任务。**
当前状态与证据以 [准备验收](../docs/压测/准备验收.md) 和 [验收记录](../docs/压测/准备验收记录.json) 为准。
需要换窗口完成环境联调时，使用 [运行环境接手任务](../docs/压测/运行环境接手任务.md)。

## 当前产物

| 内容 | 路径与边界 |
| --- | --- |
| 已有高密度日志 | `.local/loadtest/indexed-logs-v1/logs`，600,034 行；原 SQLite 600,000 行只读复用，另补当前场景 34 行 |
| 知识入库材料 | `.local/loadtest/knowledge-v1/`，48 份原文、820 个真实分块；尚未调用 Embedding 或写入 ES |
| 当前源码数据快照 | `.local/loadtest/prepared-v9/`，当前源码校验通过；仅作为压测输入快照，不代表服务已绑定该数据 |
| 隔离运行配置 | `.local/loadtest/infra-v1/compose.json` 和私有 `runtime-env.json`；独立端口、项目和卷，静态校验通过，尚未成功启动 |
| 最新源码与边界数据摘要 | `.local/loadtest/prepared-v9/manifest.json`；已使用 `validate --check-source` 检查当前工作区 |

`.local` 产物不提交到 Git。源码变化后新建批次，不覆盖历史证据。
准备启动器的 1 GiB JVM 堆和 ES 512 MiB 堆仅供功能联调，**没有配置或验证 8C16G 容器资源限制**。
8C16G 容量必须以后按实际容器配额验证，不能用本次功能测试线性推算。

## 准备工具

- `export_existing_logs.py`：原 SQLite 只读导出；`java/.../PrepareMockLogDatabase.java`：导入独立 H2 副本并验证索引、Trace 和当前代码场景。
- `run_java_checks.py`：使用当前源码及本机精确运行依赖执行离线编译和 JUnit；不等同正式 Gradle 构建。
- `rag-java/.../PrepareKnowledgeData.java`：使用实际分块器生成原文入库请求、分块和摘要，不调用模型。
- `bridge-java/.../VerifyAgentMcpConnection.java`：实际 Agent 客户端及注册 MCP 处理器的进程内连接验证；传输和权限后端显式替身。
- `package_prepared_service.py`：当前源码类和资源派生 Boot 产物，并记录源码/JAR 摘要；不证明服务已经监听。
- `prepare_runtime_infra.py`：生成隔离 MySQL、Redis、ES 配置；不启动服务，不打印生成的凭据。
- `run_prepared_service.py`：以前台方式启动指定产物，只使用独立数据源和新端口，不接管原有进程。
- `prepare_knowledge_runtime.py`：向显式隔离 RAG 串行补入缺失知识，回读正文和分块；已有内容冲突时拒绝覆盖。成功也不等同向量/检索或整体就绪。
- `check_runtime_ready.py`：只读健康、知识元数据和 MCP 发现探测；不会提交 Agent 任务，也不会将探测通过写成整体就绪。
- `run_loadtest.py`：安全施压与结果回收器；默认只做 preflight，显式 `--execute` 后才提交任务，输出任务 JSONL 和组级 P50/P95/P99。
- `verify_mcp_ready.py`：启动并关闭自己的临时 MCP，串行验证实际 HTTP 工具链；当前窗口 Java 监听被拒绝，恢复后重试证据见 `http-verification-v2`。

运行全部准备脚本测试：

```bash
python3 -m unittest discover -s loadtest -p 'test_*.py' -v
```

## 边界数据生成与校验

输出目录必须不存在；重复执行使用新批次名：

```bash
python3 loadtest/prepare_data.py prepare --output .local/loadtest/prepared-NEW_BATCH
python3 loadtest/prepare_data.py validate --data .local/loadtest/prepared-NEW_BATCH --check-source
```

默认 9 条基础任务输入。另生成 64 条独立 Trace、1,536 行新增日志、64 个各 512 行的代码文件，
以及 4 KiB、64 KiB、256 KiB、960 KiB、1 MiB、1 MiB+1 字节的工具业务信封。
合成数据不能计入真实用户量、线上事故数、知识质量或排障成功率。
边界包 Trace 没有写入高密度 H2 库，因此 `workloads.json` 的 `include_generated_traces=false`，避免任务查询不存在的 Trace。
只有显式装入边界数据源，才能打开这组输入。

`manifest.json` 同时绑定应用源码、共享观测代码、Gradle 文件、准备工具和基础配置摘要。
源文件新增、删除或内容变化都会拒绝旧批次；离线校验不证明运行环境已加载。业务信封大小不等于最终 MCP HTTP 响应大小，后者还含协议包装和转义。

## 独立边界数据 JAR

以下仅用于模板扫描/代码回读边界场景；600,034 行主日志库继续使用独立 H2 索引，不能把两者混为同一数据源。

```bash
./gradlew :app:mcp-server:bootJar
python3 loadtest/prepare_data.py package-mcp \
  --data .local/loadtest/prepared-NEW_BATCH \
  --source-jar app/mcp-server/build/libs/mcp-server-0.1.0-SNAPSHOT.jar \
  --target-jar .local/loadtest/mcp-server-boundary-NEW_BATCH.jar
```

打包器拒绝覆盖、重复 ZIP 条目和已签名 JAR；只替换两份 Mock 清单、增加代码资源，逐条验证非 Mock 条目保持相同。
启动后仍需通过实际 HTTP 查询 `loadtest-code-000000`、搜索 `LOADTEST_SEARCH_COMMON`，证明加载了该版本。
模板扫描开销不能归因于生产日志平台；H2 索引容量也不能冒充生产日志平台容量。

`workloads.json` 的配比、并发阶梯和 `dependency_profiles.json` 的注入规格仍属方案草稿。
施压器当前走真实 HTTP/SSE；模型回放与依赖故障注入仍是独立实验能力，不混入默认真实链路。任何执行批次必须使用新的空输出目录，避免覆盖证据。

## 施压器 preflight 与执行

只检查数据快照、8C/16G 基准和参数，不提交任务：

```bash
python3 loadtest/run_loadtest.py --output .local/loadtest/run-NEW/preflight
```

确认执行窗口后才显式施压；`--limit` 可先做小批次校准，结果写入 `tasks.jsonl` 和 `summary.json`：

```bash
python3 loadtest/run_loadtest.py --concurrency 1 --limit 1 \
  --output .local/loadtest/run-NEW/smoke --execute
```

工具不会自动重试提交，不会把客户端超时当作成功；任务终态和 `/status` 不一致会记为失败。
