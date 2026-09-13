# main.bangumi.app-gateway

## 入口卡

- app_id：`main.bangumi.app-gateway`
- 服务名：App 主网关
- 入口属性：是
- 负责范围：首页聚合：聚合番剧/电影/纪录片等频道首页各模块数据，通过 PageController 和 PageV2Controller 分版本返回给端侧、时间轴：提供番剧/国创更新时间轴，支持按类型、过滤条件、前后时间窗口查询，匿名可访问、追番/关注动态：DynamicController 提供动态页、户个性化功能：RecentWatchController 提供最近观看记录
- 业务范围：首页聚合：聚合番剧/电影/纪录片等频道首页各模块数据，通过 PageController 和 PageV2Controller 分版本返回给端侧、时间轴：提供番剧/国创更新时间轴，支持按类型、过滤条件、前后时间窗口查询，匿名可访问、追番/关注动态：DynamicController 提供动态页、户个性化功能：RecentWatchController 提供最近观看记录、活动入口：EventController 聚合 OGV 相关活动资源，供端侧活动页使用
- 常见关键词：首页聚合：聚合番剧/电影/纪录片等频道首页各模块数据，通过 PageController 和 PageV2Controller 分版本返回给端侧、时间轴：提供番剧/国创更新时间轴，支持按类型、过滤条件、前后时间窗口查询，匿名可访问、追番/关注动态：DynamicController 提供动态页、户个性化功能：RecentWatchController 提供最近观看记录、活动入口：EventController 聚合 OGV 相关活动资源，供端侧活动页使用
- 常见标识：`PageController`、`PageV2Controller`
- 首查判断：用户描述命中 App 主网关 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

App 主网关（对外 HTTP），是 Bilibili OGV 移动端（iPhone / Android / iPad）和 Web 端的首要流量入口。负责番剧、电影、纪录片、国创、电视剧、综艺等频道的首页页面聚合（Page）、新版页面（PageV2）、时间轴（Timeline）、追番动态（Dynamic）、关注列表（Follow）、最近观看（RecentWatch）、预加载（Preload）、活动（Event）、赞助商（Sponsor）和用户反馈（Feedback）。通过调用多个下游 RPC 服务（Season、Episode、Operation、Archive、Vip、Feed 等）聚合数据后返回给端侧。

#### 核心职责

1. **首页聚合（Page/PageV2）**：聚合番剧/电影/纪录片等频道首页各模块数据（Banner、推荐、排行、播放列表、运营位等），通过 `PageController` 和 `PageV2Controller` 分版本返回给端侧。
2. **时间轴（Timeline）**：提供番剧/国创更新时间轴，支持按类型、过滤条件、前后时间窗口查询，匿名可访问。
3. **追番/关注动态**：`DynamicController` 提供动态页的追番列表；`FollowController` 提供关注/取关操作及列表查询。
4. **用户个性化功能**：`RecentWatchController` 提供最近观看记录；`PreloadController` 提供客户端预加载数据；`SponsorController` 处理赞助商相关逻辑；`FeedbackController` 提供用户反馈提交。
5. **活动（Event）入口**：`EventController` 聚合 OGV 相关活动资源，供端侧活动页使用。

### 对外接口

#### HTTP Controller

| Controller | 路由前缀 | 说明 |
|---|---|---|
| PageController | `/pgc/app/page` | 番剧/电影/纪录片等频道首页（bangumi、cinema、pad 版等），聚合运营模块、Banner、推荐数据 |
| PageV2Controller | 待确认（V2 升级版） | 新版页面聚合，支持更细粒度的模块化配置 |
| TimelineController | `/pgc/app/timeline` | 更新时间轴查询，支持 type/filter_type/day_before/day_after/zoneid 等参数，匿名可访问 |
| DynamicController | `/pgc/app/dynamic` | 动态页追番列表（`GET /follow`），需登录 |
| FollowController | 待确认 | 追番/取消追番、追番列表 |
| RecentWatchController | 待确认 | 最近观看记录读取 |
| PreloadController | 待确认 | 客户端预加载数据接口 |
| SponsorController | 待确认 | 赞助商信息接口 |
| EventController | 待确认 | OGV 活动资源聚合接口 |
| FeedbackController | 待确认 | 用户反馈提交接口 |

#### gRPC Service

本应用为纯 Gateway，不对外暴露 gRPC 服务端，仅作为 gRPC 客户端调用下游 Servant/Service。

### 核心直接下游

#### 依赖关系

#### 下游 RPC（gRPC 客户端，`module/rpc/`）

| RPC Service 类 | 下游服务 | 用途 |
|---|---|---|
| OperationRpcService | `open.bangumi.operation-service`（`pgc.service.freya` 路由） | 运营位、运营页、播放列表、AB 实验、动画等查询 |
| SeasonRPCService | `ogv.season.service` 或 freya | Season 基本信息 |
| EpisodeRPCService | 下游 Episode 服务 | 分集信息 |
| MediaRPCService | 媒资服务 | 媒资数据 |
| ArchiveRPCService | `archive.service` | 稿件/UP 主信息 |
| FollowRPCService | 追番服务 | 追番状态查询 |
| FeedRPCService | Feed 服务 | Feed 流推荐 |
| RankRPCService | 排行服务 | 排行榜数据 |
| RecommendRPCService | 推荐服务 | 个性化推荐 |
| VipRPCService | VIP 服务 | 会员状态 |
| DelayRPCService | 延播服务 | 延播规则 |
| ReserveRPCService | 预约服务 | 预约数据 |
| ProgressRPCService | 播放进度服务 | 观看进度 |
| CardRPCService | 卡片服务 | 卡片渲染数据 |
| TimelineRPCService | 时间轴服务 | 更新时间轴原始数据 |
| MainActivityRpcService | 主站活动服务 | 活动信息 |
| ActivityDomainRpcService | 活动域服务 | 活动域数据 |
| ActivityResourceRpcService | 活动资源服务 | 活动资源 |
| FeedbackRpcService | 反馈服务 | 用户反馈处理 |
| TopicRpcService | 话题服务 | 话题相关 |
| MainAccountRelationRpcService | 主站账号关系服务 | 关注关系 |
| SuitAdsRpcService | 广告服务 | 套装广告 |
| LocationService | 地域服务 | 用户地域信息 |

#### 外部 HTTP（`http.client`）

| 客户端 key | 用途 |
|---|---|
| `open` | 开放 API（key/secret 鉴权） |
| `account` | 账号服务 HTTP 接口 |
| `data` | 数据/统计接口 |
| `search` | 搜索接口 |
| `location` | 地域服务 HTTP |
| `vip` | VIP 服务 HTTP |
| `cm` | 内容管理 HTTP |

#### Databus 发布

| Topic | Group | 用途 |
|---|---|---|
| `PageExtendedCard-Ogv-T` | `PageExtendedCard-Ogv-OgvOgvAppPage-P` | 发布页面扩展卡展示事件，供 operation-servant 消费做 CTR 诊断 |

#### 数据存储

| 类型 | 标识 | 说明 |
|---|---|---|
| MySQL | `10.150.19.29:3308/bili2_platform` | App 网关平台数据（页面/模块本地缓存配置） |
| Redis (`common`) | `10.150.13.37:7070,10.150.13.35:7068,10.150.15.26:7219` | 通用缓存 |
| Redis (`user`) | 同上 | 用户维度缓存（追番、最近观看等） |
| Memcache | `172.22.33.31:12039` | 轻量级本地缓存 |
| Infoc | `log/recordio/data.log` | 端侧行为数据上报 |

### 关键代码路径

```
app/app/gateway/src/main/java/pleiades/business/gateway/app/
├── controller/
│   ├── PageController.java        # 频道首页聚合（/pgc/app/page/bangumi 等）
│   ├── PageV2Controller.java      # 新版页面聚合
│   ├── TimelineController.java    # 更新时间轴（/pgc/app/timeline）
│   ├── DynamicController.java     # 动态追番列表（/pgc/app/dynamic/follow）
│   ├── FollowController.java      # 追番操作
│   ├── RecentWatchController.java # 最近观看
│   ├── PreloadController.java     # 预加载数据
│   ├── SponsorController.java     # 赞助商
│   ├── EventController.java       # 活动入口
│   └── FeedbackController.java    # 用户反馈
├── module/
│   ├── page/service/PageService.java            # 首页聚合核心逻辑
│   ├── page/service/PageModuleService.java      # 模块数据聚合
│   ├── timeline/service/TimelineService.java    # 时间轴业务逻辑
│   ├── follow/service/FollowSeasonService.java  # 追番业务逻辑
│   ├── operation/service/OperationHotCardService.java
│   └── rpc/                                     # 下游 RPC 客户端（23 个）
│       ├── OperationRpcService.java
│       ├── SeasonRPCService.java
│       └── ...
├── config/AppProperties.java                    # 页面/频道/广告 ID 等配置
└── src/main/resources/
    ├── app.yml                                   # 数据库/Redis/HTTP/RPC 配置
    └── env.properties                            # app_id=main.bangumi.app-gateway，zone=sh001
```

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-12。应用发生迭代后请同步更新本文件。
