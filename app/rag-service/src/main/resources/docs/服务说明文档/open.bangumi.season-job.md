# open.bangumi.season-job

## 入口卡

- app_id：`open.bangumi.season-job`
- 服务名：番剧季度数据批处理 Job，负责剧集状态刷新、EP 时长补全、推送任务触发、搜索索引维护及推送时间预测等定时/手动触发任务。通过 PowerJob 调度和 Databus 消息驱动
- 入口属性：部分
- 负责范围：剧集数据批量刷新：状态同步、系列数据重置、首集 EP ID 补全、番剧频道 Mall 系列同步、EP 时长补全、更新推送：番剧/影视/国创/纪录片/电视剧更新推送，EP 付费状态变更人工补推、搜索索引维护：向搜索平台发布 Season/Series 索引消息，支持短剧索引、海外 Season 索引
- 业务范围：剧集数据批量刷新：状态同步、系列数据重置、首集 EP ID 补全、番剧频道 Mall 系列同步、EP 时长补全、更新推送：番剧/影视/国创/纪录片/电视剧更新推送，EP 付费状态变更人工补推、搜索索引维护：向搜索平台发布 Season/Series 索引消息，支持短剧索引、海外 Season 索引、推送时间预测数据管理、消费多路 Databus 消息：Season 变更、Push 事件、稿件 V2、媒资、OfflineHandle、Season 事件变更
- 常见关键词：剧集数据批量刷新：状态同步、系列数据重置、首集 EP ID 补全、番剧频道 Mall 系列同步、EP 时长补全、更新推送：番剧/影视/国创/纪录片/电视剧更新推送，EP 付费状态变更人工补推、搜索索引维护：向搜索平台发布 Season/Series 索引消息，支持短剧索引、海外 Season 索引、推送时间预测数据管理、消费多路 Databus 消息：Season 变更、Push 事件、稿件 V2、媒资、OfflineHandle、Season 事件变更
- 常见标识：`pleiades.business.job.season`
- 首查判断：用户描述命中 番剧季度数据批处理 Job，负责剧集状态刷新、EP 时长补全、推送任务触发、搜索索引维护及推送时间预测等定时/手动触发任务。通过 PowerJob 调度和 Databus 消息驱动 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

番剧季度数据批处理 Job，负责剧集状态刷新、EP 时长补全、推送任务触发（番剧/影视更新推送、EP 付费状态变更推送）、搜索索引维护及推送时间预测等定时/手动触发任务。通过 PowerJob 调度和 Databus 消息驱动，是番剧业务中核心的异步数据处理节点。

#### 核心职责

- 剧集（Season）数据批量刷新：状态同步、系列数据重置、首集 EP ID 补全、番剧频道 Mall 系列同步。
- EP 时长补全（从视频服务拉取 cid 对应时长写回数据库）。
- 更新推送：番剧/影视/国创/纪录片/电视剧更新推送（v2 推送、看板推送），EP 付费状态变更人工补推。
- 搜索索引维护：向搜索平台发布 Season/Series 索引消息（ES sync A/B 双通道），支持短剧索引、海外 Season 索引。
- 推送时间预测数据管理（TaiShan KV 存储）。
- 消费多路 Databus 消息：Season 变更、Push 事件、稿件 V2、媒资、OfflineHandle、Season 事件变更。

### 对外接口

#### HTTP Controller 表格

| Controller | 路由前缀 | 主要功能 |
|---|---|---|
| `JobController` | `/season/job` | 批量刷新 Season 状态、刷新 Series、查询追番 Follow、同步 Season/Series 数据 |
| `EpisodeController` | `/pgc/season/job` | EP 时长补全、首集 EP ID 刷新、Mall 系列同步、手动触发 pushHandler 推送 |
| `IndexController` | `/pgc/job` | 推送 Season/Series/短剧/海外 Season 搜索索引、删除索引、推送角色索引 |
| `InternalController` | `/pgc/job` | 删除指定 Season 的 Redis 推送缓存（内部运维工具） |
| `PushController` | （无统一前缀） | EP 付费状态变更人工补推（`/pgc/job/epstatus/manual/push`） |
| `OgvPushTimePredictController` | （无统一前缀） | 推送时间预测数据写入（`/pgc/job/ogv-push-time-predict/set`）和批量查询 |

#### RPC Service 表格

无对外暴露的 gRPC Service。

### 核心直接下游

#### 依赖关系

#### 下游 RPC 调用

| 服务 app_id | 用途 |
|---|---|
| `ogv.season.servant` | 剧集/分节/EP 数据读取（可选，callTimeout: 1500ms） |

#### 外部 HTTP 调用

| 标识 | Host | 用途 |
|---|---|---|
| `open` | — | 对外开放接口 |
| `video` | uat-videodispatch-pgc.bilibili.co | 视频时长查询（view 接口） |
| `index` | uat-manager.bilibili.co | 索引推送 |
| `push` | — | 追番推送发送 |
| `broadcast` | — | 广播消息 |
| `berserker` | berserker.bilibili.co | 推送平台接入 |
| `mall` | fat1-mall.bilibili.co | Mall 系列接口 |
| `robot` | qyapi.weixin.qq.com | 企业微信机器人通知 |

#### 数据存储

| 类型 | 标识 | 数据库/集群 |
|---|---|---|
| MySQL | `bangumi.master/offline` | bili2_platform（cluster: season/offline） |
| MySQL | `media.master/offline` | pgc_media（cluster: media） |
| MySQL | `push.master/slave` | pgc_follow_push（172.23.47.39:5609） |
| MySQL | `stat.master/offline` | pgc_stat |
| MySQL | `follow.master/slave` | pgc_follow |
| Redis | `ext/remind/bangumi` | 172.22.33.31:6886（cluster: resids） |
| Memcache | — | 172.22.33.31:12039 |
| TaiShan（KV） | `ogv_push_time_predict` | 推送时间预测表 |

#### 消息队列（Databus 消费）

| Topic | Group | 用途 |
|---|---|---|
| Pgc-T | Pgc-OpenBangumi-SeasonJob-S | Season 变更 |
| PgcPush-T | PgcPush-MainBangumi-S | Push 事件 |
| ArchiveV2-T | ArchiveV2-OpenBangumiSeasonJob-S | 稿件 V2 变更 |
| PgcMedia-T | PgcMedia-OpenBangumi-SeasonJob-S | 媒资变更 |
| OfflineHandle-T | OfflineHandle-OpenBangumiSeasonJob-S | 下线处理 |
| Season-Event-Change-T | Season-Event-Change-OpenBangumiSeasonJob-S | Season 事件变更 |

#### 消息队列（Databus 发布）

| Topic | 用途 |
|---|---|
| Archive-Duration-T | 发布稿件时长变更 |
| Search-Config-Pgc-Season-A/B-T | Season 搜索索引 A/B 双通道 |
| Search-Config-Pgc-Series-All-A/B-T | Series 搜索索引 A/B 双通道 |
| PgcPushV2-Uat-T | 推送 v2 |
| PgcKanBanPushV2-Uat-T | 看板推送 v2 |

### 关键代码路径

```
app/season/job/season/src/main/java/pleiades/business/job/season/
├── controller/
│   ├── JobController.java              # Season/Series 批量刷新
│   ├── EpisodeController.java          # EP 时长/首集/系列/推送
│   ├── IndexController.java            # 搜索索引推送/删除
│   ├── InternalController.java         # Redis 缓存清理
│   ├── PushController.java             # EP 付费状态变更补推
│   └── OgvPushTimePredictController.java # 推送时间预测 CRUD
├── followpush/                         # 推送业务逻辑（PushHandler、EpPayStatusChangePush 等）
├── handler/SeasonHandler.java          # Season 消息处理
├── module/
│   ├── bangumi/                        # Season/EP/Series 数据访问层
│   ├── media/                          # 媒资数据访问层
│   ├── follow/                         # 追番数据访问层
│   ├── index/                          # 搜索索引服务
│   └── taishan/                        # TaiShan KV 服务
└── src/main/resources/
    ├── app.yml                         # 数据库、Redis、Databus、HTTP 客户端、PowerJob 配置
    └── env.properties                  # 环境变量（app_id, zone, deploy_env 等）
```

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
