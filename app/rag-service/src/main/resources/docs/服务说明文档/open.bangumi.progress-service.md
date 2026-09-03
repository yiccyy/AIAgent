# open.bangumi.progress-service

## 入口卡

- app_id：`open.bangumi.progress-service`
- 服务名：播放进度服务
- 入口属性：否
- 负责范围：通过 gRPC 提供按 mid 或 buvid 查询多 season 播放进度、最近观看列表、进度档案、进度数据持久化至 Taishan KV 存储、最近观看记录存储于独立 Redis Cluster，使用 Redisson 做分布式锁、通过内部 REST 接口供内部服务 HTTP 调用
- 业务范围：通过 gRPC 提供按 mid 或 buvid 查询多 season 播放进度、最近观看列表、进度档案、进度数据持久化至 Taishan KV 存储、最近观看记录存储于独立 Redis Cluster，使用 Redisson 做分布式锁、通过内部 REST 接口供内部服务 HTTP 调用、定期任务从 season.service 同步可用 season 白名单，过滤进度数据
- 常见关键词：通过 gRPC 提供按 mid 或 buvid 查询多 season 播放进度、最近观看列表、进度档案、进度数据持久化至 Taishan KV 存储、最近观看记录存储于独立 Redis Cluster，使用 Redisson 做分布式锁、通过内部 REST 接口供内部服务 HTTP 调用、定期任务从 season.service 同步可用 season 白名单，过滤进度数据
- 常见标识：`discoverygrpcport=9001`、`byMid`、`profileByMid`、`/pgc/internal/progress/by-mid`、`FilterSeasonTask`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

播放进度服务，负责存储和查询 OGV 用户的番剧播放进度与最近观看记录。同时通过内部 HTTP 接口暴露进度查询能力，并通过 gRPC 对内提供进度读取和写入接口。

#### 核心职责

- 通过 gRPC 提供按 mid 或 buvid 查询多 season 播放进度（`byMid`）、最近观看列表（`recentWatch`）、进度档案（`profileByMid`）
- 进度数据持久化至 Taishan KV 存储（table: `ogv_progress`）
- 最近观看记录存储于独立 Redis Cluster（`recent-watch`），使用 Redisson 做分布式锁
- 通过内部 REST 接口（`/pgc/internal/progress/by-mid`）供内部服务 HTTP 调用
- 定期任务（`FilterSeasonTask`）从 season.service 同步可用 season 白名单，过滤进度数据

### 对外接口

#### HTTP Controller

| Controller | 路由 | 主要功能 |
|-----------|------|---------|
| `ProgressRestController` | `GET /pgc/internal/progress/by-mid` | 按 mid 批量查询 season 进度（内部接口，最多 50 个 season） |

#### RPC Service

| Controller | Proto Service | 主要方法 |
|-----------|--------------|---------|
| `ProgressRPCController` | `com.bapis.pgc.service.progress.ProgressGrpc` | `byMid`（按 mid/buvid 批量查进度）、`recentWatch`（最近观看）、`profileByMid`（进度档案）、`create`（历史记录写入，当前为空实现） |

### 核心直接下游

#### 依赖关系

#### 下游 RPC

| 服务名 | Proto | 用途 |
|-------|-------|------|
| `season.service` | `SeasonGrpc` | 分页拉取 season 简要信息，用于 season 过滤白名单维护 |
| `community.service.history` | `HistoryGrpc` | 批量查询 community 播放进度（pgc 业务），异步合并结果 |

#### 外部 HTTP

| 名称 | Host | 用途 |
|------|------|------|
| `open` | `http://uat-open.bilibili.co` | 开放平台接口 |
| `msm` | `http://uat-api.bilibili.co` | 主站接口 |

#### 数据存储

| 类型 | 标识 | 说明 |
|------|------|------|
| Taishan（KV） | `ogv_progress`（token: `ogv_progress`） | 进度数据主存储 |
| Redis Cluster | `uat-redis`（`recent-watch`，3 节点） | 最近观看记录存储 |
| Redisson（Redis Cluster） | `pgc_common_redis`（`progress` 配置） | 分布式锁 |
| infoc | `log/recordio/data.log` | 行为埋点上报 |

### 关键代码路径

- gRPC 入口：`pleiades/business/service/progress/controller/ProgressRPCController.java`
- HTTP 内部接口：`pleiades/business/service/progress/controller/ProgressRestController.java`
- 进度核心逻辑：`pleiades/business/service/progress/module/service/ProgressService.java`
- Taishan 操作：`pleiades/business/service/progress/module/service/TaiShanService.java`
- Season 过滤任务：`pleiades/business/service/progress/task/FilterSeasonTask.java`
- community.service.history RPC：`pleiades/business/service/progress/module/rpc/HistoryRPCService.java`
- season.service RPC：`pleiades/business/service/progress/module/rpc/SeasonRPCService.java`
- 配置文件：`src/main/resources/app.yml`

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
