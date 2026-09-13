# main.bangumi.stat-service

## 入口卡

- app_id：`main.bangumi.stat-service`
- 服务名：番剧统计数据服务
- 入口属性：否
- 负责范围：批量查询 Season 统计数据，对外提供 gRPC 接口 StatService.seasons、批量查询 Episode 统计数据，对外提供 gRPC 接口 StatService.episodes、通过内部 HTTP 接口 /pgc/internal/stat/seasons 提供 Season 统计数据，供非 gRPC 上游服务调用、统计数据优先从 Redisson和 Memcache 缓存返回，降低数据库读压力
- 业务范围：批量查询 Season 统计数据，对外提供 gRPC 接口 StatService.seasons、批量查询 Episode 统计数据，对外提供 gRPC 接口 StatService.episodes、通过内部 HTTP 接口 /pgc/internal/stat/seasons 提供 Season 统计数据，供非 gRPC 上游服务调用、统计数据优先从 Redisson和 Memcache 缓存返回，降低数据库读压力、Season 系列统计聚合，将系列内所有 Season
- 常见关键词：批量查询 Season 统计数据，对外提供 gRPC 接口 StatService.seasons、批量查询 Episode 统计数据，对外提供 gRPC 接口 StatService.episodes、通过内部 HTTP 接口 /pgc/internal/stat/seasons 提供 Season 统计数据，供非 gRPC 上游服务调用、统计数据优先从 Redisson和 Memcache 缓存返回，降低数据库读压力、Season 系列统计聚合，将系列内所有 Season
- 常见标识：`StatService.seasons`、`StatService.episodes`、`/pgc/internal/stat/seasons`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

番剧统计数据服务，负责提供 PGC Season 和 Episode 的播放量、追番数、投币数、点赞数、弹幕数等多维度统计数据。通过 gRPC（StatService）向上游提供高性能批量查询接口，同时暴露内部 HTTP 接口供非 RPC 场景调用。统计数据以 MySQL（`pgc_stat`）为主存储，并使用 Redis（Redisson）和 Memcache 进行缓存加速。

#### 核心职责

1. 批量查询 Season 统计数据（播放量、追番数、投币、点赞、弹幕、评论等），对外提供 gRPC 接口 `StatService.seasons`（最多 50 个）。
2. 批量查询 Episode 统计数据，对外提供 gRPC 接口 `StatService.episodes`（最多 50 个）。
3. 通过内部 HTTP 接口 `/pgc/internal/stat/seasons` 提供 Season 统计数据，供非 gRPC 上游服务调用。
4. 统计数据优先从 Redisson（Redis 集群）和 Memcache 缓存返回，降低数据库读压力。
5. 支持 Season 系列（Series）统计聚合，将系列内所有 Season 的数据汇总后返回。

### 对外接口

#### HTTP Controller

| Controller | 路由前缀 | 方法 | 说明 |
|---|---|---|---|
| SeasonStatInternalRESTController | `/pgc/internal/stat` | GET `/seasons` | 按 season_ids 批量查询统计数据（最多 50 个） |

#### RPC Service

| 服务名 | Proto Module | 方法 | 说明 |
|---|---|---|---|
| StatServiceGrpc | `buf.bilibili.co/pgc/service.stat.v1` | `seasons` | 批量查询 Season 统计数据（最多 50 个） |
| StatServiceGrpc | `buf.bilibili.co/pgc/service.stat.v1` | `episodes` | 批量查询 Episode 统计数据（最多 50 个） |

### 核心直接下游

#### 依赖关系

#### 下游 RPC

本服务为统计数据只读服务，无下游 RPC 调用。

#### 外部 HTTP

无外部 HTTP 调用。

#### 数据存储

| 数据源 | 连接库 | 数据源 Bean | 用途 |
|---|---|---|---|
| MySQL `season`（`pgc_stat`） | fat-db | `StatDataSourceConfig` | 读取 Season/Episode 统计数据 |
| MySQL `season`（`pgc_stat`） | fat-db | `SeasonDataSourceConfig` | 读取 Season 系列关联信息 |
| Redisson `stat-service` | `pgc_common_redis` 集群 | `RedissonConfig` | 统计数据缓存（含直连和代理转发两种模式） |
| Memcache `fat-mc` | `172.22.33.31:12039` | — | 统计数据 L2 缓存 |

### 关键代码路径

| 功能 | 路径 |
|---|---|
| gRPC Controller（Season/Episode 统计） | `app/stat/service/src/main/java/pleiades/business/service/stat/controller/SeasonStatRPCController.java` |
| HTTP Controller（内部查询） | `app/stat/service/src/main/java/pleiades/business/service/stat/controller/SeasonStatInternalRESTController.java` |
| Season 统计业务逻辑 | `app/stat/service/src/main/java/pleiades/business/service/stat/module/stat/service/SeasonStatService.java` |
| Episode 统计业务逻辑 | `app/stat/service/src/main/java/pleiades/business/service/stat/module/stat/service/EpisodeStatService.java` |
| 缓存适配层 | `app/stat/service/src/main/java/pleiades/business/service/stat/utility/CacheAdapter.java` |
| Redisson 配置 | `app/stat/service/src/main/java/pleiades/business/service/stat/config/RedissonConfig.java` |
| 数据库 Mapper（Season 计数） | `app/stat/service/src/main/java/pleiades/business/service/stat/module/stat/mapper/SeasonCountMapper.java` |
| 数据库 Mapper（Episode 计数） | `app/stat/service/src/main/java/pleiades/business/service/stat/module/stat/mapper/EpCountMapper.java` |
| 应用配置 | `app/stat/service/src/main/resources/app.yml` |
| 环境配置 | `app/stat/service/src/main/resources/env.properties` |

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
