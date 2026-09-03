# open.bangumi.media-service

## 入口卡

- app_id：`open.bangumi.media-service`
- 服务名：媒资基础服务
- 入口属性：部分
- 负责范围：媒资卡片、详情、枚举、风格、出品方等基础信息、索引条件查询与全文搜索，支持 C 端番剧索引页、角色信息查询，包括按角色 ID 和 OID 关联查询、榜单 C 端查询
- 业务范围：媒资卡片、详情、枚举、风格、出品方等基础信息、索引条件查询与全文搜索，支持 C 端番剧索引页、角色信息查询，包括按角色 ID 和 OID 关联查询、榜单 C 端查询、消费 Databus 媒资变更消息，用于维护内部缓存或二级数据
- 常见关键词：媒资卡片、详情、枚举、风格、出品方等基础信息、索引条件查询与全文搜索，支持 C 端番剧索引页、角色信息查询，包括按角色 ID 和 OID 关联查询、榜单 C 端查询、消费 Databus 媒资变更消息，用于维护内部缓存或二级数据
- 常见标识：`app_id`、`season`、`HTTP`、`gRPC`、`ID`、`OID`
- 首查判断：用户描述命中 媒资基础服务 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

媒资基础服务（media-service）是 OGV/番剧媒资体系的查询侧核心 Service，对外提供媒资基础信息的 gRPC 查询接口（Cards、Styles、Producers、Enums 等），以及搜索索引条件查询、角色信息查询、榜单 C 端查询等能力。同时暴露少量 HTTP 内部接口用于运维辅助。

#### 核心职责

- 提供媒资卡片、详情、枚举、风格、出品方等基础信息的 gRPC 批量/单条查询，是番剧/OGV 各下游服务的媒资数据来源。
- 提供索引条件查询与全文搜索（indexCondition / indexSearch / titleSearch），支持 C 端番剧索引页。
- 提供角色（Character）信息查询，包括按角色 ID 和 OID 关联查询。
- 提供榜单 C 端查询（按月份发布时间、批量查询、App 端榜单聚合查询）。
- 消费 Databus 媒资变更消息（Ogv-Media-New-T），用于维护内部缓存或二级数据。

### 对外接口

#### HTTP Controller

| Controller | 路由前缀 | 主要功能 |
|---|---|---|
| MediaHttpController | /media | ES 数据查询（内部运维）、媒资卡片批量查询辅助 |

#### RPC Service（gRPC）

| Controller | gRPC 服务 | 主要功能 |
|---|---|---|
| MediaRPCController | pgc.service.media.Media | 媒资 Cards/Info/Detail/Enums/Styles/Producers 查询、条件搜索、人物详情、多资源查询、关系校验、标签别名查询、体育比赛数据查询 |
| CharacterRpcController | pgc.service.media.Character | 角色信息批量查询（infos/infosV2）、角色与 OID 关联查询、按剧集查角色 |
| IndexRpcController | pgc.service.media.Index | 番剧搜索索引条件查询（indexCondition）、索引搜索（indexSearch）、标题搜索（titleSearch） |
| RankRpcController | pgc.servant.media.Rank（读） | 榜单发布时间查询、批量榜单查询、App 端榜单查询 |

### 核心直接下游

#### 依赖关系

#### 下游 RPC（调用方）

该服务为纯查询服务，不主动调用其他微服务的 RPC（RPC 依赖记录在 app.yml 中的下游调用实现）。

#### 外部 HTTP 客户端

| 客户端 key | 地址/用途 |
|---|---|
| index | uat-api.bilibili.co，索引/搜索接口 |
| msm | 消息服务 |
| location | 地理位置服务 |
| es-search | ES 搜索代理 |

#### 数据存储

| 存储 | 数据库/集群 | 说明 |
|---|---|---|
| MySQL | pgc_media（media cluster） | PGC 媒资主库 |
| MySQL | ogv_media（ogv_media_dbs） | OGV 媒资库 |
| Memcache | ttttt（172.22.33.31:12039） | 媒资缓存 |
| Redis Cluster | pgc_common_redis | 应用缓存（appId: open.bangumi.media-service） |
| Databus（消费） | Ogv-Media-New-T | 媒资变更事件 |
| Elasticsearch | 通过 es-search HTTP 客户端访问 | 媒资搜索索引 |

### 关键代码路径

```
app/season/media-service/src/main/java/pleiades/business/service/media/
├── controller/
│   ├── MediaHttpController.java       # HTTP 运维接口
│   ├── MediaRPCController.java        # gRPC Media 查询服务实现
│   ├── CharacterRpcController.java    # gRPC Character 服务实现
│   ├── IndexRpcController.java        # gRPC Index 搜索服务实现
│   └── RankRpcController.java         # gRPC Rank C 端查询服务实现
├── service/
│   ├── MediaService.java              # 媒资核心查询服务
│   ├── CharacterService.java          # 角色信息服务
│   ├── IndexService.java              # 索引搜索服务
│   └── ogv/BiliRankService.java       # 榜单查询服务
├── http/
│   ├── HttpService.java               # HTTP 外部服务封装
│   └── EsSearchClient.java            # ES 搜索客户端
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
