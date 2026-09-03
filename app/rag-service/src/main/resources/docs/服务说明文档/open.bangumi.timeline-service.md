# open.bangumi.timeline-service

## 入口卡

- app_id：`open.bangumi.timeline-service`
- 服务名：番剧时间轴 gRPC 服务
- 入口属性：是
- 负责范围：对外提供 TimelineService gRPC 接口，支持按时间范围、剧集类型查询番剧时间轴、在线番剧及近期更新列表、对外提供 DelayService gRPC 接口，查询指定时间范围内、读取 MySQL及 Memcache 维护、SVIP 分组、延播数据聚合等高级查询选项
- 业务范围：对外提供 TimelineService gRPC 接口，支持按时间范围、剧集类型查询番剧时间轴、在线番剧及近期更新列表、对外提供 DelayService gRPC 接口，查询指定时间范围内、读取 MySQL及 Memcache 维护、SVIP 分组、延播数据聚合等高级查询选项
- 常见关键词：对外提供 TimelineService gRPC 接口，支持按时间范围、剧集类型查询番剧时间轴、在线番剧及近期更新列表、对外提供 DelayService gRPC 接口，查询指定时间范围内、读取 MySQL及 Memcache 维护、SVIP 分组、延播数据聚合等高级查询选项
- 常见标识：`app_id`、`season`、`gRPC`、`HTTP`、`discovery_grpc_port`、`RPC`、`Memcache`、`wid`
- 首查判断：用户描述命中 番剧时间轴 gRPC 服务 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

番剧时间轴 gRPC 服务，提供番剧/影视更新时间表查询、延播信息查询及近期更新剧集列表能力，供客户端、网关等下游通过 RPC 调用消费。

#### 核心职责

- 对外提供 `TimelineService` gRPC 接口，支持按时间范围、剧集类型查询番剧时间轴（更新计划）、在线番剧及近期更新列表。
- 对外提供 `DelayService` gRPC 接口，查询指定时间范围内的延播番剧列表。
- 读取 MySQL（bili2_platform）及 Memcache 维护的时间轴数据，按配置的 wid（专区 ID）进行频道隔离。
- 支持 SVIP 分组、延播数据聚合等高级查询选项（`needDelay`、`needSvipGroup` 参数）。

### 对外接口

#### HTTP Controller 表格

无 HTTP Controller。

#### RPC Service 表格

| gRPC Service | 实现类 | 主要方法 |
|---|---|---|
| `pgc.service.timeline.TimelineService` | `TimelineRpcController` | `online`（在线番剧列表）、`timeline`（时间轴查询）、`recentUpdate`（近期更新剧集） |
| `pgc.service.timeline.DelayService` | `DelayRpcController` | `list`（延播列表查询） |

### 核心直接下游

#### 依赖关系

#### 下游 RPC 调用

无（纯数据服务，不依赖其他 RPC 服务）。

#### 外部 HTTP 调用

无。

#### 数据存储

| 类型 | 标识 | 数据库/集群 |
|---|---|---|
| MySQL | `season` | bili2_platform（cluster: test-mysql） |
| Memcache | — | 172.22.33.31:12039（cluster: test-mc） |

### 关键代码路径

```
app/season/timeline-service/src/main/java/pleiades/app/service/timeline/
├── controller/
│   ├── TimelineRpcController.java      # TimelineService gRPC 实现（online/timeline/recentUpdate）
│   └── DelayRpcController.java         # DelayService gRPC 实现（list）
├── module/
│   ├── timeline/service/
│   │   ├── TimelineService.java        # 时间轴业务逻辑
│   │   ├── OnlineService.java          # 在线番剧业务逻辑
│   │   └── EpisodeDelayService.java    # 延播业务逻辑
│   └── season/model/TimelineSeason.java # 时间轴剧集数据模型
└── src/main/resources/
    ├── app.yml                         # 数据库、Memcache、wid 配置（注意：非 application.yml）
    └── env.properties                  # 环境变量（app_id, grpc_port, zone 等）
```

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
