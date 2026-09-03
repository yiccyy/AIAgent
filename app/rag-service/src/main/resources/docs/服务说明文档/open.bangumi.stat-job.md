# open.bangumi.stat-job

## 入口卡

- app_id：`open.bangumi.stat-job`
- 服务名：番剧统计数据批处理服务
- 入口属性：部分
- 负责范围：消费多路统计 Binlog/事件流，实时更新 pgcstat 库中的 Season/Episode 统计数据、消费追番 Follow Binlog和追番统计同步事件，维护 Season 追番数、系列追番数的准确性、定时执行 Season 统计全量同步、数据仓库同步、收藏增量同步等批处理任务、通过 ManagerController 暴露运维接口，支持手动触发播放量每日初始化任务、扫描任务，以及更新外部播放量超配系数等配置操作
- 业务范围：消费多路统计 Binlog/事件流，实时更新 pgcstat 库中的 Season/Episode 统计数据、消费追番 Follow Binlog和追番统计同步事件，维护 Season 追番数、系列追番数的准确性、定时执行 Season 统计全量同步、数据仓库同步、收藏增量同步等批处理任务、通过 ManagerController 暴露运维接口，支持手动触发播放量每日初始化任务、扫描任务，以及更新外部播放量超配系数等配置操作、整合 Follow + Fav 两路追番来源，解决追番数来源拆分问题，通过 community.service.favorite RPC 和 archive.service RPC 汇总准确的追番/收藏数
- 常见关键词：消费多路统计 Binlog/事件流，实时更新 pgcstat 库中的 Season/Episode 统计数据、消费追番 Follow Binlog和追番统计同步事件，维护 Season 追番数、系列追番数的准确性、定时执行 Season 统计全量同步、数据仓库同步、收藏增量同步等批处理任务、通过 ManagerController 暴露运维接口，支持手动触发播放量每日初始化任务、扫描任务，以及更新外部播放量超配系数等配置操作、整合 Follow + Fav 两路追番来源，解决追番数来源拆分问题，通过 community.service.favorite RPC 和 archive.service RPC 汇总准确的追番/收藏数
- 常见标识：`Season-Stat-Sync-T`
- 首查判断：用户描述命中 番剧统计数据批处理服务 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

番剧统计数据批处理服务，负责实时消费多路 Databus（Binlog、统计事件流），将播放量、追番数、投币数、点赞数、弹幕数、评论数、收藏数等各维度统计事件聚合写入 `pgc_stat` 数据库，并通过 PowerJob 定时任务执行统计数据全量同步、数据校验等批处理作业。同时提供内部运维 HTTP 接口（ManagerController）用于手动触发任务和配置管理。

#### 核心职责

1. 消费多路统计 Binlog/事件流（播放量、虚拟播放量、弹幕、评论、投币、点赞、收藏等），实时更新 `pgc_stat` 库中的 Season/Episode 统计数据。
2. 消费追番 Follow Binlog（`PgcFollowBinlog-T`）和追番统计同步事件（`Season-Stat-Sync-T`），维护 Season 追番数、系列追番数的准确性。
3. 定时执行 Season 统计全量同步（从 season-service 侧同步）、数据仓库同步（`Data-Warehouse-Sync-T`）、收藏增量同步（`FavSubStatIncr-T`）等批处理任务。
4. 通过 ManagerController 暴露运维接口，支持手动触发播放量每日初始化任务、扫描任务，以及更新外部播放量超配系数（vv overtake factor）等配置操作。
5. 整合 Follow + Fav 两路追番来源（followMergeFav），解决追番数来源拆分问题，通过 `community.service.favorite` RPC 和 `archive.service` RPC 汇总准确的追番/收藏数。

### 对外接口

#### HTTP Controller

| Controller | 路由前缀 | 方法 | 说明 |
|---|---|---|---|
| ManagerController | `/pgc/internal/stat/manage` | GET `/vv/config` | 查询 Season 播放量控制配置 |
| ManagerController | `/pgc/internal/stat/manage` | POST `/vv/config/update` | 更新外部播放量超配系数 |
| ManagerController | `/pgc/internal/stat/manage` | POST `/vv/config/bind/update` | 更新 Season 播放量资源绑定 |
| ManagerController | `/pgc/internal/stat/manage` | POST `/vv/config/manual-daily-job` | 手动触发播放量每日初始化任务 |
| ManagerController | `/pgc/internal/stat/manage` | POST `/vv/config/manual-scan-job` | 手动触发播放量扫描任务 |
| ManagerController | `/pgc/internal/stat/manage` | POST `/vv/config/offline-data-notify` | 通知离线数据就绪 |
| ManagerController | `/pgc/internal/stat/manage` | GET `getSeasonCount` | 查询 Season/系列追番数（调试） |
| ManagerController | `/pgc/internal/stat/manage` | GET `checkSeason` | 校验 Season 追番数 |
| ManagerController | `/pgc/internal/stat/manage` | GET `checkSeries` | 校验系列追番数 |
| ManagerController | `/pgc/internal/stat/manage` | GET `/archive/stat/follow` | 同步追番数到稿件统计 |
| ManagerController | `/pgc/internal/stat/manage` | POST `checkSeasonAndCheckSeries` | 同时校验 Season 及所属系列追番数 |
| ManagerController | `/pgc/internal/stat/manage` | GET `/queryFavFollow` | 遍历查询收藏追番（调试） |

### 核心直接下游

#### 依赖关系

#### 下游 RPC

| 服务 | RPCClient 名称 | 用途 |
|---|---|---|
| archive.service | `archive.service` | 批量查询稿件统计数据（ArchiveRpcService） |
| community.service.favorite | `community.service.favorite` | 查询 OGV 收藏/追番数（FavRPCService） |

#### Databus 消费（Sub）

| 配置键 | Topic | Group | 用途 |
|---|---|---|---|
| `follow` | `PgcFollowBinlog-T` | `PgcFollowBinlog-OpenBangumi-StatJob-S` | 追番 Binlog |
| `seasonstat` | `StatBinlog-T` | `StatBinlog-OgvOgv-S` | 统计 Binlog |
| `stat-view` | `StatView-T` | `StatView-OpenBangumi-S` | 播放量事件 |
| `stat-vt` | `StatVt-T` | `StatVt-OpenBangumiStatJob-S` | 虚拟播放量事件 |
| `stat-dm` | `StatDM-T` | `StatDM-OpenBangumi-S` | 弹幕数事件 |
| `stat-reply` | `StatReply-T` | `StatReply-OpenBangumi-S` | 评论数事件 |
| `stat-coin` | `StatCoin-T` | `StatCoin-OpenBangumi-S` | 投币数事件 |
| `stat-season` | `Pgc-T` | `Pgc-OpenBangumi-StatJob-S` | Season 变更事件 |
| `stat-like` | `StatLike-T` | `StatLike-OpenBangumi-S` | 点赞数事件 |
| `stat-favorite` | `StatFav-T` | `StatFav-OpenBangumi-S` | 收藏数事件 |
| `season-stat-sync` | `Season-Stat-Sync-T` | `Season-Stat-Sync-OpenBangumiStatJob-S` | Season 统计同步事件 |
| `stat-incr-fav` | `FavSubStatIncr-T` | `FavSubStatIncr-OpenBangumiStatJob-S` | 收藏增量统计 |
| `data-warehouse-sync` | `Data-Warehouse-Sync-T` | `Data-Warehouse-Sync-OpenBangumiStatJob-S` | 数据仓库同步事件 |

#### Databus 发布（Pub）

| 配置键 | Topic | Group | 产出物 |
|---|---|---|---|
| `archive-follow` | `StatOGVFollow-T` | `StatOGVFollow-OgvOgv-P` | 追番数同步到稿件统计 |

#### 数据存储

| 数据源 | 连接库 | 数据源 Bean | 用途 |
|---|---|---|---|
| MySQL `stat`（`pgc_stat`） | fat | `StatDataSourceConfig` | Season/Episode 统计数据主表 |
| MySQL `statslave`（`pgc_stat`） | fat | `StatSlaveDataSourceConfig` | 统计数据从库（只读） |
| MySQL `season`（`bili2_platform`） | fat | `SeasonDataSourceConfig` | Season 基础信息 |
| MySQL `follow.slave`（`pgc_follow`） | fat | `SeasonDataSourceConfig` | 追番数据从库 |
| MySQL `push.master/slave`（`pgc_follow_push`） | uat | — | 追番推送数据库 |
| Redis `bangumi` | `10.150.13.37:7070` 等集群 | `CacheConfig` | 统计数据缓存 |
| Redisson `servant` | `pgc_common_redis` 集群 | `CacheConfig` | 分布式锁 / 追番数缓存 |
| Memcache `fat` | `172.22.33.31:12039` | — | 统计数据 L2 缓存 |

### 关键代码路径

| 功能 | 路径 |
|---|---|
| 运维 HTTP Controller | `app/stat/job/src/main/java/pleiades/business/job/stat/controller/ManagerController.java` |
| 播放量 Binlog 任务 | `app/stat/job/src/main/java/pleiades/business/job/stat/task/StatViewTask.java` |
| 各统计维度 Task | `app/stat/job/src/main/java/pleiades/business/job/stat/task/` |
| Season 统计全量同步 | `app/stat/job/src/main/java/pleiades/business/job/stat/schedule/` |
| 追番 + 收藏合并服务 | `app/stat/job/src/main/java/pleiades/business/job/stat/module/follow/service/FollowMergeFavService.java` |
| Archive RPC | `app/stat/job/src/main/java/pleiades/business/job/stat/module/rpc/ArchiveRpcService.java` |
| Fav RPC | `app/stat/job/src/main/java/pleiades/business/job/stat/module/rpc/FavRPCService.java` |
| 播放量配置 DAO | `app/stat/job/src/main/java/pleiades/business/job/stat/module/stat/dao/` |
| Databus 配置处理器 | `app/stat/job/src/main/java/pleiades/business/job/stat/config/DatabusBeanProcessor.java` |
| 应用配置 | `app/stat/job/src/main/resources/app.yml` |
| 环境配置 | `app/stat/job/src/main/resources/env.properties` |

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
