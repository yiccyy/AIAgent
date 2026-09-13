# open.bangumi.pay-service

## 入口卡

- app_id：`open.bangumi.pay-service`
- 服务名：OGV 支付核心服务，同时暴露 gRPC 和内部 HTTP REST 接口
- 入口属性：否
- 负责范围：付信息查询、用户权益校验、内容鉴权等核心 gRPC 接口、处理支付平台回调，执行验签后完成权益发放、处理退款回调，清理对应权益、付费配置
- 业务范围：付信息查询、用户权益校验、内容鉴权等核心 gRPC 接口、处理支付平台回调，执行验签后完成权益发放、处理退款回调，清理对应权益、付费配置、SKU 商品下单全流程，通过 Databus 发布 PaySkuOrder-T 事件、监听 Canal 变更事件清理付费信息缓存
- 常见关键词：付信息查询、用户权益校验、内容鉴权等核心 gRPC 接口、处理支付平台回调，执行验签后完成权益发放、处理退款回调，清理对应权益、付费配置、SKU 商品下单全流程，通过 Databus 发布 PaySkuOrder-T 事件、监听 Canal 变更事件清理付费信息缓存
- 常见标识：`app_id`、`gRPC`、`HTTP`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

OGV 支付核心服务，同时暴露 gRPC 和内部 HTTP REST 接口，是整个 OGV 支付体系的数据与业务核心。负责用户支付鉴权、订单生命周期管理、支付平台回调处理、退款、承包、付费包、SKU 商品化下单及权益发放等，并通过 Databus 发布积分、订单、SKU 订单事件。

#### 核心职责

- 提供支付信息查询、用户权益校验、内容鉴权（OGV 单片鉴权 + 大会员单片鉴权代理）等核心 gRPC 接口
- 处理支付平台回调（单季订单、付费包、承包、出售内容、SKU 订单），执行验签后完成权益发放
- 处理退款回调（通用退款、出售内容退款），清理对应权益
- 提供付费配置（PayConfig）的 gRPC 读写接口，供其他服务查询付费状态、付费类型、付费元素
- 管理 SKU 商品下单全流程（创建订单、二维码生成、权益下发），通过 Databus 发布 `PaySkuOrder-T` 事件
- 监听 Canal 变更事件清理付费信息缓存（`CleanNotifyController`）

### 对外接口

#### HTTP 接口（内部 REST）

| Controller | 路由前缀 | 说明 |
|-----------|---------|------|
| PayCallBackRESTController | `/pgc/internal/pay` | 支付平台回调（单季订单、付费包、承包、出售内容回调；activity 通知） |
| RefundRESTController | `/pgc/internal/pay` | 退款回调（通用退款、出售内容退款；简单退款触发） |
| TicketCallBackRESTController | `/pgc/internal/pay` | 观影券使用状态查询回调（`/notify_ticket`） |
| PaySkuCallbackRESTController | `/pgc/internal/pay/sku` | SKU 订单支付回调 |
| CleanNotifyController | `/pgc/internal/pay` | Canal 缓存清理回调（pay_info、权益配置表变更；订单集群缓存清理） |

#### RPC 接口（gRPC）

| Controller | Proto Service | 说明 |
|-----------|--------------|------|
| PayRPCController | `pgc.service.pay.PayService` | 核心支付接口（用户支付信息查询、批量鉴权、优惠券兑换、SKU 管理、订单查询、权益发放等） |
| PayConfigRPCController | `pgc.service.pay.config.PayConfig` | 付费配置读写（付费权益、付费类型、付费元素、面板配置） |
| PayPackRPCController | `pgc.service.pay.pack.PayPack` | 付费包信息（有效期查询、付费包详情） |
| SponsorRPCController | `pgc.service.pay.sponsor.Sponsor` | 承包排行榜与承包概览查询 |
| CoreTaskRPCController | `pgc.service.pay.core.CoreTask` | 核心任务执行（支付核心任务、付费包核心任务、承包核心任务） |

### 核心直接下游

#### 依赖关系

#### 下游 RPC 服务

| 服务 ID | 用途 |
|--------|------|
| `pgc.service.coupon` | 优惠券服务（callTimeout: 2000ms） |
| `account.service` | 账号信息 |
| `pgc.service.activity` | 活动服务（callTimeout: 2000ms） |
| `main.web-svr.tv-service` | TV 端服务 |
| `pgc.service.operation` | 运营服务 |
| `season.service` | Season 数据 |
| `pgc.service.location` | 地区信息 |
| `main.silverbullet.silverbullet-proxy-service` | 风控 |

#### 外部 HTTP 服务

| 配置键 | 地址 | 用途 |
|-------|------|------|
| `http.client.pay` | `http://uat-pay.bilibili.co` | 支付平台（下单/查单） |
| `http.client.coupon` | `discovery://pgc.manager.coupon` | 优惠券管理 |
| `http.client.pendant` | `http://uat-api.bilibili.co` | 挂件服务 |
| `http.client.ordercenter` | `http://uat-show.bilibili.co` | 演出订单中心 |
| `http.client.nanchuan` | `https://gwboss.test.atianqi.com` | 南川活动平台（connectTimeout: 2000ms） |
| `http.client.msm` | `http://uat-api.bilibili.co` | 消息服务 |

#### 数据存储

- MySQL：
  - `bili2_platform`（核心支付数据，UAT: 10.150.19.29:3308）
  - `bili2_statement`（账单数据，master/slave 分离）
- Redis：`pgc_common_redis` 集群（pay / sponsor 两个 Redisson 连接池，nodeAddresses: 10.150.13.37:7070, 10.150.13.35:7068, 10.150.15.26:7219）
- Databus：
  - `PointUpdate-T`（积分更新，group: PointUpdate-OpenBangumiPayService-P）
  - `PayOrderEvent-T`（订单事件，group: PayOrderEvent-OgvOgv-P）
  - `PaySkuOrder-T`（SKU 订单事件，group: PaySkuOrder-OpenBangumiPayService-P）
  - `BizMsg-T`（站内信，group: BizMsg-OgvOgv-P）
  - `ActivityRetry-T`（活动重试，通过 warp.databus / databusv2 两套配置）

### 关键代码路径

- `app/pay/service/src/main/java/pleiades/business/service/pay/controller/` — gRPC Controller 及 REST Controller 层
- `app/pay/service/src/main/java/pleiades/business/service/pay/service/` — 业务逻辑层（PayService、CallBackService、PayOrderService、PaySkuService 等）
- `app/pay/service/src/main/java/pleiades/business/service/pay/dao/` — 数据访问层（PayDao、AuthDao、CoreTaskDao、PayConfigDao、PayPackDao 等）
- `app/pay/service/src/main/java/pleiades/business/service/pay/module/` — 模块化业务（order、sku、auth 子模块）
- `app/pay/service/src/main/java/pleiades/business/service/pay/remote/` — 支付平台 HTTP 客户端及签名工具（PayRemoteService、PayCenterSignatures）
- `app/pay/service/src/main/resources/app.yml` — 主配置（数据库、Redis、支付回调 URL、RPC 客户端、Databus）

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
