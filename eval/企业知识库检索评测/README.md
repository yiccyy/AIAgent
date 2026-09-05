# 企业知识库检索评测

本评测将 Python 侧已审核的 20 条企业知识库 Case 迁移到 Java 项目，直接调用本地
`rag-service`，不复制 Python 侧服务文档，也不执行重复入库。

## 评测口径

- 文档 Recall@5：前 5 个 Chunk 按 `documentId` 去重后，是否覆盖 Case 标注的标准文档。
- Evidence Recall@5：前 5 个 Chunk 的 `headingPath` 是否覆盖 `grade=3` 的标准章节。
- 同时输出 Hit@1、平均延迟、延迟分位数和逐条失败信息。

## 执行步骤

1. 启动本地 `rag-service`，默认地址为 `http://localhost:8201`。
2. 确认服务已完成服务说明文档入库，知识库标识默认为 `service-description`。
3. 在项目根目录运行：

```bash
./gradlew :eval:企业知识库检索评测:run
```

报告默认写入 `eval/企业知识库检索评测/reports/<运行时间>/`，包含：

- `report.md`：Recall@5 摘要和口径说明；
- `report.json`：完整汇总、失败 Case 和逐条结果；
- `case_results.jsonl`：逐条机器可读结果。

## 常用参数

```bash
./gradlew :eval:企业知识库检索评测:run --args="--top-k 5 --timeout-seconds 90"
./gradlew :eval:企业知识库检索评测:run --args="--endpoint http://localhost:8201/internal/v1/rag/search"
./gradlew :eval:企业知识库检索评测:run --args="--request-delay-millis 1000"
```

评测器会先检查 `/actuator/health`。服务不可用时仍会生成基础设施报告，但不会产出能力
分数。
