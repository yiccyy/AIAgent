# 当前项目服务入口定位评测

本目录评估当前 Java 多模块项目中 `rag-service` 的服务入口检索能力。它复用真实入口卡、Embedding、混合召回和重排链路，不再依赖其他 Python 项目的 Agent 代码。

## 评测边界

当前项目可以直接、稳定地评估这一层：

```text
Case 用户问题
  -> rag-service /internal/v1/rag/service-entry/search
  -> 入口卡检索、重排、候选组装
  -> recommendedService + fallbackServices
  -> 与隐藏 target_entry_service 计算 Hit@1、Recall@K、MRR@K
```

原来的 `run_eval.py` 依赖 `app.agent_eval` 和 `EnterpriseAgent`，这些模块不在当前仓库中，因此不能继续作为当前项目的执行器。

当前 `agent-service` 的 SSE 事件只公开工具名、成功状态和最终回答，不公开 `find_service_entry` 的原始候选。如果直接调用 Agent 接口，最多能评估“是否调用入口工具”，不能诚实地计算入口候选 Top1。本目录先评估可观测且可复现的 `rag-service` 检索层；完整 Agent 层需要后续增加专用评测观测接口或脱敏工具结果导出。

## Case 字段

`cases.json` 中的 `target_entry_service` 是隐藏 Ground Truth，只供本地评分器使用，不会发给服务。

| 字段 | 当前项目中的用途 |
| --- | --- |
| `case_id` | Case 稳定标识 |
| `title` | 报告展示名称 |
| `split` | `development` 用于调试，`test` 用于冻结后的验收 |
| `mode` | 当前项目排查模式，固定为 `PROBLEM` |
| `user_input` | 用户原始问题，运行时映射为 `problemDescription` |
| `clues` | 可选补充线索，运行时原样传给 `clues` |
| `target_entry_service` | 业务确认的目标入口服务 |
| `ground_truth_source` | Ground Truth 来源说明 |

用户问题不得直接出现目标服务名。目标服务必须能在当前项目已经入库的服务入口卡中找到，并且先经过业务确认。

## 执行步骤

1. 启动 Elasticsearch 和 `rag-service`，并确认入口卡文档已经完成入库。
2. 执行 Case 静态校验：

   ```bash
   python3 eval/服务入口定位评测/validate_cases.py
   ```

3. 调用当前项目的真实入口检索接口：

   ```bash
   python3 eval/服务入口定位评测/run_eval.py
   ```

   默认使用：

   - 健康检查：`http://localhost:8201/actuator/health`
   - 评测接口：`http://localhost:8201/internal/v1/rag/service-entry/search`
   - 默认报告目录：系统临时目录下的 `aiagent-entry-eval/<时间>/`
   - 如需保存到项目目录，可通过 `--output-dir` 显式指定。

4. 如果服务地址或 Case 文件不同，显式传参：

   ```bash
   python3 eval/服务入口定位评测/run_eval.py \
     --case-file eval/服务入口定位评测/cases.json \
     --endpoint http://localhost:8201/internal/v1/rag/service-entry/search \
     --health-url http://localhost:8201/actuator/health
   ```

## 指标说明

- `entry_service_hit_at_1`：推荐入口是否等于目标服务。
- `entry_service_recall_at_3`：目标服务是否出现在推荐入口和前两个备用入口中。
- `entry_service_mrr_at_3`：目标服务在前三名中的倒数排名平均值。
- `no_result_count`：接口没有返回任何候选的数量。
- `error_count`：HTTP、超时或响应解析失败的数量；失败 Case 仍计入总数。
- `average_latency_ms`、`p95_latency_ms`：从评测器发起请求到收到响应的耗时。

依赖未启动时，评测器会输出基础设施报告并把能力指标记为 `N/A`，不会把环境故障计算成模型或检索能力得分。

## 数据集状态

当前 `cases.json` 包含 25 条业务确认的 `development` Case，覆盖播放页、离线权益、观影券、频道页推荐流和榜单起播五类问题。它们可以用于当前项目回归，但不能把 development 结果当成生产总体准确率。后续应在方案冻结后建立独立 `test` 集，并按 Case 家族去重统计。

最近一次真实回归报告：[`reports/20260903_115614/report.md`](reports/20260903_115614/report.md)。本次 25 条请求全部成功，Hit@1 为 80%，Recall@3 为 96%，MRR@3 为 86.67%；5 条 Top1 未命中中有 4 条进入 Top3。
