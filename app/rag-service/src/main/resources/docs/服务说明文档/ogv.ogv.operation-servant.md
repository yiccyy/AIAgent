# ogv.ogv.operation-servant

## 入口卡

- app_id：`ogv.ogv.operation-servant`
- 服务名：运营投放核心 Servant 服务
- 入口属性：是
- 负责范围：投放全流程管理：维护投放项目、投放单元、素材、资源位和模板的完整 CRUD，支持批量操作及状态流转、天马平台对接：与 Bilibili 内部天马推荐投放平台双向同步，管理天马卡片创建、计划推送及实时 CTR 数据诊断、审批流集成：通过 CallbackController 接收 Comet 工作流和 OA-Flow 节点审批回调，驱动投放状态自动流转、素材诊断与监控：订阅多路 Databus 消息，自动触发素材冷区预警、EP 曝光诊断和业务告警
- 业务范围：投放全流程管理：维护投放项目、投放单元、素材、资源位和模板的完整 CRUD，支持批量操作及状态流转、天马平台对接：与 Bilibili 内部天马推荐投放平台双向同步，管理天马卡片创建、计划推送及实时 CTR 数据诊断、审批流集成：通过 CallbackController 接收 Comet 工作流和 OA-Flow 节点审批回调，驱动投放状态自动流转、素材诊断与监控：订阅多路 Databus 消息，自动触发素材冷区预警、EP 曝光诊断和业务告警、gRPC 接口暴露：通过 DeliveryGrpc和 DeliveryHelperGrpc向上游/下游服务提供投放数据查询及员工工号查询能力
- 常见关键词：投放全流程管理：维护投放项目、投放单元、素材、资源位和模板的完整 CRUD，支持批量操作及状态流转、天马平台对接：与 Bilibili 内部天马推荐投放平台双向同步，管理天马卡片创建、计划推送及实时 CTR 数据诊断、审批流集成：通过 CallbackController 接收 Comet 工作流和 OA-Flow 节点审批回调，驱动投放状态自动流转、素材诊断与监控：订阅多路 Databus 消息，自动触发素材冷区预警、EP 曝光诊断和业务告警、gRPC 接口暴露：通过 DeliveryGrpc和 DeliveryHelperGrpc向上游/下游服务提供投放数据查询及员工工号查询能力
- 常见标识：`DeliveryGrpc`、`DeliveryHelperGrpc`
- 首查判断：用户描述命中 运营投放核心 Servant 服务 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

运营投放核心 Servant 服务，负责 OGV 内容的全生命周期投放管理。提供投放项目（Project）、投放单元（DeliveryUnit）、素材（Material）、EP 素材、资源位（ResourcePlacement）、模板（Template）等运营配置的增删改查，同时通过 gRPC 暴露投放数据查询能力供下游网关调用。支持天马（Tianma）投放平台对接、OA 审批流回调、Comet 工作流集成及 AI 内容审核。

#### 核心职责

1. **投放全流程管理**：维护投放项目（Project）、投放单元（DeliveryUnit）、素材（Material）、资源位（ResourcePlacement）和模板（Template）的完整 CRUD，支持批量操作及状态流转。
2. **天马平台对接**：与 Bilibili 内部天马（Tianma）推荐投放平台双向同步，管理天马卡片创建、计划推送及实时 CTR 数据诊断。
3. **审批流集成**：通过 CallbackController 接收 Comet 工作流和 OA-Flow 节点审批回调，驱动投放状态自动流转；集成邮件和企微机器人告警通知。
4. **素材诊断与监控**：订阅多路 Databus 消息（SeasonStatusChange、MediaStatusChange、EpisodeSourceChange、ComicChange 等），自动触发素材冷区预警、EP 曝光诊断和业务告警。
5. **gRPC 接口暴露**：通过 `DeliveryGrpc`（DeliveryController）和 `DeliveryHelperGrpc`（DeliveryHelperController）向上游/下游服务提供投放数据查询及员工工号查询能力。

### 对外接口

#### HTTP Controller

| Controller | 路由前缀 | 说明 |
|---|---|---|
| AdminController | 无统一前缀（`@RestController`） | 管理后台工具接口：模板约束查询、素材亮度调整、MOD 模块管理、触发 SeasonEventChange 等调试/管理操作 |
| BackdoorController | 无统一前缀（`@RestController`） | 后门/脚本接口：素材合并、关联频道脚本、SQL 脚本执行、数据同步等 |
| CallbackController | `/pgc/admin/delivery/callback/...` | Comet 工作流完成回调、OA-Flow 审批节点回调（OGV 投放 & 漫画投放） |
| EpMaterialController | 无统一前缀（`@RestController`） | EP 素材增删改查、批量操作 |

#### gRPC Service

| Controller / Service | proto service | 说明 |
|---|---|---|
| DeliveryController | `com.bapis.pgc.servant.delivery.DeliveryGrpc` | 投放核心 gRPC：项目/单元/素材/模板/资源位的全量 CRUD、批量查询、诊断规则、预算管理、人群管理、投放播放列表等 |
| DeliveryHelperController | `com.bapis.pgc.servant.delivery.DeliveryHelperGrpc` | 辅助 gRPC：通过 HrCore 查询员工工号（`getWorkCode`） |
| HookController | 内部 Hook（非对外 gRPC） | 处理内部 Hook 事件触发（具体 proto 待确认） |

### 核心直接下游

#### 依赖关系

#### 下游 RPC（`rpc.client`）

| 服务 app_id | 用途 |
|---|---|
| `ogv.season.servant` | 获取 Season/Episode 相关信息 |
| `ogv.operation.servant`（自身） | 内部 self-call（投放辅助操作） |
| `ogv.season.service` | 可选，Season 业务服务 |
| `archive.service` | 稿件信息查询（视频档案） |
| `sycpb.cpm.cpm-bce-slb` | 可选，CPM/广告相关 |

#### 外部 HTTP（`http.client`）

| 客户端 key | 服务 | 用途 |
|---|---|---|
| `manager` / `tianma_manager` | `uat-manager.bilibili.co` | 天马管理平台（投放计划、卡片同步） |
| `robot` | `qyapi.weixin.qq.com` | 企微机器人告警通知 |
| `archive_post` | `uat-archive.api.bilibili.co` | 稿件接口 |
| `comic` | `uat-manga.bilibili.co` | 漫画平台素材同步 |
| `comet` | `uat-comet.bilibili.co` | Comet 工作流 |
| `hrcore` / `hrcoreforstatus` | `uat-hrcore.bilibili.co` | HR 人事系统（员工信息 / 工号） |
| `search` | `uat-api.bilibili.co` | 搜索接口 |
| `elasticsearch` | `discovery://datacenter.search-plat.search-proxy` | ES 素材检索 |
| `cm` | `uat-cm.bilibili.co` | 内容管理（CM）服务 |
| `openApi` | `uat-eeapi.bilibili.co` | OA-Flow 开放 API（审批流发起/终止） |
| `upload` | `uat-api.bilibili.co` | 素材图片上传 |
| `auditadvice` | `ai-gateway.bilibili.co` | AI 内容审核建议 |
| `mod` | `uat-fawkes.bilibili.co` | MOD 模块管理平台 |

#### Databus 消费 Topic

| Topic | 用途 |
|---|---|
| `SeasonStatusChange-Uat-T` | Season 状态变更，触发素材诊断 |
| `MediaStatusChange-Uat-T` | EP 状态变更，触发 EP 素材冷区检测 |
| `DeliveryUnitChange-Uat-T` | 投放单元变更通知 |
| `Ogv-ResourcePlacementAllowListChange-T` | 资源位白名单变更 |
| `FeedPlanCardOp-OGV-T` | 天马 Feed 计划卡片操作事件 |
| `PgcOperationBinlog-T` | 运营表 Binlog（缓存刷新） |
| `ComicChange-T` | 漫画变更同步 |
| `PageExtendedCard-Ogv-T` | 页面扩展卡消费 |
| `Course-Material-Sync-T` | 课堂素材同步 |
| `Video-CoverText-Material-T` | 视频封面文字素材 |
| `EpisodeSourceChange-T` | 分集来源变更 |
| `Production-event-T` | 天马素材生产事件（AI 高光） |
| `VideoFilterEvent-T` | 视频过滤事件 |

#### 数据存储

| 类型 | 标识 | 说明 |
|---|---|---|
| MySQL (master) | `10.150.19.29:3308/pgc_operation` | 运营投放核心数据库 |
| MySQL (slave) | `10.150.20.47:3308/pgc_operation` | 只读从库 |
| Redis (Redisson) | cluster: `pgc_common_redis` | 分布式锁 / 缓存 |
| Taishan KV | `ogv_related_rcmd_tag` / `ogv_following_one_day` | 相关推荐标签 / 追番一日数据 |
| PowerJob | appName: `ogv.ogv.operation-servant` | 分布式任务调度 |

### 关键代码路径

```
app/operation/operation-servant/src/main/java/pleiades/business/operation/servant/
├── controller/
│   ├── AdminController.java          # 管理工具 HTTP 接口
│   ├── BackdoorController.java       # 后门/脚本 HTTP 接口
│   ├── CallbackController.java       # Comet / OA-Flow 回调
│   └── EpMaterialController.java     # EP 素材 HTTP 接口
├── facade/
│   ├── DeliveryController.java       # 投放核心 gRPC 实现（DeliveryGrpc）
│   └── DeliveryHelperController.java # 辅助 gRPC 实现（DeliveryHelperGrpc）
├── service/
│   ├── DeliveryService.java          # 投放核心业务逻辑
│   ├── DeliveryProjectService.java   # 投放项目管理
│   ├── MaterialService.java          # 素材管理
│   ├── EpMaterialService.java        # EP 素材管理
│   └── ...
├── integration/
│   ├── TianmaManagerIntegration.java # 天马平台集成
│   ├── HrCoreIntegration.java        # HR 系统集成
│   ├── ElasticSearchIntegration.java # ES 素材检索
│   ├── SeasonServantRpcIntegration.java
│   ├── ArchiveRpcIntegration.java
│   └── http/                         # HTTP 外部调用（CometApi, ModApi, etc.）
├── processor/databus/                # Databus 消息消费处理器
├── dal/                              # MyBatis DAO / Mapper
└── starter/DeliveryProperties.java   # 业务配置属性绑定
```

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-12。应用发生迭代后请同步更新本文件。
