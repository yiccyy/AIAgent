# open.bangumi.web-gateway

## 入口卡

- app_id：`open.bangumi.web-gateway`
- 服务名：Web 端番剧网关
- 入口属性：是
- 负责范围：为 Web 前端提供番剧追番全流程接口：追番状态查询、添加/删除、批量操作、追番列表、影院追番等、Season 核心数据，提供分区、卡片信息、数据统计、补充信息、预售状态等端点、Web 端时间表接口，支持多种类型、多时间跨度及 V2 协议，并暴露在线数据、Web 端排行榜、推荐、综艺频道页面数据
- 业务范围：为 Web 前端提供番剧追番全流程接口：追番状态查询、添加/删除、批量操作、追番列表、影院追番等、Season 核心数据，提供分区、卡片信息、数据统计、补充信息、预售状态等端点、Web 端时间表接口，支持多种类型、多时间跨度及 V2 协议，并暴露在线数据、Web 端排行榜、推荐、综艺频道页面数据、通过 gRPC 服务端向内部服务提供"番剧热门"数据、集成 A/B 实验、TaiShan KV 存储、OGV Session 数据串联、i18n 国际化能力
- 常见关键词：为 Web 前端提供番剧追番全流程接口：追番状态查询、添加/删除、批量操作、追番列表、影院追番等、Season 核心数据，提供分区、卡片信息、数据统计、补充信息、预售状态等端点、Web 端时间表接口，支持多种类型、多时间跨度及 V2 协议，并暴露在线数据、Web 端排行榜、推荐、综艺频道页面数据、通过 gRPC 服务端向内部服务提供"番剧热门"数据、集成 A/B 实验、TaiShan KV 存储、OGV Session 数据串联、i18n 国际化能力
- 常见标识：`app_id`、`HTTP`、`gRPC`、`Season`、`WebGatewayRpcController`
- 首查判断：用户描述命中 Web 端番剧网关 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

Web 端番剧网关，为 bilibili.com PC/H5 Web 页面提供完整的 OGV 内容接口，涵盖追番、剧集详情、时间表、排行榜、推荐、位置限制、赞助商、播放列表、综艺等功能，同时通过 gRPC 服务端向内部服务暴露"番剧热门"聚合数据。

#### 核心职责

1. 为 Web 前端提供番剧追番全流程接口：追番状态查询、添加/删除、批量操作、追番列表、影院追番等。
2. 聚合 Season 核心数据，提供分区（Section）、卡片信息（Cards）、数据统计（Stat）、补充信息（SupplyInfo）、预售状态等端点。
3. 提供 Web 端时间表（Timeline）接口，支持多种类型、多时间跨度及 V2 协议，并暴露在线数据。
4. 提供 Web 端排行榜、推荐、综艺频道（Variety Feed）页面数据。
5. 通过 gRPC 服务端（WebGatewayRpcController）向内部服务提供"番剧热门"数据（`bangumiHot`）。
6. 集成 A/B 实验（exp-sdk）、TaiShan KV 存储、OGV Session 数据串联、i18n 国际化能力。

### 对外接口

#### HTTP Controllers

| Controller | 路径前缀 | 主要端点 |
|---|---|---|
| FollowController | `/pgc/web/follow` | `GET /status`、`POST /add`、`POST /del`、`POST /batch/add`、`GET /list`、`GET /cinema`、`POST /status/update` |
| SeasonController | `/pgc/web/season` | `GET /section`、`GET /cards`、`GET /stat`、`GET /supply/info`、`GET /supply/infos`、`GET /presell/status`、`GET /home/top` |
| TimeLineController | `/pgc/web/timeline` | `GET /`（时间表）、`GET /oldPage`、`GET /v2`、`GET /online`、`GET /xiaomi` |
| RankController | — | 排行榜接口 |
| RecommendController | — | 推荐列表接口 |
| PlaylistController | — | 播放列表接口 |
| VarietyController | — | 综艺频道 Feed 接口 |
| LocationController | — | 地区限制查询 |
| SponsorController | — | 赞助商排行、用户列表 |
| RedirectController | — | 旧路径跳转兼容 |

#### RPC Services（gRPC 服务端）

| Service | 实现类 | 主要方法 |
|---|---|---|
| pgc.gateway.web.Web | WebGatewayRpcController | `bangumiHot`（番剧热门聚合） |

### 核心直接下游

#### 依赖关系

#### 下游 RPC（客户端）

| 服务 | 对应 RPCService 类 |
|---|---|
| pgc/service.season.episode | EpisodeService |
| pgc/service.follow | FollowService |
| pgc/service.recommend | RecommendRPCService |
| pgc/service.rank | CardRankRPCService |
| pgc/service.stat.v1 | StatRpcService |
| pgc/service.progress | ProgressService |
| pgc/service.pay | PayRpcService |
| pgc/service.operation | OperationService |
| pgc/service.card | CardRpcService |
| pgc/service.delivery | DeliveryRpcService |
| account/service（VIP） | VipRPCService / AccountRpcService |
| archive | ArchiveRPCService |
| community/interface.share | ShareV2RPCService |
| favorite | FavoriteRpcService |
| stein-gate | SteinGateService |

#### 外部 HTTP 客户端

| 客户端 | 用途 |
|---|---|
| open（`http.client.open`） | 开放平台 API |
| archive_post（`http.client.archive_post`） | 稿件提交/查询 |
| comic（ComicApi） | 漫画服务 |
| location | 地区查询 |

#### 数据存储

| 类型 | 说明 |
|---|---|
| MySQL（`bili2_platform`） | 番剧平台库（cluster: season_dbs）；media 库（pgc_media） |
| Memcache | 通用页面缓存，`172.22.33.31:12039` |
| TaiShan | KV 存储，用于追番等持久化数据（TaishanConfig） |
| Caffeine 本地缓存 | 高频只读数据二级缓存（CacheChain） |

### 关键代码路径

```
app/web/gateway/src/main/java/pleiades/business/gateway/web/
├── controller/
│   ├── FollowController.java
│   ├── SeasonController.java
│   ├── TimeLineController.java
│   ├── RankController.java
│   ├── RecommendController.java
│   ├── PlaylistController.java
│   ├── VarietyController.java
│   ├── LocationController.java
│   ├── SponsorController.java
│   ├── RedirectController.java
│   └── WebGatewayRpcController.java  # gRPC 服务端
├── module/
│   ├── follow/service/               # FollowBizService
│   ├── season/service/               # SeasonBizService, RankService, TimelineService
│   ├── timeline/                     # TimelineBizService
│   ├── recommend/                    # RecommendService
│   ├── sponsor/                      # SponsorService
│   ├── playlist/                     # PlaylistService
│   ├── variety/                      # 综艺 Feed
│   ├── service/                      # WebGatewayRpcService（bangumiHot 实现）
│   ├── rpc/                          # 所有下游 gRPC 客户端
│   ├── taishan/                      # TaiShan KV 封装
│   └── abtest/                       # A/B 实验服务
├── config/                           # TaishanConfig, WebMVCConfig, CacheConfig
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
