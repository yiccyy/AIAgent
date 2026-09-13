# open.bangumi.review-gateway

## 入口卡

- app_id：`open.bangumi.review-gateway`
- 服务名：OGV 评论/评分网关，同时暴露 HTTP 接口和少量 gRPC 接口，面向客户端提供番剧/电影点评、社区 IP 内容聚合、榜单、用户追番/想看、收藏夹、哔看度导出等功能
- 入口属性：是
- 负责范围：综合点评 Feed 流及评论标签查询，聚合来自 pgc.service.review 的数据、电影社区榜单及春节榜单、星粉榜查询接口、IP 社区 C 端服务
- 业务范围：综合点评 Feed 流及评论标签查询，聚合来自 pgc.service.review 的数据、电影社区榜单及春节榜单、星粉榜查询接口、IP 社区 C 端服务、哔看度点评发布、列表获取及运营后台 CSV 导出能力
- 常见关键词：综合点评 Feed 流及评论标签查询，聚合来自 pgc.service.review 的数据、电影社区榜单及春节榜单、星粉榜查询接口、IP 社区 C 端服务、哔看度点评发布、列表获取及运营后台 CSV 导出能力
- 常见标识：`app_id`、`HTTP`、`gRPC`
- 首查判断：用户描述命中 OGV 评论/评分网关，同时暴露 HTTP 接口和少量 gRPC 接口，面向客户端提供番剧/电影点评、社区 IP 内容聚合、榜单、用户追番/想看、收藏夹、哔看度导出等功能 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

OGV 评论/评分网关，同时暴露 HTTP 接口和少量 gRPC 接口，面向客户端提供番剧/电影点评（哔看度）、社区 IP 内容聚合、榜单（电影榜、星粉榜）、用户追番/想看、收藏夹、哔看度导出等功能，是 OGV 社区向侧的统一入口。

#### 核心职责

- 提供综合点评 Feed 流（短评/长评/妙评混合）及评论标签查询，聚合来自 `pgc.service.review` 的数据
- 提供电影社区榜单（全站热门、院线新热、哔看榜、星榜、各类型榜单）及春节榜单的时间轴、详情、额外信息接口
- 提供星粉榜（日榜/周榜）查询接口
- 提供 IP 社区 C 端服务（媒资详情、剧照、精选 UGC 内容 Feed 流、打卡历史、H5 分享页）
- 提供哔看度（bikan）点评发布、列表获取及运营后台 CSV 导出能力；支持用户追番/想看操作和收藏夹操作

### 对外接口

#### HTTP Controller

| Controller | 路由前缀 | 说明 |
|-----------|---------|------|
| ReviewController | `pgc/review/gateway/` | 点评综合 Feed 流（短/长/妙评混合列表）；评论 Tag 查询 |
| IPCommunityRESTController | `pgc/review/gateway` | 媒资社区详情、剧照、精选 UGC Feed 流、打卡历史、H5 社区页及 H5 视频 Feed |
| MovieRankController | `pgc/review/gateway/movie/rank` | 电影社区榜单（时间、榜单信息、Tab 配置、额外信息、春节榜媒资列表） |
| StarRankController | `pgc/review/gateway/star/rank` | 星粉榜单（日榜/周榜）查询 |
| SpringFestivalBikanController | `pgc/review/gateway/` | 哔看度点评列表（`bikan/reviews`）及发布（`bikan/publish`） |
| BikanExportController | `pgc/review/gateway/bikan` | 运营后台：哔看度导出页面渲染（FreeMarker）及 CSV 文件下载 |
| FolllowRESTController | `pgc/review/gateway` | 用户追番/想看（`/follow`）及取消追番（`/unfollow`） |
| FavController | `pgc/review/gateway/fav` | 收藏夹操作（收藏/取消收藏榜单文件夹） |

#### RPC 接口（gRPC）

| Controller | Proto Service | 说明 |
|-----------|--------------|------|
| SearchRPCController | `pgc.service.review.gateway.ReviewGateway` | 搜索详情接口（`searchDetail`，供站内搜索服务调用） |

### 核心直接下游

#### 依赖关系

#### 下游 RPC 服务

| 服务 ID | 用途 |
|--------|------|
| `pgc.service.review` | 评论核心服务（主要依赖，callTimeout: 5000ms，direct: localhost:9001 本地调试） |
| `datacenter.abserver-service.abserver-service` | AB 实验平台（callTimeout: 10009ms） |
| `article.service` | 专栏服务（可选） |

#### 外部 HTTP 服务

| 配置键 | 地址 | 用途 |
|-------|------|------|
| `http.client.open` | `http://open.bilibili.co` | 开放平台 |
| `http.client.review` | `http://uat-api.bilibili.com` | 内部评论 API |
| `http.client.ticket` | `discovery://open.ticket.ticket-service` | 演出票务服务（connectTimeout: 100ms，readTimeout: 300ms） |

#### 数据存储

- Redis：`uat-redis` 集群（servers: 10.150.15.48:7217, 10.150.15.48:7216, 10.150.15.26:7220）；通用缓存
- Redisson：`pgc_common_redis`（分布式锁，appId: main.bangumi.season-service，zone: sh001）
- Taishan（KV 存储）：
  - `topic_star_rank` — 星粉榜数据
  - `review_recommend_degree_rank` — 哔看推荐度榜单
  - `ads_ogv_bikan_score_stats_a_hr` — 哔看度评分统计
  - `ip_community_ai_creative_competition_video_map` — AI 创意竞赛视频映射

### 关键代码路径

- `app/review/gateway/src/main/java/pleiades/business/gateway/review/controller/` — HTTP Controller 及 gRPC Controller 层
- `app/review/gateway/src/main/java/pleiades/business/gateway/review/module/` — 模块化业务（community、movierank、rank、bikan、follow、fav、media、taishan 等子模块）
- `app/review/gateway/src/main/java/pleiades/business/gateway/review/module/community/service/` — 社区核心服务（IPCommunityService、SynthesizeService、SearchService）
- `app/review/gateway/src/main/java/pleiades/business/gateway/review/module/movierank/` — 电影榜单服务（MovieRankService）
- `app/review/gateway/src/main/resources/app.yml` — 主配置（Redis、RPC 客户端、Taishan、榜单 Tab 配置）
- `app/review/gateway/src/main/resources/templates/bikan_export.ftl` — 哔看度导出 FreeMarker 模板

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

| 日期 | 更新内容 |
|------|---------|
| 2026-03-13 | 初始生成 |

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
