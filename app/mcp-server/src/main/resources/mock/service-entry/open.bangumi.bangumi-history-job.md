# open.bangumi.bangumi-history-job

## 入口卡

- app_id：`open.bangumi.bangumi-history-job`
- 服务名：番剧历史进度批处理 Job
- 入口属性：部分
- 负责范围：消费 Databus 播放历史 Topic，将用户番剧观看进度解析并异步批量写入 TaiShan KV 存储、通过 FilterSeasonTask 调用 rank-service gRPC 获取热播榜 Season 列表，过滤非目标内容，减少无效写入、通过 FilterService 按 SeasonType过滤历史记录，确保只处理指定类型内容、使用 Redisson实现分布式锁，保障并发场景下进度写入
- 业务范围：消费 Databus 播放历史 Topic，将用户番剧观看进度解析并异步批量写入 TaiShan KV 存储、通过 FilterSeasonTask 调用 rank-service gRPC 获取热播榜 Season 列表，过滤非目标内容，减少无效写入、通过 FilterService 按 SeasonType过滤历史记录，确保只处理指定类型内容、使用 Redisson实现分布式锁，保障并发场景下进度写入、Memcache 缓存，加速进度、/test/ HTTP 接口，用于验证 TaiShan 写入、读取和扫描功能
- 常见关键词：消费 Databus 播放历史 Topic，将用户番剧观看进度解析并异步批量写入 TaiShan KV 存储、通过 FilterSeasonTask 调用 rank-service gRPC 获取热播榜 Season 列表，过滤非目标内容，减少无效写入、通过 FilterService 按 SeasonType过滤历史记录，确保只处理指定类型内容、使用 Redisson实现分布式锁，保障并发场景下进度写入、Memcache 缓存，加速进度、/test/ HTTP 接口，用于验证 TaiShan 写入、读取和扫描功能
- 常见标识：`MergePlayPro-T`、`FilterSeasonTask`、`ProgressMemcacheKeys`
- 首查判断：用户描述命中 番剧历史进度批处理 Job 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

番剧历史进度批处理 Job，负责消费 Databus 中的播放历史流（`MergePlayPro-T`），过滤出番剧类型内容，并将用户观看进度异步写入 TaiShan KV 存储（`ogv_progress` 表）和 Memcache。同时依赖 rank-service（gRPC）获取当前热榜 Season 列表，以辅助进度过滤逻辑。由 PowerJob（app-name: `open.bangumi.bangumi-history-job`）调度。提供少量 HTTP 测试接口，用于验证 TaiShan 读写的正确性。

#### 核心职责

1. 消费 Databus 播放历史 Topic（`MergePlayPro-T`），将用户番剧观看进度（mid、season_id、epid、progress、ts）解析并异步批量写入 TaiShan KV 存储。
2. 通过 `FilterSeasonTask` 调用 rank-service gRPC 获取热播榜 Season 列表，过滤非目标内容，减少无效写入。
3. 通过 `FilterService` 按 SeasonType（番剧、国创等）过滤历史记录，确保只处理指定类型内容。
4. 使用 Redisson（Redis 集群）实现分布式锁，保障并发场景下进度写入的幂等性。
5. 维护 Memcache 缓存（`ProgressMemcacheKeys`），加速进度的高频读取。
6. 提供 `/test/*` HTTP 接口（`TestController`），用于验证 TaiShan 写入、读取和扫描功能。

### 对外接口

#### HTTP Controller

| Controller | 路由前缀 | 方法 | 说明 |
|---|---|---|---|
| TestController | `/test` | GET `/add` | 测试写入 4 条进度数据到 TaiShan |
| TestController | `/test` | GET `/get?mid={mid}` | 按 mid 批量读取 TaiShan 进度数据 |
| TestController | `/test` | GET `/scan?mid={mid}` | 按 mid 范围扫描 TaiShan 进度记录 |
| TestController | `/test` | GET `/getSeasonHistory?mid={mid}&season_id={id}` | 读取指定用户单部剧进度 |

#### RPC Service

无 gRPC 服务（本 Job 不对外暴露 gRPC 接口）。

### 核心直接下游

#### 依赖关系

#### 下游 RPC

| 服务名 | RPCClient | 用途 |
|---|---|---|
| pgc.service.rank | `RankRPCService` | 查询热播榜 Season 列表，用于过滤需处理的 Season |
| season.service | `EpisodeService` | 查询剧集（Episode）详情，用于进度写入前的 ep 信息校验 |
| inf.taishan.proxy | `TaiShanService` | 写入/批量写入/读取/扫描用户观看进度（KV 存储） |

#### 外部 HTTP

无外部 HTTP 调用。

#### 数据存储

| 数据源 | 配置 Bean | 用途 |
|---|---|---|
| TaiShan（`ogv_progress` 表） | `TaiShanProperties` | 存储用户番剧观看进度（KV，key 为 mid+seasonId） |
| Redis 集群（`pgc_common_redis`） | `RedissonConfig` | Redisson 分布式锁（progress / recent-watch 两个 cluster） |
| Memcache（`172.22.33.31:12039`） | — | 进度快照缓存 |
| HBase（ZK: `172.22.33.191` 等） | — | 历史进度归档（备用存储，通过 `ProgressDao` 访问） |
| Databus `MergePlayPro-T` | `HistoryDataBusConfig` | 消费播放历史流 |

### 关键代码路径

| 功能 | 路径 |
|---|---|
| HTTP 测试接口 | `app/progress/job/bangumi-history/src/main/java/pleiades/business/job/history/controller/TestController.java` |
| 历史消费入口 | `app/progress/job/bangumi-history/src/main/java/pleiades/business/job/history/job/HistorySubTask.java` |
| 进度写入业务逻辑 | `app/progress/job/bangumi-history/src/main/java/pleiades/business/job/history/service/HistoryService.java` |
| Season 过滤任务 | `app/progress/job/bangumi-history/src/main/java/pleiades/business/job/history/task/FilterSeasonTask.java` |
| 进度 DAO（TaiShan） | `app/progress/job/bangumi-history/src/main/java/pleiades/business/job/history/dao/ProgressDao.java` |
| TaiShan RPC 封装 | `app/progress/job/bangumi-history/src/main/java/pleiades/business/job/history/rpc/TaiShanService.java` |
| 榜单 RPC 封装 | `app/progress/job/bangumi-history/src/main/java/pleiades/business/job/history/rpc/RankRPCService.java` |
| Episode RPC 封装 | `app/progress/job/bangumi-history/src/main/java/pleiades/business/job/history/rpc/EpisodeService.java` |
| TaiShan Key 构建 | `app/progress/job/bangumi-history/src/main/java/pleiades/business/job/history/utils/TaiShanConstants.java` |
| 应用配置 | `app/progress/job/bangumi-history/src/main/resources/app.yml` |
| 环境配置 | `app/progress/job/bangumi-history/src/main/resources/env.properties` |

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
