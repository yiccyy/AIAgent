# open.bangumi.operation-service

## 入口卡

- app_id：`open.bangumi.operation-service`
- 服务名：运营模块内容配置 Service
- 入口属性：是
- 负责范围：运营位/模块管理：维护运营位、运营模块和运营页的配置数据，支持版本控制和分类缓存清理、模块动态化：管理模块 ID 与前端 VO 卡片类型的映射关系及数据源配置，通过 gRPC供网关侧实时查询、活动与字典服务：维护 Season 级活动信息及各类字典/白名单数据，通过 gRPC 向社区服务和下游网关暴露、Databus 发布：向 PgcOperationCTR-T 发布运营位点击率数据，向 Channel-T 发布频道变更事件
- 业务范围：运营位/模块管理：维护运营位、运营模块和运营页的配置数据，支持版本控制和分类缓存清理、模块动态化：管理模块 ID 与前端 VO 卡片类型的映射关系及数据源配置，通过 gRPC供网关侧实时查询、活动与字典服务：维护 Season 级活动信息及各类字典/白名单数据，通过 gRPC 向社区服务和下游网关暴露、Databus 发布：向 PgcOperationCTR-T 发布运营位点击率数据，向 Channel-T 发布频道变更事件、缓存管理：通过 CacheNotifyController 接收 Binlog 回调，精准清理运营位/模块/自定义规则的本地缓存
- 常见关键词：运营位/模块管理：维护运营位、运营模块和运营页的配置数据，支持版本控制和分类缓存清理、模块动态化：管理模块 ID 与前端 VO 卡片类型的映射关系及数据源配置，通过 gRPC供网关侧实时查询、活动与字典服务：维护 Season 级活动信息及各类字典/白名单数据，通过 gRPC 向社区服务和下游网关暴露、Databus 发布：向 PgcOperationCTR-T 发布运营位点击率数据，向 Channel-T 发布频道变更事件、缓存管理：通过 CacheNotifyController 接收 Binlog 回调，精准清理运营位/模块/自定义规则的本地缓存
- 常见标识：`toperationmodule`、`ModuleDynamicGrpc`、`CacheNotifyController`
- 首查判断：用户描述命中 运营模块内容配置 Service 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

运营模块内容配置 Service，负责 OGV 运营位（OperationItem）、运营模块（OperationModule）、运营页（OperationPage）、运营 Tab、活动（Activity）、字典（Dict）、自定义规则（CustomRule）、播放列表（Playlist）、标签（Tag）等元数据的读写管理。同时通过 gRPC 向下游网关（如 app-gateway）提供运营位查询、AB 实验、动画、频道社区字典等服务。支持模块动态化（Module Dynamic）配置，将模块 ID 与前端 VO 卡片类型动态映射。

#### 核心职责

1. **运营位/模块管理**：维护运营位（`t_operation_item`）、运营模块（`t_operation_module`）和运营页的配置数据，支持版本控制和分类缓存清理。
2. **模块动态化（Module Dynamic）**：管理模块 ID 与前端 VO 卡片类型的映射关系及数据源配置，通过 gRPC（`ModuleDynamicGrpc`）供网关侧实时查询。
3. **活动与字典服务**：维护 Season 级活动信息（Activity）及各类字典/白名单数据（`DictService`），通过 gRPC 向社区服务和下游网关暴露。
4. **Databus 发布**：向 `PgcOperationCTR-T` 发布运营位点击率数据，向 `Channel-T` 发布频道变更事件。
5. **缓存管理**：通过 `CacheNotifyController` 接收 Binlog 回调，精准清理运营位/模块/自定义规则的本地缓存。

### 对外接口

#### HTTP Controller

| Controller | 路由前缀 | 说明 |
|---|---|---|
| CacheNotifyController | `/pgc/internal/operation/cache/notify` | 接收 Binlog 推送，清理 `t_operation_item`、`t_custom_rule`、`t_operation_module` 等表对应的内存缓存 |
| OperationRESTController | `/pgc/internal/operation` | 内部 HTTP：字典包含查询（`/dict/contains`、`/dict/list`）、Season 活动信息查询（`/activity/info`） |
| ModuleDynamicRestController | `/pgc/internal/operation/dynamic` | 模块动态化管理：模块与 VO 映射关系的增删改查（`/vo/relation/add`、`/vo/relation/addList` 等） |
| ModuleDynamicSourceController | `/pgc/internal/operation/dynamic` | 模块动态化数据源管理：数据源配置的增删改查（`/source/add` 等） |
| ModuleDynamicPageRestController | `/pgc/internal/operation/dynamic` | 模块动态化页面维度配置管理 |

#### gRPC Service

| Controller | proto service | 说明 |
|---|---|---|
| OperationRpcController | `com.bapis.pgc.service.operation.OperationGrpc` | 运营位核心 gRPC：黑名单、字典、运营 Item/Page/Tab 查询、播放列表、AB 实验、动画、自定义规则等 |
| ModuleDynamicRpcController | `com.bapis.pgc.service.operation.dynamic.ModuleDynamicGrpc` | 模块动态化 gRPC：`moduleVoRelationList`（按 pageId/moduleId 查询 VO 映射关系） |
| CommunityRpcController | `com.bapis.pgc.service.operation.community.CommunityGrpc` | 社区字典 gRPC：`dictList`（返回社区白名单 OID 列表） |

### 核心直接下游

#### 依赖关系

#### 下游 RPC（`rpc.client`）

| 服务 app_id | 用途 |
|---|---|
| `datacenter.abserver-service.abserver-service` | 可选，AB 实验服务 |

#### 外部 HTTP（`http.client`）

| 客户端 key | 用途 |
|---|---|
| `msm` | MSM 消息服务（key/secret 配置，host 待环境变量填充） |
| `tagInternal` | 内部标签服务 |

#### Databus 发布 Topic

| Topic | Group | 用途 |
|---|---|---|
| `PgcOperationCTR-T` | `PgcOperationCTR-OpenBangumi-P` | 运营位 CTR 数据上报 |
| `Channel-T` | `Channel-OpenBangumi-P` | 频道变更事件发布 |

#### 数据存储

| 类型 | 标识 | 说明 |
|---|---|---|
| MySQL (master/slave) | `10.150.19.29:3308/pgc_operation` | 运营配置核心数据库（与 operation-servant 共库） |
| Redis | cluster: `common`，`10.150.15.26:7219,7220` / `10.150.15.48:7216` | 运营位/模块缓存 |
| Memcache | cluster: `core`，`10.150.17.43:12008` | 轻量级运营缓存 |
| Redis (Redisson) | cluster: `pgc_common_redis` | 分布式锁 |
| Infoc | `log/recordio/data.log` | 数据上报日志 |

### 关键代码路径

```
app/operation/service/src/main/java/pleiades/business/service/operation/
├── controller/
│   ├── OperationRpcController.java         # 运营位核心 gRPC 实现
│   ├── ModuleDynamicRpcController.java     # 模块动态化 gRPC 实现
│   ├── CommunityRpcController.java         # 社区字典 gRPC 实现
│   ├── CacheNotifyController.java          # Binlog 缓存清理回调
│   ├── OperationRESTController.java        # 内部 HTTP（字典 / 活动）
│   ├── ModuleDynamicRestController.java    # 模块动态化 HTTP 管理
│   ├── ModuleDynamicSourceController.java  # 数据源配置 HTTP 管理
│   └── ModuleDynamicPageRestController.java
├── module/
│   ├── operation/service/
│   │   ├── OperationService.java           # 运营位查询核心逻辑
│   │   ├── OperationPageService.java
│   │   ├── OperationTabService.java
│   │   ├── OperationAnimateService.java
│   │   ├── ModuleDynamicService.java       # 模块动态化 VO 映射管理
│   │   └── ModuleDynamicSourceService.java
│   ├── activity/service/ActivityService.java
│   ├── dict/service/DictService.java
│   ├── custom/service/CustomRuleService.java
│   ├── playlist/dao/PlaylistDao.java
│   ├── tag/service/TagService.java
│   └── rpc/                               # 下游 RPC 客户端封装
│       ├── SeasonRpcService.java
│       ├── EpisodeRpcService.java
│       ├── ArchiveRpcService.java
│       └── ActivityGRpcService.java
└── config/AppProperties.java              # 应用配置属性绑定
```

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-12。应用发生迭代后请同步更新本文件。
