# open.bangumi.operation-job

## 入口卡

- app_id：`open.bangumi.operation-job`
- 服务名：运营定时任务服务
- 入口属性：部分
- 负责范围：运营位定时上下架：OperationScheduler#timedOnline 每分钟检查 toperationitem 大卡类型的上线时间，到期自动上架，并记录用户行为日志、运营位定时上下架：timedOnlineCommon / timedOfflineCommon 处理非大卡类型的自动上下架，固定位上架时自动顶掉同 position 的旧条目、动画上下架调度：AnimateService#updateOnline/updateOffline 处理运营动画的定时展示与隐藏、业务活动状态刷新：ActivityScheduler 每 60 秒刷新 BusinessActivity 的在线状态
- 业务范围：运营位定时上下架：OperationScheduler#timedOnline 每分钟检查 toperationitem 大卡类型的上线时间，到期自动上架，并记录用户行为日志、运营位定时上下架：timedOnlineCommon / timedOfflineCommon 处理非大卡类型的自动上下架，固定位上架时自动顶掉同 position 的旧条目、动画上下架调度：AnimateService#updateOnline/updateOffline 处理运营动画的定时展示与隐藏、业务活动状态刷新：ActivityScheduler 每 60 秒刷新 BusinessActivity 的在线状态、AB 实验 CTR 统计：AbtestTask 启动时订阅 Databus Topic PgcOperationCTR-T，消费点击事件并按日期聚合写入 Redis
- 常见关键词：运营位定时上下架：OperationScheduler#timedOnline 每分钟检查 toperationitem 大卡类型的上线时间，到期自动上架，并记录用户行为日志、运营位定时上下架：timedOnlineCommon / timedOfflineCommon 处理非大卡类型的自动上下架，固定位上架时自动顶掉同 position 的旧条目、动画上下架调度：AnimateService#updateOnline/updateOffline 处理运营动画的定时展示与隐藏、业务活动状态刷新：ActivityScheduler 每 60 秒刷新 BusinessActivity 的在线状态、AB 实验 CTR 统计：AbtestTask 启动时订阅 Databus Topic PgcOperationCTR-T，消费点击事件并按日期聚合写入 Redis
- 常见标识：`app_id`、`HTTP`、`gRPC`、`Topic`
- 首查判断：用户描述命中 运营定时任务服务 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

运营定时任务服务，负责 OGV 运营位（OperationItem/大卡）、运营动画（Animate）、业务活动（BusinessActivity）的定时上下架调度，以及通过订阅 Databus 消费运营位点击事件（AB 实验 CTR 统计）并写入 Redis。应用无独立 HTTP 接口，由 Spring Scheduling 框架驱动。

#### 核心职责

1. **运营位定时上下架（大卡）**：`OperationScheduler#timedOnline` 每分钟检查 `t_operation_item` 大卡（HOT_CARD）类型的上线时间，到期自动上架，并记录用户行为日志。
2. **运营位定时上下架（通用）**：`timedOnlineCommon` / `timedOfflineCommon` 处理非大卡类型（Banner、固定位、沉浸式 Banner、新 Feed 等）的自动上下架，固定位上架时自动顶掉同 position 的旧条目。
3. **动画上下架调度**：`AnimateService#updateOnline/updateOffline` 处理运营动画的定时展示与隐藏。
4. **业务活动状态刷新**：`ActivityScheduler` 每 60 秒刷新 `BusinessActivity` 的在线状态。
5. **AB 实验 CTR 统计**：`AbtestTask` 启动时订阅 Databus Topic `PgcOperationCTR-T`，消费点击事件并按日期聚合写入 Redis（7 天过期）。

### 对外接口

#### HTTP Controller

无 HTTP Controller，为纯定时任务应用。

#### gRPC Service

无对外 gRPC 服务。

### 核心直接下游

#### 依赖关系

#### 下游 RPC

无 RPC 调用。

#### Databus 订阅/发布

| Topic | Group | 方向 | 用途 |
|---|---|---|---|
| `PgcOperationCTR-T` | `PgcOperationCTR-OpenBangumi-S` | 订阅 | 消费运营位点击事件，统计 AB 实验 CTR |
| `LogAudit-T` | `LogAudit-MainSearch-P` | 发布 | 记录运营位上下架用户行为日志 |

#### 数据存储

| 类型 | 标识 | 说明 |
|---|---|---|
| MySQL | `10.150.19.29:3308/pgc_operation`（cluster: fat-db） | 运营位、动画、活动数据库（`operation` 数据源） |
| MySQL | `10.150.19.29:3308/bili2_platform`（cluster: season_dbs） | 番剧平台库，读取 Section 信息（`bangumi` 数据源） |
| Redis | `10.150.19.29:6886,10.150.19.29:6896`（cluster: test） | AB 实验 CTR 计数缓存（`operation` Redis） |

### 关键代码路径

```
app/operation/job/src/main/java/pleiades/business/job/operation/
├── scheduler/
│   ├── OperationScheduler.java       # 运营位定时上下架（大卡 + 通用 + 动画）
│   └── ActivityScheduler.java        # 业务活动状态刷新
├── task/
│   └── AbtestTask.java               # Databus 消费，AB 实验 CTR 统计写 Redis
├── module/
│   ├── operation/service/OperationService.java   # 上下架核心逻辑
│   ├── animate/service/AnimateService.java        # 动画上下架
│   ├── activity/service/BusinessActivityService.java
│   └── log/service/UserActionService.java        # 用户行为日志上报
├── config/
│   ├── DatabusConfig.java            # Databus Sub/Pub Bean 配置
│   ├── OperationDataSourceConfig.java
│   └── BangumiDataSourceConfig.java
└── Application.java
```

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
