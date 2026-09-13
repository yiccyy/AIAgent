# ogv.ogv.season-servant

## 入口卡

- app_id：`ogv.ogv.season-servant`
- 服务名：Season 核心数据 Servant，提供番剧/影视 Season、Episode、Series、Playlist、Schedule 等核心实体的写入与查询 gRPC 服务
- 入口属性：否
- 负责范围：Season / Episode CRUD：提供 Season 和 Episode 的创建、更新、查询、状态管理等全套 gRPC 接口，是番剧/影视核心数据的权威存储和读写入口、Series 与 Playlist 管理：管理系列和播单的生命周期，支持跨 season 聚合与有序组织、上排期管理：负责番剧上映/更新排期逻辑，并通过 Databus 将排期变更同步至搜索 ES、消息消费与事件发布：订阅稿件、媒资状态、视频源变更等 Databus 消息
- 业务范围：Season / Episode CRUD：提供 Season 和 Episode 的创建、更新、查询、状态管理等全套 gRPC 接口，是番剧/影视核心数据的权威存储和读写入口、Series 与 Playlist 管理：管理系列和播单的生命周期，支持跨 season 聚合与有序组织、上排期管理：负责番剧上映/更新排期逻辑，并通过 Databus 将排期变更同步至搜索 ES、消息消费与事件发布：订阅稿件、媒资状态、视频源变更等 Databus 消息、异步任务与运营规则：支持异步任务队列及运营规则配置，处理批量数据修复、EP 射击等后台任务
- 常见关键词：Season / Episode CRUD：提供 Season 和 Episode 的创建、更新、查询、状态管理等全套 gRPC 接口，是番剧/影视核心数据的权威存储和读写入口、Series 与 Playlist 管理：管理系列和播单的生命周期，支持跨 season 聚合与有序组织、上排期管理：负责番剧上映/更新排期逻辑，并通过 Databus 将排期变更同步至搜索 ES、消息消费与事件发布：订阅稿件、媒资状态、视频源变更等 Databus 消息、异步任务与运营规则：支持异步任务队列及运营规则配置，处理批量数据修复、EP 射击等后台任务
- 常见标识：`ogv.ogv.season-servant`、`app/season/servant`、`discoveryhttpport`、`discoverygrpcport`、`ogv.app.servant.season`、`Search-Config-Ogv-Season-Schedul-A-T`、`Search-Config-Ogv-Season-Task-B-T`、`Ogv-Season-TaskAsync-T`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

Season 核心数据 Servant，提供番剧/影视 Season、Episode、Series、Playlist、Schedule 等核心实体的写入与查询 gRPC 服务，是 OGV 内容管理面（CMS 侧）与播出侧之间的数据枢纽。对内通过 gRPC 对其他服务提供数据，同时消费多个 Databus 消息队列（稿件变更、媒资状态变更、视频源变更等）并向搜索、动态等下游推送事件。

#### 核心职责

1. **Season / Episode CRUD**：提供 Season 和 Episode 的创建、更新、查询、状态管理等全套 gRPC 接口，是番剧/影视核心数据的权威存储和读写入口。
2. **Series 与 Playlist 管理**：管理系列（Series）和播单（Playlist）的生命周期，支持跨 season 聚合与有序组织。
3. **上排期管理（Schedule）**：负责番剧上映/更新排期逻辑，并通过 Databus 将排期变更同步至搜索 ES（`Search-Config-Ogv-Season-Schedul-A-T`）。
4. **消息消费与事件发布**：订阅稿件（Archive）、媒资状态（MediaStatus）、视频源变更（VideoSourceChange）等 Databus 消息；发布 Season/Episode 变更事件至动态卡片（`SyncDynamic-T`）、搜索（`Search-Config-Ogv-Season-Task-B-T`）、通用模板（`CommTemplate-T`）等下游。
5. **异步任务与运营规则**：支持异步任务队列（`Ogv-Season-TaskAsync-T`）及运营规则（`RuleController`）配置，处理批量数据修复、EP 射击等后台任务。

### 对外接口

#### HTTP Controller 表格（内部运维 / Job 接口）

| Controller | 说明 |
|---|---|
| `BackdoorController` | 后门接口，用于线上数据排查与应急修复 |
| `JobRestController` | Job 触发接口，支持动态卡片推送、OTT 创建 EP、Season/Section 数据修复等运营操作 |

#### RPC Service 表格（gRPC，位于 `facade/` 包）

| Controller | gRPC Service（proto） | 说明 |
|---|---|---|
| `SeasonController` | `pgc.servant.season.season.Season`（`SeasonGrpc.SeasonImplBase`） | Season/Episode 核心 CRUD，含批量查询、创建、绑定媒资、视频关联、EP Context 等 |
| `Season2Controller` | `pgc.servant.season.season.Season`（v2 扩展方法） | Season/Episode 的补充接口，含付费配置更新、状态管理、最新正式 EP 查询等 |
| `SeriesController` | `pgc.servant.season.series.Series` 相关 | Series（系列）管理 |
| `PlaylistController` | `pgc.servant.season.playlist.PlaylistService`（`PlaylistServiceGrpc.PlaylistServiceImplBase`） | 播单增删改查（Add/Update/Delete/Search/Online/Offline） |
| `ScheduleController` | `pgc.servant.season.schedule` 相关 | 上映排期管理 |
| `RuleController` | 运营规则配置 gRPC 接口 | 配置番剧运营规则 |
| `TaskController` | `ogv.app.servant.season.facade.TaskController` | 异步任务 gRPC 接口 |

### 核心直接下游

#### 依赖关系

#### 下游 RPC（gRPC 调用，摘自代码 `integration/rpc/`）

| 服务 | 说明 |
|---|---|
| `ogv.video.servant` | 视频源信息（callTimeout 1000ms） |
| `pgc.service.operation` / `OperationIntegration` | 运营配置查询 |

#### 外部 HTTP 调用（`http.client`）

| 客户端 | Host | 说明 |
|---|---|---|
| `search` | `http://uat-api.bilibili.co` | 搜索服务 |
| `location` | `http://uat-api.bilibili.co` | 地区服务 |
| `manager` | `http://uat-manager.bilibili.co` | 内部管理后台 |
| `dashboard` | （未配置 host） | 数据看板 |
| `robot` | `https://qyapi.weixin.qq.com` | 企业微信机器人告警 |
| `flow` | （通过 bilibili.co 体系） | 流程服务 |
| `push` | `http://uat-api.bilibili.co` | Push 推送（番剧/影视，含 film/bangumi token） |
| `archive` | `http://uat-archive.api.bilibili.co` | 稿件服务 |

#### 数据存储

| 存储 | 说明 |
|---|---|
| MySQL（`bili2_platform`） | Season/Episode 主库（`172.23.34.40:3308/bili2_platform`），`season_dbs` cluster |
| MySQL（`pgc_media`） | 媒资副库（`10.150.19.29:3308/pgc_media`），`media_dbs` cluster |
| Redis Cluster（Redisson） | `pgc_common_redis`（`10.150.13.35:7068` 等 6 节点）分布式锁与缓存 |
| Memcache | `uat-test-memcache`（`172.22.33.31:12039`）轻量缓存 |
| BOSS（对象存储） | `ogv-bangumi-misc` bucket（`http://uat-boss.bilibili.co`）存放番剧杂项文件 |
| Mail（SMTP） | `smtp.partner.outlook.cn:25`，用于排期提醒等邮件通知 |
| Databus（订阅） | `Archive-T`（稿件变更）、`MediaStatusChange-Uat-T`（媒资状态）、`Video-SourceChange-T`（视频源）、`Pgc-T`（PGC 变更）、`PgcMedia-T`（媒资变更）、`PgcPush-T`（动态推送）、`Ogv-Season-Task-Binlog-T`（任务 binlog） |
| Databus（发布） | `LogAudit-T`（操作日志）、`Search-Config-Ogv-Season-Schedul-A-T`（排期 ES 同步）、`SyncDynamic-T`（动态卡片）、`CommTemplate-T`（通用模板）、`Search-Config-Ogv-Season-Task-B-T`（任务 ES 同步）、`Ogv-Season-TaskAsync-T`（异步任务） |

### 关键代码路径

| 路径 | 说明 |
|---|---|
| `app/season/servant/src/main/java/ogv/app/servant/season/facade/` | 所有 gRPC Controller（`SeasonController`、`Season2Controller`、`PlaylistController` 等）及 REST 内部接口 |
| `app/season/servant/src/main/java/ogv/app/servant/season/service/` | 业务服务层（`SeasonManageService`、`SeasonJobService`、`PlaylistService`、`DynamicCardService` 等） |
| `app/season/servant/src/main/java/ogv/app/servant/season/domain/` | 领域模型（`EpisodeEntity`、`SeasonRepo`、`EpisodeRepo` 等） |
| `app/season/servant/src/main/java/ogv/app/servant/season/integration/` | 外部依赖集成（`rpc/`、`http/`、`hotconf/`、`publish/`、`controller/` Backdoor） |
| `app/season/servant/src/main/java/ogv/app/servant/season/integration/publish/` | 消息发布（`DynamicCardProducer`、`SeasonSyncEsPublisher`、`TaskAsyncPublisher` 等） |
| `app/season/servant/src/main/java/ogv/app/servant/season/processor/` | 消息消费处理器 |
| `app/season/servant/src/main/resources/application.yml` | 本地配置（MySQL、Redis、Memcache、Databus、BOSS、Mail、HTTP Client） |

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-12。应用发生迭代后请同步更新本文件。
