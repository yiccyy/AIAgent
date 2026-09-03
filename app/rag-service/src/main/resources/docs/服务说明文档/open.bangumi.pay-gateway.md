# open.bangumi.pay-gateway

## 入口卡

- app_id：`open.bangumi.pay-gateway`
- 服务名：OGV 支付网关
- 入口属性：是
- 负责范围：番剧/电影/OTT 单季、超前点播、付费包等多场景下单与查单 HTTP 接口、承载优惠券领取、状态查询、兑换码兑换等 B 币券业务、SKU 商品化下单流程，支持 App 端与 Web 端、承包下单、查单及赞助榜单接口
- 业务范围：番剧/电影/OTT 单季、超前点播、付费包等多场景下单与查单 HTTP 接口、承载优惠券领取、状态查询、兑换码兑换等 B 币券业务、SKU 商品化下单流程，支持 App 端与 Web 端、承包下单、查单及赞助榜单接口、内部观影券商品化下单及 OTT 首页下单
- 常见关键词：番剧/电影/OTT 单季、超前点播、付费包等多场景下单与查单 HTTP 接口、承载优惠券领取、状态查询、兑换码兑换等 B 币券业务、SKU 商品化下单流程，支持 App 端与 Web 端、承包下单、查单及赞助榜单接口、内部观影券商品化下单及 OTT 首页下单
- 常见标识：`app_id`、`HTTP`、`gRPC`
- 首查判断：用户描述命中 OGV 支付网关 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

OGV 支付网关，对外暴露 HTTP 接口，负责接收客户端（App、Web、OTT、H5）的支付请求，校验身份、组装参数后调用下游 pay-service (gRPC) 及支付平台 HTTP 接口完成下单、查单、优惠券、承包、SKU 购买等全链路支付业务，同时提供赞助榜单展示功能。

#### 核心职责

- 提供番剧/电影/OTT 单季、超前点播、付费包等多场景下单与查单 HTTP 接口（App、Web、OTT 三端分离）
- 承载优惠券领取、状态查询、兑换码兑换等 B 币券业务
- 提供 SKU 商品化下单流程（`PaySkuApiController` / `PaySkuWebController`），支持 App 端与 Web 端
- 提供承包（Sponsor）下单、查单及赞助榜单（总榜/周榜）接口
- 提供内部观影券商品化下单及 OTT 首页下单的内部专用接口（`PayInternalController`）

### 对外接口

#### HTTP Controller

| Controller | 路由前缀 | 说明 |
|-----------|---------|------|
| CouponController | `/pgc/pay/coupon` | 优惠券列表、领取、状态查询、兑换码兑换 |
| InnerQueryController | `/pgc/pay/api` | 内部订单查询（根据 mid 查本月/上月订单；支付状态查询） |
| PackWebController | `/pgc/pay/web/pack` | 付费包信息查询、Web 端下单、查单 |
| PayApiController | `/pgc/pay/api` | App 端单季/OTT 下单、查单、获取 OTT 二维码、兑换券 |
| PayGoodsController | `/pgc/pay/goods` | 观影券商品化 App/移动端下单 |
| PayInternalController | `/pgc/web-pay/internal` | 内部 OTT 首页下单、观影券商品化内部下单、OTT 查单（无鉴权） |
| PaySkuApiController | `/pgc/pay/api/sku` | SKU App 端下单、订单状态查询 |
| PaySkuWebController | `/pgc/pay/web/sku` | SKU Web 端下单、获取二维码、订单状态查询 |
| PayWebController | `/pgc/pay/web` | Web 端单季/OTT 下单、查单、查询 B 币余额、获取二维码、兑换券 |
| RankV2Controller | `/pgc/pay/sponsor/api/v2/rank` | App 端赞助总榜/周榜 |
| RankWebV2Controller | `/pgc/pay/sponsor/web_api/v2/rank` | Web 端赞助总榜/周榜 |
| SponsorApiController | `/pgc/pay/api/sponsor` | App 端承包下单、查单、留言 |
| SponsorWebController | `/pgc/pay/web/sponsor` | Web 端承包下单、查单、留言 |

#### RPC 接口

无（本服务为 Gateway，不对外暴露 gRPC 接口）

### 核心直接下游

#### 依赖关系

#### 下游 RPC 服务

| 服务 ID | 用途 |
|--------|------|
| `pgc.pay.service` | 支付核心服务（主要 RPC 依赖，payInfoByUser、exchange、paySkuPanel 等） |
| `pgc.service.coupon` | 优惠券服务（callTimeout: 2000ms） |
| `vipinfo.service` | 大会员信息查询 |
| `vipinfo.bck.service` | 大会员信息备用服务 |
| `pgc.service.activity` | 活动服务（callTimeout: 2000ms） |
| `passport.service.identify` | Passport 鉴权 |
| `main.web-svr.tv-service` | TV 端大会员信息 |
| `account.service` | 账号信息（手机号绑定状态等） |
| `season.service` | Season 信息 |
| `pgc.service.operation` | 运营数据 |
| `main.silverbullet.silverbullet-proxy-service` | SilverBullet 代理（风控） |

#### 外部 HTTP 服务

| 配置键 | 地址 | 用途 |
|-------|------|------|
| `http.client.pay` | `discovery://main.npay.payplatform-accesslayer` | 支付平台下单/查单/二维码 |
| `http.client.open` | `discovery://manager.service.open` | 开放平台 |
| `http.client.pendant` | `discovery://account.service.usersuit` | 挂件服务 |
| `http.client.goods` | `discovery://pgc.manager.coupon` | 观影券商品化 |
| `http.client.review` | `discovery://pgc.service.review` | 点评服务 |
| `http.client.msm` | `discovery://msm.service` | 消息服务 |

#### 数据存储

- MySQL：
  - `bili2_platform`（支付核心数据，UAT: 10.150.19.29:3308）
  - `bili2_statement`（账单数据，master/slave 分离）
- Redis：`uat-test-redis` 集群（pay / sponsor 两个连接池）
- Redisson：`pgc_common_redis`（分布式锁，appId: open.bangumi.pay-gateway）
- Databus：`LogAudit-T` Topic（审计日志发布）

### 关键代码路径

- `app/pay/gateway/src/main/java/pleiades/business/gateway/pay/controller/` — HTTP Controller 层
- `app/pay/gateway/src/main/java/pleiades/business/gateway/pay/service/` — 业务逻辑层（SeasonPayService、SponsorPayService、PackPayService、PaySkuOrderService 等）
- `app/pay/gateway/src/main/java/pleiades/business/gateway/pay/remote/` — 下游 HTTP/RPC 客户端封装（PayRemoteService、PayRpcService 等）
- `app/pay/gateway/src/main/java/pleiades/business/gateway/pay/dao/` — 本地数据访问层（OrderDao、PackDao 等）
- `app/pay/gateway/src/main/resources/app.yml` — 主配置（数据库、Redis、支付回调地址、RPC 客户端）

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
