# open.bangumi.follow-job

## 入口卡

- app_id：`open.bangumi.follow-job`
- 服务名：番剧/OGV 关注关系批处理服务
- 入口属性：部分
- 负责范围：消费 PgcFollowBinlog、PgcFollowSeasonBinlog、PgcMediaFollowBinlog 三路 Databus binlog，同步关注状态变更、消费 ExportFollowPushV2 topic，执行关注数据导出任务，支持状态机控制、通过 Excel 文件批量导入用户追番数据，写入 Redisson Set 后驱动导入任务、驱动常驻追番提醒：从 Berserker 数据平台拉取目标用户，通过天马 V2 发送卡片推送
- 业务范围：消费 PgcFollowBinlog、PgcFollowSeasonBinlog、PgcMediaFollowBinlog 三路 Databus binlog，同步关注状态变更、消费 ExportFollowPushV2 topic，执行关注数据导出任务，支持状态机控制、通过 Excel 文件批量导入用户追番数据，写入 Redisson Set 后驱动导入任务、驱动常驻追番提醒：从 Berserker 数据平台拉取目标用户，通过天马 V2 发送卡片推送、数据平台回调通知，触发常驻提醒兜底检查、使用 PowerJob进行分布式任务调度
- 常见关键词：消费 PgcFollowBinlog、PgcFollowSeasonBinlog、PgcMediaFollowBinlog 三路 Databus binlog，同步关注状态变更、消费 ExportFollowPushV2 topic，执行关注数据导出任务，支持状态机控制、通过 Excel 文件批量导入用户追番数据，写入 Redisson Set 后驱动导入任务、驱动常驻追番提醒：从 Berserker 数据平台拉取目标用户，通过天马 V2 发送卡片推送、数据平台回调通知，触发常驻提醒兜底检查、使用 PowerJob进行分布式任务调度
- 常见标识：`app_id`、`HTTP`、`gRPC`、`Season`、`PgcFollowSeasonBinlog`、`topic`
- 首查判断：用户描述命中 番剧/OGV 关注关系批处理服务 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

番剧/OGV 关注关系批处理服务，负责消费多路 Databus binlog（关注表、Season 关注、Media 关注变更流），执行关注数据导出、Excel 批量导入追番、常驻提醒推送（天马卡片）等异步任务，并通过 PowerJob 调度框架进行任务管理。

#### 核心职责

- 消费 PgcFollowBinlog、PgcFollowSeasonBinlog、PgcMediaFollowBinlog 三路 Databus binlog，同步关注状态变更
- 消费 ExportFollowPushV2 topic，执行关注数据导出任务，支持状态机（stop/execution）控制
- 通过 Excel 文件（EasyExcel）批量导入用户追番数据，写入 Redisson Set 后驱动导入任务
- 驱动常驻追番提醒（ConstantRemind）：从 Berserker 数据平台拉取目标用户，通过天马 V2 发送卡片推送
- 接收数据平台回调通知（`POST /pgc/follow/job/constant/remind/callback`），触发常驻提醒兜底检查
- 使用 PowerJob（app-name: `open.bangumi.follow-job`）进行分布式任务调度

### 对外接口

#### HTTP 接口

| Controller | 路径前缀 | 说明 |
|-----------|---------|------|
| ManagerController | `/job/manager` | 手动触发关注数据导出任务（`GET /export`） |
| ExcelAddFollowController | `/pgc/follow/job` | Excel 批量导入追番（`POST /easyExcel/data` 上传文件；`POST /start`/`stop` 控制任务；`POST /initTask` 初始化） |
| ConstantRemindController | `/pgc/follow/job` | 常驻提醒回调（`POST /constant/remind/callback`，数据平台就绪后通知） |

#### RPC 接口

无 gRPC 对外服务。

### 核心直接下游

#### 依赖关系

#### 下游 RPC 服务

| 服务名 | 用途 |
|--------|------|
| `main.bangumi.follow-service` | 调用 follow-service gRPC 执行追番写入 |
| 收藏夹（Fav）服务 | 追番/收藏融合批处理 |
| `pgc.service.operation` | 获取运营字典/配置 |
| Season RPC 服务 | 查询 Season 信息 |
| 天马 V2（TianmaV2）服务 | 发送常驻提醒卡片推送 |
| 主站账号关系（MainAccountRelation）服务 | 查询用户关系链 |

#### 外部 HTTP 服务

| 服务 | 标识 | 用途 |
|------|------|------|
| Stat 服务 | `http://uat-manager.bilibili.co` | 关注数统计 HTTP 查询 |
| Berserker 数据平台 | — | 常驻提醒目标用户 Hive SQL 查询与数据下载 |
| 天马回调 | `http://uat-api.bilibili.co/pgc/internal/dynamic/tianma/constant/remind/callback` | 常驻提醒天马回调地址 |

#### 数据存储

| 存储 | 标识 | 用途 |
|------|------|------|
| MySQL | `pgc_follow`（follow master/slave） | 关注关系读写 |
| MySQL | `pgc_follow_push`（push master/slave） | 推送任务记录读写 |
| Redis | `season-redis-cluster`（bangumi） | 番剧相关缓存 |
| Redis | `remind-redis-cluster`（remind） | 提醒数据缓存 |
| Redisson | `uat-redis`（export） | 导出任务 Set 存储（Excel 导入 mid 集合，TTL: 7 天） |
| Databus（sub） | topic: `PgcFollowBinlog-T` | 消费关注表 binlog |
| Databus（sub） | topic: `PgcFollowSeasonBinlog-T` | 消费 Season 关注 binlog |
| Databus（sub） | topic: `PgcMediaFollowBinlog-MainBangumi-T` | 消费 Media 关注 binlog |
| Databus（sub） | topic: `ExportFollowPushV2-T` | 消费导出推送任务消息 |
| Databus（pub） | topic: `ActivityCustomLottery-T` | 发布活动抽奖消息 |
| Databus（pub） | topic: `DFCardUser-T`，group: `DFCardUser-OpenBangumiFollowJob-P` | 发布东风卡片用户数据（天马 V2） |

### 关键代码路径

- `app/follow/job/src/main/java/pleiades/business/job/follow/controller/` — HTTP Controller 层（Manager、ExcelAddFollow、ConstantRemind）
- `app/follow/job/src/main/java/pleiades/business/job/follow/module/export/` — 关注导出核心服务（ExportService、TaskService）
- `app/follow/job/src/main/java/pleiades/business/job/follow/module/remind/ConstantRemindCardService.java` — 常驻提醒卡片推送逻辑
- `app/follow/job/src/main/java/pleiades/business/job/follow/scheduler/ConstantRemindBerserkerCallbackCheckProcessor.java` — PowerJob Processor 兜底检查
- `app/follow/job/src/main/java/pleiades/business/job/follow/module/rpc/` — 下游 RPC 封装（Follow、Fav、Season、TianmaV2、Operation、MainAccountRelation）
- `app/follow/job/src/main/resources/app.yml` — 数据源、Redis、Redisson、Databus（多 topic）、PowerJob、限流、天马配置

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

| 日期 | 更新内容 |
|------|---------|
| 2026-03-13 | 初始生成 |

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
