# open.bangumi.view-gateway

## 入口卡

- app_id：`open.bangumi.view-gateway`
- 服务名：视频播放详情页 BFF 网关
- 入口属性：是
- 负责范围：负责播放详情页的展示数据聚合和多端适配，包括选集列表、EP 信息、剧集切换、剧集简介及页面展示所需的 Season、Section 等数据
- 业务范围：播放详情页、选集列表、EP 列表和详情、剧集切换、剧集简介、Season/Section 数据及多端播放页展示
- 常见关键词：播放详情页、选集、选集列表、EP、剧集切换、剧集简介、Season、Section、播放页字段缺失、分节
- 常见标识：`ViewSeason`、`expLayers`
- 首查判断：播放详情页打不开或字段缺失、选集列表、EP、剧集切换、剧集简介展示异常时，先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

视频播放详情页 BFF 网关，负责聚合番剧/影视播放详情页的展示数据，向 App（Android/iOS/iPad）、PC Web、H5、微信小程序等多端提供统一的播放详情页接口。对外暴露 HTTP REST 接口，同时通过 gRPC 服务对其他内部系统提供 view 数据。

#### 核心职责

1. **播放详情页聚合**：查询 Season、Episode、Section 等核心数据，组织选集列表、EP 信息、剧集切换、剧集简介等展示数据，并返回完整的播放页数据结构（`ViewSeason`）。
2. **多端适配**：针对 App（v1/v2）、PC Web、H5/Web、微信小程序（WX）、Story 竖屏等不同客户端提供差异化接口，包含分页、区域限制、青少年模式、审核状态等平台参数处理。
3. **播放页状态展示**：按播放页需要透传用户状态、追番状态、弹幕、广告及权益展示字段。
4. **A/B 实验分流**：内置多个实验层（`expLayers`），支持按 buvid/mid 进行实验组分流，用于推荐、相关视频、UI 功能的灰度实验。
5. **媒资信息透传**：通过 `ViewMediaController` / `ViewMediaV2Controller` 提供 media 维度的播放页接口，支持媒资侧聚合访问。

### 对外接口

#### HTTP Controller 表格

| Controller | 路由前缀 | 说明 |
|---|---|---|
| `ViewSeasonController` | `GET /pgc/view/app/season`，`GET /pgc/view/app/section/order` | App 端播放页 v1 season 数据及分区排序 |
| `ViewV2Controller` | `GET /pgc/view/v2/app/season`，`GET /pgc/view/v2/app/eps`，`GET /pgc/view/v2/app/fav/season`，`GET /pgc/view/v2/comic/season`，`GET /pgc/view/v2/story/season` | App 端播放页 v2，含收藏夹、漫画、Story 竖屏场景 |
| `ViewMediaController` | `GET /pgc/view/app/media` | App 端 media 维度播放页 |
| `ViewMediaV2Controller` | `GET /pgc/view/v2/app/media` | App 端 media 维度播放页 v2 |
| `ViewPageController` | `GET /pgc/view/app/ep/page`，`GET /pgc/view/web/ep/stat` | 分集分页数据及 web 侧 ep 统计 |
| `ViewActivityController` | `POST /pgc/view/activity/guide/bar/operation`，`GET /pgc/view/activity/guide/bar/info`，`POST /pgc/view/activity/reserve/operation` | 播放页活动引导栏及预约操作 |
| `PCViewController` | `GET /pgc/view/pc/season`，`GET /pgc/view/pc/ep/stat` | PC Web 播放页及 ep 数据 |
| `WebViewController` | `GET /pgc/view/web/season`，`GET /pgc/view/web/h5/season`，`GET /pgc/view/web/season/user/status`，`GET /pgc/view/web/section/order`，`GET /pgc/view/web/simple/season`，`GET /pgc/view/web/ep/list`，`GET /pgc/view/web/match/data` | H5/Web 播放页及相关数据 |
| `WebMediaController` | `GET /pgc/view/web/media` | Web 端 media 维度播放页 |
| `WXViewController` | `GET /pgc/view/wx/season` | 微信小程序播放页 |
| `WebViewFreyaController` | `GET /pgc/view/web/freya/season` | Web 端 Freya 配置化播放页 |
| `InternalViewV2Controller` | `GET /pgc/internal/view/v2/ott/season` | 内部 OTT 场景播放页 |
| `FeatureController` | `GET /pgc/fairy/feature` | Feature 开关查询 |

#### RPC Service 表格

| Controller | gRPC Service（proto） | 说明 |
|---|---|---|
| `ViewV2RpcController` | `pgc.gateway.view.v1.View`（`ViewGrpc.ViewImplBase`） | 对内 gRPC，提供 season 详情及 ep 信息查询 |

### 核心直接下游

#### 依赖关系

#### 下游 RPC（gRPC 调用，部分摘自 `ogv.grpc.timeout` 配置）

| 服务 | 说明 |
|---|---|
| `season-service` / `pgc.service.season` | Season / Episode / Section 核心数据 |
| `pgc.service.operation` | 运营配置、播单、活动 |
| `pgc.service.activity` | 活动物料、用户预约 |
| `pgc.service.freya` | Freya 配置化信息 |
| `pgc.service.premiere` | 首映相关 |
| `datacenter.abserver-service` | A/B 实验 |
| `account-service` | 用户信息、关注关系 |
| `vip-service` | VIP 状态与提示 |
| `pay-service` | 付费信息 |
| `review-service` | 评价/口碑排行 |
| `recall-service` | 相关推荐召回 |
| `reply-service` | 评论/弹幕信息 |
| `dm-service` | 弹幕 subject 信息 |
| `season-servant`（`ogv.video.servant` / `season-servant`） | 相关视频查询 |
| `player-service` | 播放权限校验 |
| `location-service` | 地区限制 |
| `passport-service` | Cookie / Token 校验 |

#### 外部 HTTP 调用（`http.client`）

| 客户端 | 说明 |
|---|---|
| `open` | Open API |
| `account` | 账号服务 |
| `archive` | 稿件服务 |
| `audio` | 音频服务 |
| `coupon` | 优惠券 |
| `goods` | 商品服务 |
| `location` | 地区信息 |
| `pendant` | 装扮挂件 |
| `relation` | 用户关系 |
| `resource` | 广告资源 |
| `share` | 分享 |
| `vip` | VIP 服务 |
| `passport` | 登录鉴权 |
| `msm` | 消息服务（`http://uat-api.bilibili.co`） |
| `fairy` | Fairy 配置服务（`http://uat-api.bilibili.com`） |

#### 数据存储

| 存储 | 说明 |
|---|---|
| Memcache | `pgc_common_redis`（`172.22.33.31:12039`）本地缓存层 |
| Redis Cluster | `pgc_common_redis`（`10.150.15.26:7219` 等 5 节点）通用缓存 |
| Infoc | 日志打点（`log/recordio/data.log`） |

### 关键代码路径

| 路径 | 说明 |
|---|---|
| `app/view/gateway/src/main/java/pleiades/business/gateway/view/controller/` | 所有 HTTP/gRPC Controller |
| `app/view/gateway/src/main/java/pleiades/business/gateway/view/module/view/v2/service/` | v2 播放页核心聚合服务层（`ViewSeasonV2Service` 等） |
| `app/view/gateway/src/main/java/pleiades/business/gateway/view/module/pay/` | 付费逻辑（`PayService`） |
| `app/view/gateway/src/main/java/pleiades/business/gateway/view/module/season/service/` | Season / Section / CanWatch 等业务服务 |
| `app/view/gateway/src/main/java/pleiades/business/gateway/view/module/http/` | 外部 HTTP 调用封装（`VipApi`、`PassportApi` 等） |
| `app/view/gateway/src/main/java/pleiades/business/gateway/view/module/ratelimit/` | 全局限流（`GlobalLimiter`、`InternalLimiter`、`PreloadLimiter`） |
| `app/view/gateway/src/main/resources/application.yml` | 本地配置（HTTP Client、Redis、Memcache、gRPC 超时、实验配置） |
| `app/view/gateway/src/main/resources/ratelimit.yml` | 限流规则配置 |

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-12。应用发生迭代后请同步更新本文件。
