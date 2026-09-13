# open.bangumi.rank-job

## 入口卡

- app_id：`open.bangumi.rank-job`
- 服务名：榜单计算批处理 Job
- 入口属性：部分
- 负责范围：消费 Databus 中、定时计算风格榜单，使用优先队列 TopK 算法对各类型内容按播放热度排名，支持多榜种和风格榜、将榜单结果写入 MySQL及 InfluxDB，供 rank-service 对外提供查询、通过 HTTP 调用外部排行 API进行榜单比对
- 业务范围：消费 Databus 中、定时计算风格榜单，使用优先队列 TopK 算法对各类型内容按播放热度排名，支持多榜种和风格榜、将榜单结果写入 MySQL及 InfluxDB，供 rank-service 对外提供查询、通过 HTTP 调用外部排行 API进行榜单比对、HTTP 手动触发接口，方便运维及测试按需执行各阶段计算任务、通过邮件发送榜单异常通知
- 常见关键词：消费 Databus 中、定时计算风格榜单，使用优先队列 TopK 算法对各类型内容按播放热度排名，支持多榜种和风格榜、将榜单结果写入 MySQL及 InfluxDB，供 rank-service 对外提供查询、通过 HTTP 调用外部排行 API进行榜单比对、HTTP 手动触发接口，方便运维及测试按需执行各阶段计算任务、通过邮件发送榜单异常通知
- 常见标识：`MergePlayPro-T`
- 首查判断：用户描述命中 榜单计算批处理 Job 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

榜单计算批处理 Job，负责定时计算 PGC 各风格（类型）的热播榜单，并将结果写入数据库和 InfluxDB。通过消费 Databus（播放历史、剧集信息、统计 binlog）获取实时播放数据，基于播放量、评分等指标利用优先队列（TopK）计算分风格榜单，支持 3 天榜和 7 天榜。由 PowerJob（app-name: `open.bangumi.rank-job`）调度。同时提供 HTTP 接口手动触发各计算任务。

#### 核心职责

1. 消费 Databus 中的播放历史（`MergePlayPro-T`）、剧集（`Pgc-T`）、统计 binlog（`StatBinlog-T`）数据，维护用于榜单计算的实时数据集合。
2. 定时计算风格榜单（3 天 / 7 天），使用优先队列 TopK 算法对各类型内容按播放热度排名，支持多榜种（`multiRank`）和风格榜（`styleRank`）。
3. 将榜单结果写入 MySQL（`pgc_stat`）及 InfluxDB（`style_rank` DB），供 rank-service 对外提供查询。
4. 通过 HTTP 调用外部排行 API（`uat-api.bilibili.com`）进行榜单比对（`rankCompareJob`）。
5. 提供 HTTP 手动触发接口（`/job/rank/*`），方便运维及测试按需执行各阶段计算任务。
6. 通过邮件（SMTP）发送榜单异常通知。

### 对外接口

#### HTTP Controller

| Controller | 路由前缀 | 方法 | 说明 |
|---|---|---|---|
| TaskController | `/job` | GET `/rank/three` | 手动触发 3 天风格榜计算 |
| TaskController | `/job` | GET `/rank/seven` | 手动触发 7 天风格榜计算 |
| TaskController | `/job` | GET `/rank/test/three` | 触发测试模式 3 天风格榜计算 |
| TaskController | `/job` | GET `/rank/test/seven` | 触发测试模式 7 天风格榜计算 |
| TaskController | `/job` | GET `/rank/compare` | 触发榜单比对任务 |
| TaskController | `/job` | GET `/rank/cacheScheduled` | 手动刷新剧集缓存 |
| TaskController | `/job` | GET `/rank/multipleRank` | 手动触发多榜种计算 |

#### RPC Service

无 gRPC 服务。

### 核心直接下游

#### 依赖关系

#### 下游 RPC

| 服务名 | RPCClient | 用途 |
|---|---|---|
| season.service | `SeasonRPCService` | 分页查询 Season 简要信息（剧集类型过滤） |

#### 外部 HTTP

| 调用目标 | 配置键 | 用途 |
|---|---|---|
| `http://uat-api.bilibili.com` | `http.client.rank` | 调用外部排行 API 进行榜单比对 |

#### 数据存储

| 数据源 | 连接库 | 配置 Bean | 用途 |
|---|---|---|---|
| MySQL `season`（`bili2_platform`） | season | `DataSourceConfig` | 读取剧集基础信息（Season、Episode、Right 等） |
| MySQL `stat`（`pgc_stat`） | stat | `StatDataSourceConfig` | 读写榜单结果数据（`style_rank_list` 等表） |
| MySQL `media`（`pgc_media`） | media | `MediaDataSourceConfig` | 读取媒资相关数据 |
| InfluxDB（`style_rank`） | `http://172.22.118.32:8086` | `InfluxDBConfig` | 写入风格榜单时序数据 |
| Redis 集群 | `rec-redis` | — | 缓存加速（Databus 消费去重等） |
| Databus `MergePlayPro-T` | `history` | `StatBinlogDatabusConfig` | 消费播放历史消息 |
| Databus `Pgc-T` | `ep` | `StatBinlogDatabusConfig` | 消费剧集变更消息 |
| Databus `StatBinlog-T` | `statbinlog` | `StatBinlogDatabusConfig` | 消费统计 binlog |

### 关键代码路径

| 功能 | 路径 |
|---|---|
| HTTP 触发接口 | `app/rank/job/src/main/java/pleiades/business/job/rank/web/task/TaskController.java` |
| 风格榜调度入口 | `app/rank/job/src/main/java/pleiades/business/job/rank/scheduler/StyleRankScheduler.java` |
| 缓存刷新调度 | `app/rank/job/src/main/java/pleiades/business/job/rank/scheduler/CacheScheduled.java` |
| TopK 优先队列实现 | `app/rank/job/src/main/java/pleiades/business/job/rank/module/rank/module/TopKWithPriorityQueue.java` |
| 风格榜业务逻辑 | `app/rank/job/src/main/java/pleiades/business/job/rank/module/rank/service/StyleRankService.java` |
| 下游 Season RPC | `app/rank/job/src/main/java/pleiades/business/job/rank/rpc/SeasonRPCService.java` |
| 外部 HTTP 排行 API | `app/rank/job/src/main/java/pleiades/business/job/rank/module/http/RankApi.java` |
| InfluxDB 配置 | `app/rank/job/src/main/java/pleiades/business/job/rank/config/InfluxDBConfig.java` |
| 应用配置 | `app/rank/job/src/main/resources/application.yml` |
| 环境配置 | `app/rank/job/src/main/resources/env.properties` |

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
