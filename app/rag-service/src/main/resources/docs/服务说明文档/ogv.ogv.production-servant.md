# ogv.ogv.production-servant

## 入口卡

- app_id：`ogv.ogv.production-servant`
- 服务名：影片生产管理 Servant
- 入口属性：是
- 负责范围：生产计划与需求管理：管理番剧/影视生产计划、子计划、生产需求的完整生命周期，包括创建、分发、绑定媒资、状态流转与通知、生产任务调度：负责生产任务、短剧资质管理：处理短剧机构资质与短剧备案的提交、审核、OA 流审批回调等全流程，对接小程序开放 API、AI 能力开放：通过 AiOpenHttpController / AiOpenV2HttpController 对内部 AI 服务进行代理封装，提供文件上传、AI 任务提交与结果查询等能力
- 业务范围：生产计划与需求管理：管理番剧/影视生产计划、子计划、生产需求的完整生命周期，包括创建、分发、绑定媒资、状态流转与通知、生产任务调度：负责生产任务、短剧资质管理：处理短剧机构资质与短剧备案的提交、审核、OA 流审批回调等全流程，对接小程序开放 API、AI 能力开放：通过 AiOpenHttpController / AiOpenV2HttpController 对内部 AI 服务进行代理封装，提供文件上传、AI 任务提交与结果查询等能力、视频云回调接收：接收 BVC Fetch2 回调，触发视频源替换和后续 UGC 生产流程
- 常见关键词：生产计划与需求管理：管理番剧/影视生产计划、子计划、生产需求的完整生命周期，包括创建、分发、绑定媒资、状态流转与通知、生产任务调度：负责生产任务、短剧资质管理：处理短剧机构资质与短剧备案的提交、审核、OA 流审批回调等全流程，对接小程序开放 API、AI 能力开放：通过 AiOpenHttpController / AiOpenV2HttpController 对内部 AI 服务进行代理封装，提供文件上传、AI 任务提交与结果查询等能力、视频云回调接收：接收 BVC Fetch2 回调，触发视频源替换和后续 UGC 生产流程
- 常见标识：`AiOpenHttpController`、`AiOpenV2HttpController`
- 首查判断：用户描述命中 影片生产管理 Servant 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

影片生产管理 Servant，负责番剧/影视等长视频内容的制作生产全流程管理，包括生产计划、生产需求、生产任务的创建与状态流转，同时承载短剧（Playlet）资质审核流程、AI 能力开放接口以及视频云（BVC）回调处理。对外通过 gRPC（`pgc.servant.production`）提供数据服务，并通过多个 HTTP 接口对接运营管理后台、AI 网关及小程序开放 API。

#### 核心职责

1. **生产计划与需求管理**：管理番剧/影视生产计划（Plan）、子计划（SubPlan）、生产需求（Demand）的完整生命周期，包括创建、分发、绑定媒资、状态流转与通知。
2. **生产任务调度**：负责生产任务（Task）的创建、执行跟踪、转码回调（Xcode/BVC）处理，以及 AI 图片生产、字幕高光等多类型任务的编排。
3. **短剧资质管理**：处理短剧机构资质（OrgQualifications）与短剧备案（PlayletQualifications）的提交、审核、OA 流审批回调等全流程，对接小程序开放 API。
4. **AI 能力开放**：通过 `AiOpenHttpController` / `AiOpenV2HttpController` 对内部 AI 服务（Ark、Beats、PPIO 等）进行代理封装，提供文件上传、AI 任务提交与结果查询等能力。
5. **视频云回调接收**：接收 BVC Fetch2 回调，触发视频源替换和后续 UGC 生产流程。

### 对外接口

#### HTTP Controller 表格

| Controller | 路由前缀 | 主要功能 |
|---|---|---|
| `ProductionHttpController` | `/pgc/admin/production` | 生产任务管理（创建、查询、AI 图片任务、字幕高光任务、物料修复等）、MQ 消息手动推送、管理后台运维接口 |
| `BvcFlowFetch2CallbackController` | `/pgc/admin/production` | 接收视频云 BVC Fetch2 拉取任务回调（`POST /fetch2/callback`） |
| `AiOpenHttpController` | `/pgc/ai/open` | AI 能力开放 V1（文件上传、AI 任务提交/查询，对接 Ark/Beats/PPIO） |
| `AiOpenV2HttpController` | `/pgc/ai/open/v2` | AI 能力开放 V2（同 V1，接口升级版本） |
| `PlayletHttpController` | `/pgc/admin/production/playlet` | 短剧管理后台接口（资质页面查询、文件上传、审核操作、OA 流回调等） |
| `PlayletHttpOpenController` | `/pgc/open/production/playlet` | 小程序开放 API（提交短剧备案、文件上传） |

#### RPC Service 表格

| 接口类 | Proto 包 | 主要方法 |
|---|---|---|
| `ProductionRpcController` | `pgc.servant.production.ProductionGrpc` | `createDemand`、`bindDemandMediaInfo`、`updateDemandMaterialMedia`、`pageQueryDemand`、`batchQueryDemand`、`deleteDemand`、`submitDemand`、`createPlan`、`updatePlan`、`pageQueryPlan`、`batchQueryPlan`、`createTask`、`updateTask`、`pageQueryTask`、`batchQueryTask`、`batchOpsTask`、`queryConfig`、`queryStatusChangeLogs` 等 |
| `PlayletRpcController` | `pgc.servant.production.ProductionGrpc`（Playlet 子服务） | 短剧资质相关 gRPC 方法（由 `PlayletFacade` 代理） |

### 核心直接下游

#### 依赖关系

#### 下游 RPC

| 服务 | app_id | 用途 |
|---|---|---|
| Media Servant | `ogv.ogv.media-servant` | 查询媒资基础信息 |
| PGC Media Service | `pgc.service.media` | 媒资信息查询 |
| Video Servant | `ogv.video.servant` | 视频信息查询 |
| Copyright Service | `copyright.rights.service` | 版权信息查询 |
| Season Servant | `ogv.season.servant` | Season 信息查询 |

#### 外部 HTTP

| 客户端 key | 目标 | 用途 |
|---|---|---|
| `manager` | `uat-manager.bilibili.co` | 管理后台接口调用 |
| `weixin` | `qyapi.weixin.qq.com` | 企业微信消息通知 |
| `hrcore` | `uat-hrcore.bilibili.co` | HR Core OA 审批流 |
| `videounderstandingconductor` | `ai.deep.videounderstandingconductor`（discovery） | AI 视频理解服务 |
| `aifacerecognition` | `ai-gateway.bilibili.co` | AI 人脸识别 |
| `xcode` | `uat-xcode-trigger.bilibili.co` | Xcode 转码触发 |
| `upload` | `uat-api.bilibili.co` | 文件上传 |
| `ogvreco` | `uat-bvcflow-driver3.bilibili.co` | BVC Flow 驱动（视频生产流） |
| `bvcVod` | `uat-bvc-vod-resource.bilibili.co` | BVC VOD 资源查询 |
| `archive` | `uat-archive.api.bilibili.co` | 稿件归档接口 |
| `openApi` | `uat-eeapi.bilibili.co` | 对外开放 API |

#### 数据存储

| 类型 | 集群 / 实例 | 数据库 / 用途 |
|---|---|---|
| MySQL | `ogv_production`（cluster: `ogv_production`） | 生产计划、需求、任务持久化存储 |
| Redis | `pgc_common_redis`（单节点 `10.150.15.26:7219`） | 任务状态缓存、分布式锁 |
| Boss (S3) | `ogv-bangumi-misc` / `ogv-playlet` | 短剧资质文件、AI 生产物料文件存储 |
| Databus | `Bvc2Ogv-T`、`VideoMaterialStatusChange-Uat-T`、`MediaStatusChange-Uat-T` | MQ 消息消费（转码回调、物料状态变更、媒资状态变更） |
| Email | `smtp.partner.outlook.cn` | 生产流程通知邮件 |

### 关键代码路径

| 用途 | 路径 |
|---|---|
| 应用启动类 | `src/main/java/ogv/app/servant/production/Application.java` |
| HTTP 管理接口 | `src/main/java/ogv/app/servant/production/facade/ProductionHttpController.java` |
| gRPC 生产服务 | `src/main/java/ogv/app/servant/production/facade/ProductionRpcController.java` |
| AI 开放接口 V1 | `src/main/java/ogv/app/servant/production/facade/AiOpenHttpController.java` |
| AI 开放接口 V2 | `src/main/java/ogv/app/servant/production/facade/AiOpenV2HttpController.java` |
| BVC 回调接口 | `src/main/java/ogv/app/servant/production/facade/BvcFlowFetch2CallbackController.java` |
| 短剧管理 HTTP | `src/main/java/ogv/app/servant/production/facade/PlayletHttpController.java` |
| 短剧开放 HTTP | `src/main/java/ogv/app/servant/production/facade/PlayletHttpOpenController.java` |
| 短剧业务门面 | `src/main/java/ogv/app/servant/production/facade/PlayletFacade.java` |
| 核心业务服务 | `src/main/java/ogv/app/servant/production/service/ProductionTaskService.java` |
| 状态机管理器 | `src/main/java/ogv/app/servant/production/service/statemachine/StatemachineManager.java` |
| MQ 消费基类 | `src/main/java/ogv/app/servant/production/processor/mq/AbstractMessageListener.java` |
| 应用配置 | `src/main/resources/application.yml` |
| 环境配置 | `src/main/resources/env.properties` |

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
