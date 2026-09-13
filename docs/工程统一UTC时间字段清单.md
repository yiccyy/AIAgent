# 工程统一 UTC 时间字段清单

> 本清单是 UTC 治理的实施基线。数据库现有 `DATETIME(6)` 暂按“字段值保存 UTC 的无时区数值”处理，
> 新增代码必须在 Java 与数据库边界明确转换，不能根据机器默认时区猜测。

## 绝对时间

| 表 | 字段 | Java 类型 | 语义 | 写入来源 |
| --- | --- | --- | --- | --- |
| conversation | created_at、updated_at、archived_at、deleted_at | `Instant` | 会话生命周期绝对时间 | 应用 UTC 时钟 |
| conversation_message | created_at、completed_at | `Instant` | 消息生命周期绝对时间 | 应用 UTC 时钟 |
| conversation_summary | created_at | `Instant` | 摘要创建绝对时间 | 应用 UTC 时钟 |
| conversation_event | created_at | `Instant` | 会话事件创建绝对时间 | 应用 UTC 时钟 |
| agent_task | started_at、completed_at、updated_at、execution_deadline_at、heartbeat_deadline_at | `Instant` | 任务生命周期和租约绝对时间 | 应用 UTC 时钟 |
| agent_event | created_at、publish_deadline_at、next_publish_at、published_at | `Instant` | 事件可靠发布绝对时间 | 应用 UTC 时钟 |
| tool_execution | created_at、started_at、completed_at、updated_at、result_expires_at | `Instant` | 工具执行生命周期绝对时间 | 应用 UTC 时钟 |
| problem | created_at、updated_at、closed_at | `Instant` | 问题生命周期绝对时间 | 应用 UTC 时钟 |
| possible_reason | created_at、updated_at | `Instant` | 可能原因生命周期绝对时间 | 应用 UTC 时钟 |
| problem_reference | created_at | `Instant` | 问题引用创建绝对时间 | 应用 UTC 时钟 |
| problem_target | created_at、updated_at | `Instant` | 问题目标生命周期绝对时间 | 应用 UTC 时钟 |
| reason_evidence_relation | created_at、updated_at | `Instant` | 证据关系生命周期绝对时间 | 应用 UTC 时钟 |
| answer_claim | created_at | `Instant` | 最终断言创建绝对时间 | 应用 UTC 时钟 |

## 业务日历时间

| 表 | 字段 | Java 类型 | 语义 | 时区来源 |
| --- | --- | --- | --- | --- |
| agent_task | query_start_at、query_end_at | `LocalDateTime` | 用户查询的业务起止时间 | `query_timezone` |
| tool_execution | query_start_at、query_end_at | `LocalDateTime` | 工具查询的业务起止时间 | `query_timezone` |
| problem | event_start_at、event_end_at | `LocalDateTime` | 故障发生时间范围 | `problem.timezone` |
| evidence | query_start_at、query_end_at | `LocalDateTime` | 证据对应的查询范围 | 问题或任务时区 |
| evidence | data_start_time、data_end_time | `LocalDateTime` | 外部数据源原始业务时间 | 外部数据源约定 |

## 时长

`elapsedMillis`、`thinkingElapsedMillis`、工具 `durationMs` 均为时长，不参与时区转换。

## 历史数据处理边界

本次代码改造不直接转换历史数据。迁移前必须根据部署配置、写入路径和样本确认每张表的实际时区，
再生成单独的审计、转换和回滚记录。无法确认来源的数据进入人工处理清单，不得静默加减八小时。
