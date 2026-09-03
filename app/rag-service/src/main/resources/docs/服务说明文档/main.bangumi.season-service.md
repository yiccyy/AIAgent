# main.bangumi.season-service

## 入口卡

- app_id：`main.bangumi.season-service`
- 服务名：番剧/OGV 核心数据服务，同时暴露 HTTP REST 接口和 gRPC 接口，提供 Season、Episode、Rank、Playlist、Index 等核心业务数据的读写与缓存管理能力
- 入口属性：是
- 负责范围：Season / Episode / Playlist / Rank / Index 等核心业务数据的 gRPC 查询接口、HTTP REST 接口供内部管理系统与特殊场景调用、多级缓存，提供缓存刷新与预热 REST 接口、承载活动数据
- 业务范围：Season / Episode / Playlist / Rank / Index 等核心业务数据的 gRPC 查询接口、HTTP REST 接口供内部管理系统与特殊场景调用、多级缓存，提供缓存刷新与预热 REST 接口、承载活动数据、开启 BBR 限流策略保障稳定性
- 常见关键词：Season / Episode / Playlist / Rank / Index 等核心业务数据的 gRPC 查询接口、HTTP REST 接口供内部管理系统与特殊场景调用、多级缓存，提供缓存刷新与预热 REST 接口、承载活动数据、开启 BBR 限流策略保障稳定性
- 常见标识：`app_id`、`main.bangumi.season-service`、`season`、`HTTP`、`gRPC`、`pleiades.business.service.season`、`Season`、`Episode`
- 首查判断：用户描述命中 番剧/OGV 核心数据服务，同时暴露 HTTP REST 接口和 gRPC 接口，提供 Season、Episode、Rank、Playlist、Index 等核心业务数据的读写与缓存管理能力 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

番剧/OGV 核心数据服务，同时暴露 HTTP REST 接口和 gRPC 接口，提供 Season、Episode、Rank、Playlist、Index 等核心业务数据的读写与缓存管理能力，是 gateway 和 manager 的主要数据依赖。

#### 核心职责

- 提供 Season / Episode / Playlist / Rank / Index 等核心业务数据的 gRPC 查询接口
- 提供 HTTP REST 接口供内部管理系统与特殊场景调用
- 管理多级缓存（Memcache + Redis），提供缓存刷新与预热 REST 接口
- 承载活动（Activity）数据的 RPC 服务
- 开启 BBR 限流策略保障稳定性

### 对外接口

#### HTTP 接口

| Controller | 说明 |
|-----------|------|
| SeasonRESTController | Season 数据 REST 接口（供内部调用） |
| CacheRESTController | 缓存管理接口（刷新、预热、查询缓存状态） |
| InternalHelperController | 内部辅助接口（调试、数据修正等） |

#### RPC 接口

| Service | 说明 |
|---------|------|
| SeasonRPCController | Season 核心数据 gRPC 接口 |
| SeasonV2RpcController | Season 数据 gRPC V2 版本接口 |
| EpisodeRPCController | 分集数据 gRPC 接口 |
| RankRPCController | 排行榜数据 gRPC 接口 |
| IndexRpcController | 索引/首页数据 gRPC 接口 |
| PlaylistRpcController | 播单数据 gRPC 接口 |
| ActivityRPCController | 活动数据 gRPC 接口 |

### 核心直接下游

#### 依赖关系

#### 下游 RPC 服务

- `deepblue.translater.trans-service` — 翻译服务（callTimeout: 50ms，app.yml 中配置）

#### 外部 HTTP 服务

- `uat-open.bilibili.co` — 开放平台
- `uat-api.bilibili.co` — 内部 API（地理位置等）

#### 数据存储

- MySQL：
  - `bili2_platform`（season 库，主库，Season/Episode 核心业务数据）
  - `pgc_media`（media 库，媒资数据）
  - `pgc_operation`（operation 库，运营数据）
  - `pgc_stat`（stat 库，统计数据）
- Redis：`pgc_common_redis` 集群（redisson season / season-proxy-less 两个连接池）；common 集群
- Memcache：`uat` 集群
- Kafka：无（本服务不直接生产/消费消息）

### 关键代码路径

- `src/main/java/pleiades/business/service/season/controller/` — HTTP REST 及 gRPC Controller 层
- `src/main/java/pleiades/business/service/season/service/` — 核心业务逻辑层
- `src/main/java/pleiades/business/service/season/dao/` — 数据访问层（MySQL / Redis / Memcache）
- `src/main/java/pleiades/business/service/season/integration/` — 下游 RPC / HTTP 调用封装
- `src/main/resources/application-localProperties.yml` — 主配置（数据库、Redis、RPC、HTTP 客户端、限流）

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

| 日期 | 更新内容 |
|------|---------|
| 2026-03-12 | 初始生成 |

> 本文件由 Claude Code 自动生成，最后更新：2026-03-12。应用发生迭代后请同步更新本文件。
