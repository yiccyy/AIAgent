# main.bangumi.season-manager

## 入口卡

- app_id：`main.bangumi.season-manager`
- 服务名：番剧/OGV 内容管理后台
- 入口属性：否
- 负责范围：番剧 Season / Episode、媒资数据，包括别名、爬虫、人员参与、多版本、主属性等、角色、话题、IP 等内容资产、活动、运营位、播单等运营工具
- 业务范围：番剧 Season / Episode、媒资数据，包括别名、爬虫、人员参与、多版本、主属性等、角色、话题、IP 等内容资产、活动、运营位、播单等运营工具、版权策略与合规、付费配置与优惠券
- 常见关键词：番剧 Season / Episode、媒资数据，包括别名、爬虫、人员参与、多版本、主属性等、角色、话题、IP 等内容资产、活动、运营位、播单等运营工具、版权策略与合规、付费配置与优惠券
- 常见标识：`app_id`、`main.bangumi.season-manager`、`season`、`HTTP`、`discovery_http_port`、`gRPC`、`pleiades.business.manager.season`、`Season`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

番剧/OGV 内容管理后台，提供番剧内容全生命周期的后台管理能力，涵盖剧集/媒资/角色/活动/运营/版权/付费/审核等 100+ 个管理接口，同时通过 Kafka 向下游广播状态变更事件。

#### 核心职责

- 提供番剧 Season / Episode 的创建、编辑、审核、上线全流程管理
- 管理媒资（Media）数据，包括别名、爬虫、人员参与、多版本、主属性等
- 管理角色（Character）、话题（Topic）、IP 等内容资产
- 管理活动（Activity）、运营位（Operation）、播单（Playlist）等运营工具
- 管理版权（Copyright）策略与合规
- 管理付费（Pay）配置与优惠券
- 监听 ArchiveNotify Kafka Topic，处理稿件归档回调
- 向下游发布 SeasonStatusChange / MediaStatusChange / EpisodeArchiveChanged / Channel / Push 等多类 Kafka 事件
- 对接天马（Tianma）、合作（Cooperate）、IPGC 等外部/内部平台

### 对外接口

#### HTTP 接口

| Controller | 说明 |
|-----------|------|
| SeasonController | Season 基础信息管理（创建、编辑、状态流转） |
| SeasonEpisodeController | Season 下剧集批量管理 |
| EpisodeV2Controller | 分集管理 V2（含高级属性） |
| MediaCommonController | 媒资公共操作接口 |
| MediaMainAttrController | 媒资主属性管理 |
| MediaProduceController | 媒资制作信息管理 |
| MediaReleaseController | 媒资发行信息管理 |
| MediaCrawlerController / ExternalCrawlerUsageController | 媒资爬虫数据管理 |
| MediaAliasController | 媒资别名管理 |
| MediaPersonParticipationController / PersonController | 人员参与关系管理 |
| MediaMultiResourceController / MediaMultiVersionController | 多资源/多版本管理 |
| MediaTopicController / MediaRankController | 媒资话题/排行管理 |
| CharacterController / ContentCharacterController | 角色信息管理 |
| CharacterTopicController | 角色话题管理 |
| OccupationController | 角色职业管理 |
| ActivityManagerController | 活动管理 |
| ActivityGroupController | 活动分组管理 |
| ActivityPlatformController | 活动平台管理 |
| ActivityDirectPromotionController | 活动直投推广管理 |
| BusinessActivityController / RapActivityController | 商业活动/RAP活动管理 |
| OperationController / OperationGroupController / OperationRegionController | 运营位管理 |
| PlaylistController / PlaylistBffController | 播单管理 |
| ReviewController | 审核管理 |
| StrategyController | 版权策略管理 |
| WorkController | 版权作品管理 |
| BizFreeConfigController | 付费免费配置管理 |
| CouponPlatformController | 优惠券平台管理 |
| DashboardController / TemplateController / AiMaterialController | 投放看板/模板/AI素材管理 |
| ResourcePlacementController / DeliveryUnitController | 资源投放/投放单元管理 |
| ProjectController / BackdoorController | 项目管理/后门调试 |
| IPGCSeasonController / IPGCEpisodeController / IPGCPayController / IPGCSectionController | IPGC 内容管理 |
| CooperateController / CoopInnerController | 合作内容管理 |
| BluelinkController | 蓝链管理 |
| TopicController | 话题管理 |
| TagController / SeasonTagController / TagMigrationController | 标签管理 |
| CategoryController | 分类管理 |
| DictController | 枚举字典管理 |
| TimelineController | 时间线管理 |
| ArchiveController / ArchiveSubtitleController | 稿件/字幕管理 |
| VideoController | 视频管理 |
| AudioController | 音频管理 |
| ProductionDemandController | 制作需求管理 |
| ProducerController / SeasonProducerController | 制作方管理 |
| ImportController | 数据导入 |
| UserController | 用户权限管理 |
| AdminController | 管理员管理 |
| AlgorController | 算法配置管理 |
| GlobalConfigController | 全局配置管理 |
| DataController | 数据报表接口 |
| FreyaController | Freya 集成管理 |
| TianmaController（通过 TaskController / NotifyController 等） | 天马推送管理 |
| OttController | OTT 端管理 |
| IpController / InitIpController | IP 管理 |
| SectionController | 分区管理 |
| StyleController | 样式配置管理 |
| ExpandController | 扩展属性管理 |
| FileController | 文件上传管理 |
| OperationPoolController | 运营池管理 |
| CustomController / CustomMessageController | 自定义消息管理 |
| DBMediaAutoCreateController / PgcMediaTempController / SeasonOperationTempController | 数据迁移/临时工具接口 |
| DMController | 弹幕管理 |
| AreaController | 地区配置管理 |
| CooperateController | 合作管理 |
| ApiController | 对外 API 代理 |
| InnerController（facade） | 内部 facade 接口 |

#### RPC 接口

无（纯 HTTP 管理后台）

### 核心直接下游

#### 依赖关系

#### 下游 RPC 服务

- `pgc.pay.service` — 付费服务（callTimeout: 800ms）
- `main.community.tag` — 社区标签服务（callTimeout: 1000ms）
- `ogv.season.servant` — Season 辅助服务（callTimeout: 3000ms）
- `season.service` — Season 核心服务（callTimeout: 3000ms）
- `ogv.video.servant` — 视频辅助服务（callTimeout: 10000ms）
- `ogv.operation.servant` — 运营辅助服务（callTimeout: 10000ms）
- `ogv.production.servant` — 制作辅助服务（callTimeout: 10000ms）
- `copyright.rights.service` — 版权权利服务（callTimeout: 1500ms）
- `ogv.ogv.media-servant` — 媒资辅助服务（callTimeout: 100000ms）
- `pgc.service.media` — 媒资服务（callTimeout: 3000ms）
- `main.topic.new-topic-service` — 新话题服务（optional）
- `main.platform.location-admin` — 地理位置管理服务（callTimeout: 1000ms）
- `ogv.external.service` — 外部对接服务（callTimeout: 10000ms）

#### 外部 HTTP 服务

- `uat-manager.bilibili.co` — 管理后台（manager / action / coupon / freya）
- `uat-archive.api.bilibili.co` — 稿件 API（archive、archive_post、recover、staff）
- `uat-api.bilibili.co` — 内部 API（upload、activity、command）
- `uat-api.bilibili.com` — preSchedule
- `uat-bvc-vod-resource.bilibili.co` — BVC 视频资源服务
- `uat-app.bilibili.com` — topic
- `api.bilibili.com` / `api.bilibili.co` — tag / tagInternal
- `uat-bangumi-mng.bilibili.co` — 番剧管理（豆瓣爬虫 API）
- `uat-shenpi.bilibili.co` / `uat-eeapi.bilibili.co` — 审批/企业效能平台（追番导入审核流程）
- `uat-boss.bilibili.co` — 对象存储（Boss）

#### 数据存储

- MySQL：
  - `bili2_platform`（bangumi 主库，Season/Episode 核心数据，主从读写分离）
  - `pgc_media`（media 媒资库，主从读写分离）
  - `pgc_stat`（stat 统计库）
  - `pgc_review`（review 审核库）
  - `ogv_media`（新媒资库，ogv_media）
  - `pgc_operation`（operation 运营库）
  - `bili2_statement`（statement 声明库）
  - `pgc_follow`（follow 追番库，主从读写分离）
- Redis：`uat-test-redis` 集群（review / bangumi / common / remind / card 五个连接池）
- Memcache：`uat-test-memcache` 集群
- TiDB：`ogv_freya`（freya 数据，master/offline 双连接）
- Kafka（通过 warp databus）：
  - 消费：`ArchiveNotify-T`（稿件归档通知）
  - 发布：`SeasonStatusChange`、`MediaStatusChange`、`EpisodeArchiveChanged`、`LogAudit`、`Channel`、`PgcPush`、`DFCardUser`（tunnelrelation）、`VideoRelated`

### 关键代码路径

- `src/main/java/pleiades/business/manager/season/controller/` — HTTP 接口层（按业务域分子包）
- `src/main/java/pleiades/business/manager/season/facade/` — 内部 facade 接口层
- `src/main/java/pleiades/business/manager/season/service/` — 业务逻辑层
- `src/main/java/pleiades/business/manager/season/dao/` — 数据访问层
- `src/main/java/pleiades/business/manager/season/integration/` — 下游 RPC / HTTP 调用封装
- `src/main/resources/application-localProperties.yml` — 主配置（数据库、Redis、RPC、HTTP、Kafka、TiDB）

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

| 日期 | 更新内容 |
|------|---------|
| 2026-03-12 | 初始生成 |

> 本文件由 Claude Code 自动生成，最后更新：2026-03-12。应用发生迭代后请同步更新本文件。
