# ogv.ogv.media-servant

## 入口卡

- app_id：`ogv.ogv.media-servant`
- 服务名：媒资增强服务
- 入口属性：否
- 负责范围：媒资基础信息、榜单数据，包括榜单创建/更新/删除、榜单条目及权重管理、榜单推荐媒资管理、集成猫眼电影数据，提供猫眼数据查询、媒资/稿件黑名单管理、媒资统计信息更新及推送屏蔽、媒资与外部平台
- 业务范围：媒资基础信息、榜单数据，包括榜单创建/更新/删除、榜单条目及权重管理、榜单推荐媒资管理、集成猫眼电影数据，提供猫眼数据查询、媒资/稿件黑名单管理、媒资统计信息更新及推送屏蔽、媒资与外部平台、消费 Databus 消息，并向下游发布榜单事件
- 常见关键词：媒资基础信息、榜单数据，包括榜单创建/更新/删除、榜单条目及权重管理、榜单推荐媒资管理、集成猫眼电影数据，提供猫眼数据查询、媒资/稿件黑名单管理、媒资统计信息更新及推送屏蔽、媒资与外部平台、消费 Databus 消息，并向下游发布榜单事件
- 常见标识：`app_id`、`season`、`HTTP`、`gRPC`、`discovery_grpc_port`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

媒资增强服务（media-servant）是 OGV 媒资体系中负责媒资写操作与增强查询的内部 Servant。它对上游的番剧/OGV 管理端提供 HTTP 管理接口，对其他微服务提供 gRPC 接口，承载媒资基础信息的 CRUD、榜单管理、猫眼（Maoyan）数据集成、外部平台关系维护等核心业务。

#### 核心职责

- 提供媒资基础信息（BiliMedia）的增删改查，包括别名、属性、多资源、参与人、上架信息等完整生命周期管理。
- 维护榜单（Rank）数据，包括榜单创建/更新/删除、榜单条目及权重管理、榜单推荐媒资管理。
- 集成猫眼（Maoyan）电影数据，提供猫眼数据查询、媒资/稿件黑名单管理、媒资统计信息更新及推送屏蔽。
- 维护媒资与外部平台的关联关系（MediaPlatformRelationship），包括版权绑定回调处理、短剧备案号绑定。
- 消费 Databus 消息（媒资变更 binlog、主版权结果），并向下游发布榜单事件（MediaRankEvent）。

### 对外接口

#### HTTP Controller

| Controller | 路由前缀 | 主要功能 |
|---|---|---|
| MediaHttpController | /pgc/admin/media | ES 数据查询、榜单缓存清理与修复、外部平台关系查询、媒资新老写入、MQ 消息手动触发、OA 审核回调、OTT 同步、媒资风格管理、翻译提交/查询 |

#### RPC Service（gRPC）

| Controller | gRPC 服务 | 主要功能 |
|---|---|---|
| MediaRpcController | pgc.servant.media.Media | 媒资基础信息 CRUD、别名管理、属性管理、多资源管理、参与人管理、产品信息、上架信息、变更工单、外部平台媒资信息等完整媒资管理接口 |
| MaoyanRpcController | pgc.servant.media.Maoyan | 猫眼电影数据查询、媒资/稿件黑名单增删、媒资统计信息更新、推送事件发送、推送屏蔽 |
| RankRpcController | pgc.servant.media.Rank | 榜单 CRUD、榜单媒资增删改、稿件黑名单操作、权重管理、推荐媒资/稿件查询、预览 MID 管理 |

#### 内部 Facade（非直接对外）

| Facade | 说明 |
|---|---|
| MediaFacade | 媒资业务逻辑门面，供 MediaRpcController 和 MediaHttpController 使用 |
| MaoyanFacade | 猫眼业务逻辑门面，供 MaoyanRpcController 使用 |
| RankFacade | 榜单业务逻辑门面，供 RankRpcController 和 MediaHttpController 使用 |

### 核心直接下游

#### 依赖关系

#### 下游 RPC（调用方）

| 服务 app_id | 用途 |
|---|---|
| ogv.season.servant | Season Servant，查询剧集/季度信息 |

#### 外部 HTTP 客户端

| 客户端 key | 地址/用途 |
|---|---|
| wormhole | uat-wormhole.bilibili.co，工单系统 |
| search | uat-api.bilibili.co，搜索服务 |
| upload | uat-api.bilibili.co，上传服务 |
| manager | uat-manager.bilibili.co，管理端 |
| weixin | qyapi.weixin.qq.com，企业微信通知 |
| hrcore | hrcore.bilibili.co，HR 核心系统 |
| account | 账号服务 |
| statsPerform | api.performfeeds.com，体育数据（Stats Perform） |

#### 数据存储

| 存储 | 数据库/集群 | 说明 |
|---|---|---|
| MySQL | ogv_media（ogv_media_dbs） | OGV 媒资主库 |
| MySQL | pgc_media（pgc_media_dbs） | PGC 媒资旧库 |
| MySQL | bili2_platform（season_dbs） | 番剧平台库（bangumi master/slave） |
| MySQL | pgc_review（review_dbs） | 审核库 |
| Redis Cluster | pgc_common_redis | 缓存（Shredis + Jedis） |
| Databus（消费） | Ogv-text-property-result-T | 主版权文字属性结果 |
| Databus（消费） | Ogv-Media-New-T | 媒资变更 binlog |
| Databus（发布） | MediaRankEvent-Uat-T | 榜单事件 |

### 关键代码路径

```
app/season/media-servant/src/main/java/pleiades/business/servant/media/
├── facade/
│   ├── MediaHttpController.java     # HTTP 管理接口
│   ├── MediaRpcController.java      # gRPC Media 服务实现
│   ├── MediaFacade.java             # 媒资业务门面
│   ├── MaoyanRpcController.java     # gRPC Maoyan 服务实现
│   ├── MaoyanFacade.java            # 猫眼业务门面
│   ├── RankRpcController.java       # gRPC Rank 服务实现
│   └── RankFacade.java              # 榜单业务门面
├── service/
│   └── bili/                        # 核心业务服务
│       ├── core/BiliMediaBaseService.java
│       └── biz/BiliRankService.java
├── integration/
│   └── rpc/                         # 下游 RPC 封装
│       ├── SeasonServantRpcIntegration.java
│       └── ProductionServantRpcIntegration.java
├── processor/consumer/              # Databus 消息监听
└── Application.java
```

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
