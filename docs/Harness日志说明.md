# Harness 日志说明

第一期使用现有 SLF4J / Logback 输出日志，由公司日志平台采集，不新增监控服务或日志数据库。
已有任务、工具执行状态和事件的 MySQL 持久化继续作为执行事实，日志用于检索与诊断。

通用方法耗时使用 `@HarnessObserved` 和 Spring 代理切面记录，业务方法不需要重复编写开始、结束和异常模板。
只有批次屏障、证据门禁和事务提交等切面无法推断的 Harness 语义保留显式事件；模型流使用响应式包装记录真实订阅耗时。

## 统一格式

日志消息以 `[HARNESS] ` 开头，后面为单行 JSON。时间、日志级别、应用实例和线程信息沿用现有日志格式。

```text
[HARNESS] {"schemaVersion":1,"event":"MODEL_ROUND_STARTED","taskId":"task-1","modelRequestNumber":2}
```

以上为格式示例，实际事件会包含下面约定的其他字段。

- 统一入口：`com.aiagent.agent.observability.HarnessLog`，业务代码不自行拼接 JSON。
- 正常节点使用 INFO；工具拒绝、失败、未知结果、批次中止等使用 WARN；系统异常使用 ERROR。
- 每次调用创建独立事件，显式传递关联编号，不依赖线程本地变量自动继承。
- 不按模型文本分片打印，不打印提示词、用户消息、工具参数、结果正文、密钥和异常消息。
- 只接收短字符串、整数、布尔值和枚举；字符串限制为 256 字符，复杂对象不会展开。
- 上述保护针对新增结构化事件；原有普通业务异常日志仍用于查看堆栈。

## 关联和字段

| 字段 | 含义 |
| --- | --- |
| `schemaVersion` | 日志结构版本，当前为 1 |
| `event` | 固定事件名称，供日志平台过滤和聚合 |
| `taskId` | 当前任务编号；线程池容量事件没有任务上下文时为 null |
| `conversationId` | 会话编号，仅任务创建、开始和结束等节点携带 |
| `modelRequestNumber` | 从 1 开始的模型轮次；`taskId + modelRequestNumber` 标识该轮工具批次 |
| `toolCallId` | 模型返回的工具调用编号；与任务、轮次一起关联，不能依赖完成顺序 |
| `toolName` | 工具名称，不含参数 |
| `durationMs` | 当前事件对应阶段的耗时，单位毫秒 |
| `queueWaitMs` | 工具提交到工作线程开始执行的等待时间，不含状态写入和工具调用 |
| `status` / `outcome` | 执行状态 / 业务结果，二者分别统计 |
| `errorCode` / `errorType` | 任务错误码 / 工具错误分类 |
| `exceptionType` | 异常类名，不包含异常正文 |
| `stopReason` | 执行系统明确提供的停止原因；缺失时结合状态和错误码判断 |

模型和批次耗时使用单调时钟。任务总耗时根据数据库开始时间计算，包含排队等阶段。
`firstTextMs=-1` 表示本轮没有文本，例如模型只返回工具调用；它不是推理 token 首次到达时间。

## 关键事件

| 事件 | 打印位置与含义 |
| --- | --- |
| `TASK_CREATED` | 新任务创建事务提交后，幂等请求复用旧任务不重复打印 |
| `TASK_STARTED` | 执行线程取得任务执行权后，携带实例和执行版本 |
| `CONTEXT_READY` | 上下文构建完成，记录模式和消息数量 |
| `CONTEXT_COMPACTED` | 请求超过预算且缩减成功，记录缩减前后估算 token |
| `CONTEXT_BUDGET_REJECTED` | 缩减后仍超出预算，本轮不能发起模型调用 |
| `MODEL_ROUND_STARTED` | Harness 开始消费本轮模型响应 |
| `MODEL_REQUEST` | 适配器准备好请求，记录模型、提供方、思考模式和估算输入 token |
| `MODEL_FIRST_TEXT` | 本次模型流收到首个非空文本块 |
| `MODEL_USAGE` | 模型流正常结束，只打印最后一份有效供应商累计用量 |
| `MODEL_STREAM_FINISHED` | 适配器流结束，`signal` 区分 `ON_COMPLETE` 和 `CANCEL` |
| `MODEL_STREAM_FAILED` | 适配器流异常，记录耗时、分片数和最近分片间隔 |
| `MODEL_ROUND_FINISHED` | Harness 已取得完整模型响应，记录工具调用数量 |
| `MODEL_ROUND_FAILED` | Harness 消费模型响应失败 |
| `THINKING_MODE_CHANGED` | 模型协议或结果校验触发思考模式升级 |
| `TOOL_BATCH_STARTED` | 开始规划本轮工具，记录工具数量和任务并发上限 |
| `TOOL_PENDING` | 本轮工具 PENDING 记录已写入，记录计划是否允许执行 |
| `TOOL_RUNNING` | 工作线程完成 RUNNING 状态写入，即将执行工具 |
| `TOOL_RESULT_COLLECTED` | 主循环收到单个工具结果，记录状态、错误类型、尝试数和耗时 |
| `TOOL_BATCH_FINISHED` | 整轮结果已汇聚并回填上下文，`resultsAppended=true` |
| `TOOL_BATCH_STOPPED` | 批次校验或执行异常退出，不能作为屏障完成的依据 |
| `THREAD_POOL_REJECTED` | 工具线程池拒绝提交，记录池名、活跃线程和队列大小 |
| `THREAD_POOL_QUEUE_EXPIRED` | 工具排队超时，记录实际等待和配置上限 |
| `TASK_CANCEL_REQUESTED` | 取消请求已记录；实际任务停止需要等待 `TASK_FINISHED` |
| `TASK_START_REJECTED` | 任务无法进入执行线程 |
| `TASK_EXECUTION_FAILED` | 任务运行发生异常，后续尝试保存失败终态 |
| `TASK_RESULT_SAVE_FAILED` | 任务失败终态保存失败，需要排查持久化故障 |
| `TASK_FINISHED` | 任务终态事务提交后，包含状态、业务结果、轮数、耗时和结束原因 |
| `TASK_RUN_FINISHED` / `TASK_RUN_FAILED` | 任务执行方法返回或抛出；这是执行线程方法终态，业务任务状态以 `TASK_FINISHED` 为准 |
| `MCP_TOOL_FINISHED` / `MCP_TOOL_FAILED` | MCP 工具方法总耗时；每次重试的细节使用 `MCP_TOOL_ATTEMPT` |
| `MCP_TOOL_DISCOVERY_*` / `MCP_TOOL_LIST_READ_*` | MCP 工具发现、客户端工具列表读取及其耗时和异常 |
| `MCP_TOOL_REGISTRY_REFRESHED` / `MCP_TOOL_REGISTRY_REFRESH_FAILED` | 后台工具注册表刷新结果 |

`TOOL_RESULT_COLLECTED` 的日志时间是汇聚时刻，不是工具实际完成时刻。
工具可能按原始顺序被等待；统计执行耗时应使用 `durationMs`，不能直接按日志时间差推算。
它记录的是模型可见结果，数据库最终状态应以工具生命周期记录为准。

任务失败、取消和失联收尾也使用 `TASK_FINISHED`，通过 `status` 区分。
`TASK_EXECUTION_FAILED` 表示执行异常，不保证终态已落库；事务回滚或重复收尾不会产生完成日志。

## 公司日志平台检索建议

1. 以 `[HARNESS] ` 筛选日志，将前缀后的内容解析为 JSON。
2. 按 `taskId` 查看一次任务，以 `modelRequestNumber` 分组查看模型和工具轮次。
3. 按 `toolCallId` 关联具体工具，不把提交、开始和结果汇聚顺序当作关联依据。
4. 对 `TASK_FINISHED.durationMs`、`MODEL_ROUND_FINISHED.durationMs` 和工具结果耗时做统计。
5. 汇总线程池拒绝、排队超时、任务结果保存失败，结合公司告警体系配置规则。

同一模型异常可能同时产生适配器和轮次异常事件，统计失败请求时只选择一层，避免重复计数。
正常模型流可能先触发下游完成，再触发适配器的结束回调；判断轮次和批次顺序应使用主循环事件。

## Token 和日志保留

- `estimatedInputTokens` 仅用于请求规模诊断，不作为真实费用。
- `MODEL_USAGE.usageSource=PROVIDER` 表示供应商返回的统计；取最后一份有效快照，不逐块累加。
- 正常结束但没有有效统计时，打印 `usageSource=UNAVAILABLE`，不把缺失值当作零。
- 异常或取消的模型流可能没有最终用量，不能假设没有消耗 token。
- 进程异常退出或采集链路故障可能缺失日志，不能通过“没有日志”认定工具没有执行。
- 日志保留、采集容量和权限由公司平台管理；当前代码不新增本地日志文件或保存周期配置。

## 验证

覆盖单行 JSON 和标量保护、最终用量不重复统计、工具关联、批次屏障顺序、
批次校验失败不误报完成，以及任务事务提交、回滚和重复终态的日志行为。
同时运行现有模型、上下文预算、工具生命周期和线程池相关测试，检查原有执行语义。
