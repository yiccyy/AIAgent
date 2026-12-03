# 排障端到端评测

本目录只放排障评测用例、评测套件和评测代码，不放 MCP 工具实现，也不放 Mock 数据。

## 目录职责

- `cases.json`：Python 排障评测通用 Case。
- `入口服务端到端开发集.json`：入口服务端到端开发 Case。
- `suites.json`：评测套件与 Case 的关系。
- `src/main/java`：Java 侧端到端执行器、Ground Truth 加载器、规则评分器和报告生成器。
- `src/test/java`：Java 侧资源契约、工具映射和评分门禁测试。
- `app/mcp-server/src/main/resources/mock`：Mock 数据，由 MCP 服务运行时加载。
- `app/mcp-server/src/main/java`：MCP 工具和服务实现。

## 执行方式

```bash
# 先启动 MCP 和 Agent 服务，再执行一条低成本 smoke
./gradlew :eval:排障端到端评测:run --args="--suite smoke --limit 1"

# 全量执行 36 个真实 Case
./gradlew :eval:排障端到端评测:run --args="--suite full"
```

代码阅读闭环可以独立执行，便于验证日志证据不足后是否继续检查运行版本和对应代码：

```bash
./gradlew :eval:排障端到端评测:run --args="--suite code_read_smoke --skip-judge"
```

Agent 服务启动时必须打开本地评测追踪接口：

```bash
./gradlew :app:agent-service:bootRun --args='--app.evaluation.enabled=true'
```

每条 Case 的判定规则与 Python 评测保持一致：

1. 按 `case_type` 选择检查项，使用 Ground Truth 中的根因、工具、证据、追问、边界和行为要求。
2. 各检查项按权重计算规则分；规则分必须达到 `0.8`。
3. `required_tools`、实时证据、根因关键词、根因证据绑定、追问、禁用行为和协议泄漏属于硬门禁，任一失败都不通过。
4. 工具名按 Java 实际注册名判断，例如 `find_service_entry` 映射为 `findServiceEntry`，内部工具映射为 `recordPossibleReason`、`updatePossibleReasonStatus` 和 `recordFinalReason`。
5. 输出目录包含 `report.json`、`report.md` 和失败 Case 详情；基础设施或执行失败不计入 Agent 通过率。

默认会复用 Agent 已配置的模型执行语义 Judge，并把结果写入报告；`--skip-judge` 可只运行确定性规则评分。
Judge 只是语义补充，调用失败不会覆盖规则评分，也不会改变硬门禁结论。

## 本地报告阅读方式

每次运行会在 `reports/调试记录/<批次>/` 保存不可覆盖的批次报告，并在 `reports/` 更新两个固定入口：

- `README.md`：本次运行的总览和待处理失败清单，日常只看这个文件。
- `问题跟踪.md`：按 Case 汇总最新结论、第一处可确认偏差、问题归属和处理状态。

失败 Case 详情位于批次目录的 `cases/` 下，固定按“结论 → 第一处偏差 → 程序判定依据 → 失败维度”阅读。
报告中的问题归属是程序依据执行状态和规则结果生成的确定性分类；轨迹无法证明的内部原因不会被猜测，统一标记为待归因。
批次运行产物默认写入 `.gitignore`，避免本地日志和业务数据进入代码仓库；报告生成逻辑、Case 和本说明纳入版本管理。

## 问题排查 TTFT 回归参考

现有 Case 可以复用为 TTFT 链路覆盖，但不用少量评测样本直接计算生产 P95：

- `E2E-DEV-GOLD-PAYWALL-TIMEOUT`：覆盖模型、工具和最终结论的完整排查链路。
- `E2E-DEV-PARTIAL-MISSING-TRACE`：覆盖查无证据后的非闲聊回答。
- `E2E-DEV-CLARIFY-PLAYBACK`：覆盖信息不足、不调用工具的排查追问。
- `E2E-DEV-COLLAB-CLIENT-REPORT`：覆盖需要跨团队协作的排查回答。

上述 Case 已组成 `ttft_reference` 套件，可在 Agent 和 MCP 服务启动后执行：

```bash
./gradlew :eval:排障端到端评测:run --args="--suite ttft_reference --skip-judge"
```

当前 `AgentEvalHttpClient` 会逐条读取 SSE，并以请求发起到首个非空 `CONTENT_DELTA` 的耗时统计 TTFT。
批次报告同时展示 TTFT、端到端耗时、输入/输出 Token、模型调用、工具调用、失败和工具耗时；
P95 使用最近秩，直接取真实样本，不做插值。生产长期趋势仍以 Prometheus 直方图为准。

模型用量按任务和模型轮次写入 `model_call_usage`。已有数据库首次使用前执行：

```bash
mysql aiagent < app/agent-service/src/main/resources/db/agent-service-v9-model-usage.sql
```

供应商没有返回用量或模型调用失败时，报告会增加“用量缺失”计数，不会把估算值当成计费 Token。
现有评测集没有普通闲聊 Case，闲聊排除由 Agent 服务的确定性单元测试覆盖。

## 盲出题新增集

新增的 `blind_development` 不修改原有 `cases.json`，采用三层角色边界：

1. 场景维护角色维护公开事实和私有判定，掌握完整证据。
2. 盲出题角色只读取 `盲测新增开发集/公开事实包.json`，产出用户题面，不接触根因和评分答案。
3. 执行角色通过 `manifest.json` 在内存合并公开题面与私有判定；加载器会检查题面是否复制根因或证据关键词。

新增集的题面、判定和执行入口分别位于 `盲测新增开发集/公开题面.json`、
`盲测新增开发集/私有判定.json` 和 `盲测新增开发集/manifest.json`。运行方式：

```bash
./gradlew :eval:排障端到端评测:run --args="--suite blind_development --skip-judge"
```

Case ID 使用无语义随机编号，避免从编号、文件名和套件名反推答案；整套运行前建议先使用 `--limit 1` 做链路验证。
