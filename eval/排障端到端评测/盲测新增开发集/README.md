# 盲测新增开发集

本目录新增 6 个排障 Case，原有 `cases.json`、入口开发集和既有 suite 均不改动。

## 角色边界

1. 场景维护角色只维护 `公开事实包.json` 和 `私有判定.json`，掌握完整证据但不直接编写题面。
2. 盲出题角色只读取 `公开事实包.json`，产出 `公开题面.json`，不能读取私有根因、工具和证据关键词。
3. 评测执行角色读取 `manifest.json`，在内存中合并两侧文件后运行规则评分。
4. 泄露审查在合并前检查公开题面是否直接包含私有根因或证据短语；命中即拒绝执行。

公开题面使用无语义 Case ID，不能从编号、文件名或 suite 名称反推出根因。`used_fact_ids` 用于回溯题面中的事实来源，不参与 Agent 评分。

## 执行

```bash
./gradlew :eval:排障端到端评测:run --args="--suite blind_development --skip-judge"
```

`manifest.json` 是执行入口；`公开题面.json` 不包含 `expected_*`、`required_*` 和 `judge_rubric` 等私有判定字段。
