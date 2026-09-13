# ogv.ogv.app-page

## 入口卡

- app_id：`ogv.ogv.app-page`
- 服务名：App 页面聚合服务
- 入口属性：部分
- 负责范围：页面模块聚合：将番剧、影视、合集、漫画、运营等多种页面、Tab 与运营配置分发：提供番剧/影视频道 Tab 列表及运营 Tab 配置查询，支持青少年模式、课堂模式、推荐 Tab 隐藏等多维控制、内容索引服务：提供番剧/影视内容索引接口，支持 App 端和 PC 端的搜索分类筛选、多端页面适配：适配 App、PC Web、H5/Web、车载、Pad等多端差异化页面需求
- 业务范围：页面模块聚合：将番剧、影视、合集、漫画、运营等多种页面、Tab 与运营配置分发：提供番剧/影视频道 Tab 列表及运营 Tab 配置查询，支持青少年模式、课堂模式、推荐 Tab 隐藏等多维控制、内容索引服务：提供番剧/影视内容索引接口，支持 App 端和 PC 端的搜索分类筛选、多端页面适配：适配 App、PC Web、H5/Web、车载、Pad等多端差异化页面需求、户行为与实验管理：集成 infoc 埋点上报、AB 实验分组、灰度，支撑产品运营与数据分析
- 常见关键词：页面模块聚合：将番剧、影视、合集、漫画、运营等多种页面、Tab 与运营配置分发：提供番剧/影视频道 Tab 列表及运营 Tab 配置查询，支持青少年模式、课堂模式、推荐 Tab 隐藏等多维控制、内容索引服务：提供番剧/影视内容索引接口，支持 App 端和 PC 端的搜索分类筛选、多端页面适配：适配 App、PC Web、H5/Web、车载、Pad等多端差异化页面需求、户行为与实验管理：集成 infoc 埋点上报、AB 实验分组、灰度，支撑产品运营与数据分析
- 常见标识：`ogv.ogv.app-page`、`app/app/page`、`feed.app.apppage`、`PageController`、`PageV2Controller`、`PcPageController`、`WebPageController`、`app.expLayers`
- 首查判断：用户描述命中 App 页面聚合服务 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

App 页面聚合服务，是 Bilibili OGV 面向客户端（App、PC Web、H5、车载、Pad 等）的前端聚合 BFF 层。负责将番剧频道页（bangumi tab）、影视频道页（cinema tab）、运营页、索引页、合集页、漫画联动页等各类页面所需的模块数据聚合拼装后返回给客户端，屏蔽下游多个服务的复杂调用，并支持多维度的 AB 实验分组、灰度发布和用户行为上报（infoc）。

#### 核心职责

1. **页面模块聚合**：将番剧、影视、合集、漫画、运营等多种页面的底层模块数据（banner、推荐 feed、热播模块、榜单等）聚合并按客户端版本/平台裁剪后统一返回，是客户端页面渲染的核心数据源。
2. **Tab 与运营配置分发**：提供番剧/影视频道 Tab 列表及运营 Tab 配置查询，支持青少年模式、课堂模式、推荐 Tab 隐藏等多维控制。
3. **内容索引服务**：提供番剧/影视内容索引（筛选条件 + 结果列表）接口，支持 App 端和 PC 端的搜索分类筛选。
4. **多端页面适配**：适配 App（`PageController`、`PageV2Controller`）、PC Web（`PcPageController`）、H5/Web（`WebPageController`）、车载（`CarController`）、Pad（`CarController` 扩展）等多端差异化页面需求。
5. **用户行为与实验管理**：集成 infoc 埋点上报（`BehaviorRecordController`）、AB 实验分组（`app.expLayers` 配置）、灰度（Polymer Gray），支撑产品运营与数据分析。

### 对外接口

#### HTTP Controller 表格

| Controller | 路由前缀 | 主要功能 |
|---|---|---|
| `PageController` | `/pgc/page` | 番剧/影视频道页主接口（bannerV2、继续观看、feed 模块等页面聚合，新旧模块兼容） |
| `PageV2Controller` | `/pgc/page`（v2 路径） | 页面聚合接口 V2，扩展模块类型支持 |
| `PageModuleController` | `/pgc/page/module`（推测） | 单个页面模块查询 |
| `TabController` | `/pgc/page/tab` | 番剧/影视频道 Tab 列表查询（支持青少年/课堂/推荐 Tab 过滤） |
| `IndexController` | `/pgc/page/index` | 内容索引接口（`GET /condition` 筛选条件、`GET /result` 索引结果） |
| `CarController` | `/pgc/page/car` | 车载模块查询（`GET /module`） |
| `CollectionController` | `/pgc/page/collection` | 合集大卡查询 |
| `FreyaPageController` | `/pgc/page/freya` | 一起看（Freya）运营页 feed 数据 |
| `ComicPageController` | `/pgc/page/comic`（推测） | 漫画联动页数据 |
| `WebPageController` | `/pgc/page/web` | PC Web / H5 频道页（movie/doc/tv/var，v2/v3 版本） |
| `PcPageController` | `/pgc/page/pc`（推测） | PC 端专属页面 |
| `PageGuessController` | `/pgc/page/guess`（推测） | 猜你喜欢模块 |
| `CommonController` | `/pgc/page/common`（推测） | 通用工具接口 |
| `BehaviorRecordController` | `/pgc/page/behavior`（推测） | 用户行为埋点上报 |

#### RPC Service 表格

本服务为纯 HTTP BFF 层，不对外暴露 gRPC 接口。

### 核心直接下游

#### 依赖关系

#### 下游 RPC

| 服务 | app_id / Proto | 用途 |
|---|---|---|
| Operation Service | `pgc.service.operation` | 运营 Tab、运营模块数据（callTimeout 700ms） |
| Card Service | `pgc.service.card` | 番剧/影视卡片数据（callTimeout 700ms） |
| Strategy Service | `pgc.service.strategy` | 策略/推荐数据（callTimeout 700ms） |
| Feed Service | `pgc.service.feed` | Feed 流数据（`FeedRpcService`、`FreyaFeedReq`） |
| Season Servant | `ogv.season.servant` | Season 数据（`SeasonServantRpcService`） |
| Account Service | - | 用户账号信息（`AccountRpcService`） |
| History Service | - | 观看历史（`HistoryRpcService`、`HistoryRecallRpcService`） |
| Inline Service | - | 剧集 inline 播放信息（`InlineRpcService`） |
| Stat Service | - | 播放量/点赞等统计数据（`StatRpcService`） |
| Delivery Service | - | 广告投放数据（`DeliveryRpcService`） |
| Freya Service | - | 一起看数据（`FreyaRpcService`） |
| Activity Service | - | 活动数据（`ActivityRpcService`、`ActivityGRpcService`） |
| Playlist Service | - | 播单数据（`PlaylistRpcService`） |
| VIP Service | - | VIP 信息（`VipInfoRpcService`） |
| Location Service | - | 地理位置（`LocationService`） |
| Premiere Service | - | 首映数据（`PremiereRpcService`） |

#### 外部 HTTP

| 客户端 key | 用途 |
|---|---|
| `open` | 开放接口调用 |
| `account` | 账号服务 HTTP |
| `data` | 数据服务 |
| `search` | 搜索服务 |
| `location` | 位置服务 |
| `vip` | VIP 服务 |
| `cm` | 广告 CM |
| `msm` | MSM 消息 |

#### 数据存储

| 类型 | 集群 / 实例 | 数据库 / 用途 |
|---|---|---|
| MySQL | `fat-db`（`bili2_platform`，`10.150.19.29:3308`） | 平台页面运营配置数据 |
| Redis common | `pgc_common_redis`（集群，5 节点） | 页面模块缓存 |
| Redis app | `pgc_common_redis`（集群，5 节点） | App 页面缓存 |
| Redis page | `pgc_common_redis`（集群，5 节点，master/slave） | 页面数据读写分离缓存 |
| Taishan | `ogv_operation`、`ogv_bangumi_follow_active_user` | 运营 KV 数据（活跃追番用户等） |
| Databus | 消费多个 topic（通过 `databus` / `databus-v2` 组件） | 运营配置变更、页面缓存失效等消息 |
| Infoc | `log/recordio/data.log` | 用户行为日志上报 |

### 关键代码路径

| 用途 | 路径 |
|---|---|
| 应用启动类 | `src/main/java/feed/app/apppage/Application.java` |
| 页面主接口 | `src/main/java/feed/app/apppage/controller/PageController.java` |
| Tab 接口 | `src/main/java/feed/app/apppage/controller/TabController.java` |
| 索引接口 | `src/main/java/feed/app/apppage/controller/IndexController.java` |
| 车载接口 | `src/main/java/feed/app/apppage/controller/CarController.java` |
| 合集接口 | `src/main/java/feed/app/apppage/controller/CollectionController.java` |
| Freya 页面接口 | `src/main/java/feed/app/apppage/controller/FreyaPageController.java` |
| Web 页面接口 | `src/main/java/feed/app/apppage/controller/WebPageController.java` |
| 页面核心服务 | `src/main/java/feed/app/apppage/module/page/service/PageService.java` |
| Feed 服务 | `src/main/java/feed/app/apppage/module/feed/service/FeedService.java` |
| 运营 Tab 服务 | `src/main/java/feed/app/apppage/module/operation/service/OperationTabService.java` |
| RPC 服务聚合 | `src/main/java/feed/app/apppage/module/rpc/` |
| 应用配置（含实验分组、页面 ID 等）| `src/main/resources/application.yml` |
| 环境配置 | `src/main/resources/env.properties` |

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
