# ogv.ogv.ott-service

## 入口卡

- app_id：`ogv.ogv.ott-service`
- 服务名：OTT 大屏服务
- 入口属性：否
- 负责范围：向大屏客户端提供 OGV 内容、大屏专属推荐列表、排行榜及 Wild 无 sid 推荐、通过 HTTP 和 gRPC 双协议支持大屏端追番、Season、Episode、Pay、Player、Recommend、Rank 等多个下游 gRPC 服务，为大屏端定制化组装响应
- 业务范围：向大屏客户端提供 OGV 内容、大屏专属推荐列表、排行榜及 Wild 无 sid 推荐、通过 HTTP 和 gRPC 双协议支持大屏端追番、Season、Episode、Pay、Player、Recommend、Rank 等多个下游 gRPC 服务，为大屏端定制化组装响应、剧集系列关联查询，帮助大屏展示系列内各季关联关系
- 常见关键词：向大屏客户端提供 OGV 内容、大屏专属推荐列表、排行榜及 Wild 无 sid 推荐、通过 HTTP 和 gRPC 双协议支持大屏端追番、Season、Episode、Pay、Player、Recommend、Rank 等多个下游 gRPC 服务，为大屏端定制化组装响应、剧集系列关联查询，帮助大屏展示系列内各季关联关系
- 常见标识：`OttGrpc`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

OTT 大屏服务，为智能电视等大屏设备提供 OGV 内容的展示与交互能力，同时通过 gRPC 服务端（`OttGrpc`）向内部其他服务暴露推荐、排行、追番、详情页等核心功能。

#### 核心职责

1. 向大屏客户端提供 OGV 内容的详情页（View）数据，包含剧集、付费信息、播放信息等。
2. 提供大屏专属推荐列表（RecommendList）、排行榜（RankIndex / RankList）及 Wild 无 sid 推荐。
3. 通过 HTTP 和 gRPC 双协议支持大屏端追番的添加、删除与查询（FollowList）。
4. 聚合 Season、Episode、Pay、Player、Recommend、Rank 等多个下游 gRPC 服务，为大屏端定制化组装响应。
5. 提供剧集系列（Series）关联查询，帮助大屏展示系列内各季关联关系。

### 对外接口

#### HTTP Controllers

| Controller | 路径前缀 | 主要端点 |
|---|---|---|
| OttRESTController | `/pgc/ott/` | `GET /wild`（无 sid 推荐，按 page_type 区分首页/日本区） |
| FollowRESTController | `/pgc/ott/follow` | `POST /add`（追番）、`POST /del`（取消追番）（均需登录） |

#### RPC Services（gRPC 服务端）

| Service | 实现类 | 主要方法 |
|---|---|---|
| pgc.service.ott.Ott | OttRPCController | `recommendList`、`rankIndex`、`rankList`、`addFollow`、`deleteFollow`、`myFollow`、`view`、`seriesSeason`、`wildRecommendList` |

### 核心直接下游

#### 依赖关系

#### 下游 RPC（客户端）

| 服务 | 对应 RPCService 类 |
|---|---|
| pgc/service.season.season | SeasonRPCService |
| pgc/service.season.episode | EpisodeRPCService |
| pgc/service.media | MediaRPCService |
| pgc/service.follow | FollowRPCService |
| pgc/service.recommend | RecommendRPCService |
| pgc/service.rank | RankRPCService |
| pgc/service.pay / pay.config / pay.pack | PayRPCService |
| pgc/service.progress | ProgressRPCService |
| pgc/service.player | PlayerRPCService |
| pgc/service.stat.v1 | StatRpcService |
| tv/service | TvVipRPCService |
| account/service | AccountRPCService |
| community/interface.share | ShareV2RPCService / ShareCacheService |
| platform/interface.shorturl | ShortUrlService |

#### 外部 HTTP 客户端

| 客户端 | 用途 |
|---|---|
| share（`http.client.share`） | 分享链接生成 |

#### 数据存储

| 类型 | 说明 |
|---|---|
| Redis（双集群） | `redis.premiere`：首播状态缓存；`redis.bangumi`：番剧业务缓存 |
| Caffeine 本地缓存 | 推荐/排行等高频只读数据的进程内缓存 |

### 关键代码路径

```
app/ott/service/src/main/java/pleiades/app/ogv/ott/service/
├── controller/
│   ├── OttRESTController.java       # HTTP - Wild 推荐
│   ├── FollowRESTController.java    # HTTP - 追番
│   └── OttRPCController.java        # gRPC - 所有 RPC 方法
├── module/
│   ├── view/                        # 详情页组装（ViewService, SeasonBizService, PayBizService...）
│   ├── recommend/                   # 推荐服务（RecommendService）
│   ├── follow/                      # 追番服务（FollowService）
│   ├── series/                      # 系列服务（SeriesService）
│   ├── rpc/                         # 下游 gRPC 客户端封装
│   ├── limit/                       # 内部限流（InternalLimiter）
│   └── http/                        # 外部 HTTP 客户端
├── config/                          # 缓存、MVC 配置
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
