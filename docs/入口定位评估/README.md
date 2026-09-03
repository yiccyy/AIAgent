# 入口定位评估 Case 说明

本目录保存 `findServiceEntry` 的入口定位评估 Case。当前 `cases-reviewed-synthetic-v0.1.jsonl`
属于 C 级合成共识集，只用于验证服务覆盖、检索排序和评估流程，禁止作为正式线上准确率的金标准。

## Case 构建流程

核心步骤：

1. 场景规划角色只读取服务说明文档，产出可观察事实和私有参考标签，不编写用户问题。
2. 用户表达角色只接收去除标签后的可观察事实和真实表达样例，禁止读取服务文档。
3. 两个独立标注角色只读取最终问题和服务说明文档，彼此不可见，也不能看到私有参考标签。
4. 汇总角色比较三方标签；答案不一致时转入争议集，禁止强行写入标准集。
5. 业务人员确认的真实 Case 单独进入金标准集，不与 C 级合成 Case 混合统计。

## 角色信息边界

| 角色 | 可以看到 | 禁止看到 |
| --- | --- | --- |
| 场景规划 | 服务文档 | 真实表达生成结果、独立标注结果 |
| 用户表达 | 去标签场景事实、真实表达样例 | 服务文档、appId、参考标签 |
| 独立标注 A/B | 最终问题、服务文档 | 参考标签、对方结论、RAG 输出 |
| 汇总 | 各角色最终结果 | 不参与重新生成问题或独立标注 |

## 数据使用约束

- `problemDescription` 必须保留生成角色的原始表达，不补空格、引号或书面化标点。
- 原句中的环境、mid、season 等信息不得再次拆入 `clues`，避免改变实际检索输入。
- `sourceType=reviewed-synthetic` 表示人工隔离流程生成的合成 Case。
- `evidenceLevel=C` 表示标签只有文档职责和多角色共识，没有真实事故证据。
- `evidenceLevel=B` 表示问题原文和正确入口已由业务人员确认，但暂未关联事故复盘等客观证据。
- `reviewStatus=ROLE_CONSENSUS` 表示场景参考标签和两个独立标注结果一致。
- `reviewStatus=BUSINESS_CONFIRMED` 表示正确入口已经过业务人员确认。
- 正式准确率只允许使用经过业务确认且具备真实证据的 A、B 级 Case。
- 同一问题的改写版本必须共享 `caseFamilyId`，统计时按 Case 家族计权。

## 执行评估

启动 Elasticsearch 和 `rag-service`、完成服务说明文档入库后执行：

```bash
node docs/入口定位评估/run-evaluation.mjs \
  docs/入口定位评估/cases-reviewed-synthetic-v0.1.jsonl \
  docs/入口定位评估/results-reviewed-synthetic-v0.1.json
```

业务确认集使用相同脚本独立执行：

```bash
node docs/入口定位评估/run-evaluation.mjs \
  docs/入口定位评估/cases-user-reference-confirmed-v0.1.jsonl \
  docs/入口定位评估/results-user-reference-confirmed-v0.1.json
```

评估脚本串行调用真实入口定位接口，并记录 Top3、Reranker 分数、正确服务排名、单条耗时及请求错误。
请求失败会计入总 Case 数，禁止通过忽略失败请求提高准确率。
