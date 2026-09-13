# ogv.ogv.ogv-coupon-service

## 入口卡

- app_id：`ogv.ogv.ogv-coupon-service`
- 服务名：优惠券核心服务。以 gRPC 对外暴露 `CouponPlatform` 服务，提供优惠券的领取、使用、查询、核销、状态更新等全套核心能力
- 入口属性：是
- 负责范围：优惠券领取：处理用户单张领取和批量领取请求，校验领取规则，更新库存并记录、优惠券使用与核销：提供 couponSimpleUse、couponUsing、cancelMultiCoupons等完整的使用生命周期接口、优惠券查询：支持我、批次与绑定规则管理：提供批次规则查询、批次统计、批次列表查询、批次绑定关系更新等接口，供管理侧调用
- 业务范围：优惠券领取：处理用户单张领取和批量领取请求，校验领取规则，更新库存并记录、优惠券使用与核销：提供 couponSimpleUse、couponUsing、cancelMultiCoupons等完整的使用生命周期接口、优惠券查询：支持我、批次与绑定规则管理：提供批次规则查询、批次统计、批次列表查询、批次绑定关系更新等接口，供管理侧调用、领取资格预校验：checkReceive 和 checkReceiveAndSimpleUse 提供领取资格校验，用于前端展示和下单前校验
- 常见关键词：优惠券领取：处理用户单张领取和批量领取请求，校验领取规则，更新库存并记录、优惠券使用与核销：提供 couponSimpleUse、couponUsing、cancelMultiCoupons等完整的使用生命周期接口、优惠券查询：支持我、批次与绑定规则管理：提供批次规则查询、批次统计、批次列表查询、批次绑定关系更新等接口，供管理侧调用、领取资格预校验：checkReceive 和 checkReceiveAndSimpleUse 提供领取资格校验，用于前端展示和下单前校验
- 常见标识：`couponByTokens`
- 首查判断：用户描述命中 优惠券核心服务。以 gRPC 对外暴露 `CouponPlatform` 服务，提供优惠券的领取、使用、查询、核销、状态更新等全套核心能力 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

优惠券核心服务（gRPC）。以 gRPC 对外暴露 `CouponPlatform` 服务，提供优惠券的领取、使用、查询、核销、状态更新等全套核心能力，是优惠券体系中其他模块（网关、管理后台、支付）的底层依赖。

#### 核心职责

1. **优惠券领取**：处理用户单张领取（`receiveCoupon`）和批量领取（`batchReceiveCoupon`）请求，校验领取规则（人群、时间、数量上限），更新库存并记录。
2. **优惠券使用与核销**：提供 `couponSimpleUse`（简单核销）、`couponUsing`（标记使用中，已废弃）、`cancelMultiCoupons`（批量取消核销）等完整的使用生命周期接口。
3. **优惠券查询**：支持我的券列表（`myCouponList`）、可用券（`myAvailableCoupons`）、券详情（`couponInfos`、`couponsBaseInfo`）、按批次号查询（`couponByTokens`）、聚合查询（`couponAggList`）、历史记录（`myCouponRecord`）、数量统计（`myCouponsCount`）等多种查询维度。
4. **批次与绑定规则管理**：提供批次规则查询（`batchBindRules`）、批次统计（`batchStat`）、批次列表查询（`queryBatchList`）、批次绑定关系更新（`updateBatchBind`、`bindBatchs`）等接口，供管理侧调用。
5. **领取资格预校验**：`checkReceive` 和 `checkReceiveAndSimpleUse` 提供领取资格校验（不实际发放），用于前端展示和下单前校验。

### 对外接口

#### HTTP Controller

无公开 HTTP 接口（`TestController` 仅为本地调试用）。

#### RPC Service

| Controller | gRPC Service | 主要方法 |
|---|---|---|
| `CouponPlatformRpcController` | `pgc.service.coupon.v1.CouponPlatform` | `receiveCoupon`、`batchReceiveCoupon`、`couponSimpleUse`、`myCouponList`、`myAvailableCoupons`、`couponInfos`、`couponsBaseInfo`、`couponByTokens`、`myCouponsCount`、`myCouponRecord`、`couponAggList`、`batchStat`、`queryBatchList`、`batchBindRules`、`updateBatchBind`、`bindBatchs`、`updateStatus`、`checkReceive`、`checkReceiveAndSimpleUse`、`queryMultiCoupons`、`cancelMultiCoupons`、`exchangeCoupon` |

> Proto 定义位于 `com.bapis.pgc.service.coupon.v1`，由 bapis 仓库生成。

### 核心直接下游

#### 依赖关系

#### 下游 RPC（调用方）

| 服务 | 文件 | 用途 |
|---|---|---|
| `season.service` | `SeasonRpcService` | 查询剧集/番剧信息，校验券适用范围（optional） |
| `pgc.service.pay` | `PayRpcService` | 查询用户付费状态，用于使用规则校验 |
| `playlist.service` | `PlaylistRpcService` | 查询播单信息 |
| `episode.service` | `EpisodeRpcService` | 查询分集信息 |
| `vip.service` | `VipInfoRpcService` | 查询用户大会员状态 |

#### 外部 HTTP

| 标识 | Host | 用途 |
|---|---|---|
| `msm` | `http://uat-api.bilibili.co` | 消息服务 |
| `vc` | `http://uat-api.bilibili.co` | 私信/VC 接口 |
| `api` | `http://uat-api.bilibili.co` | 通用 API 接口 |

#### Databus

| 方向 | Topic | Group | 用途 |
|---|---|---|---|
| 发布 | `ReceiveCoupon-T` | `ReceiveCoupon-OgvPugv-P` | 领券事件通知 |
| 发布 | `BizMsg-T` | `BizMsg-OgvPugv-P` | 业务消息通知（私信等） |
| 发布 | `PugvCouponStatis-T` | `PugvCouponStatis-OgvPugv-P` | 优惠券统计事件 |

#### 数据存储

| 标识 | 数据库/集群 | Schema |
|---|---|---|
| `coupon.master` | MySQL `pugv_coupon` | 优惠券主库（读写） |
| `coupon.slave` | MySQL `pugv_coupon` | 优惠券从库（只读） |
| `coupon` (Redis) | Redis 集群 `pgc_common_redis` | 券缓存 |
| `couponplatform` (Redis) | Redis 集群 `pgc_common_redis` | 平台级缓存（库存、统计） |
| `couponylf` (Redis) | Redis 集群 `pgc_common_redis` | 悦了吗专项缓存 |
| `coupon` (Redisson) | Redis 集群 `pgc_common_redis` | 分布式锁（防重领） |
| SMTP | `smtp.partner.outlook.cn:587` | 邮件告警通知 |

### 关键代码路径

- `app/coupon/service/src/main/java/ogv/app/coupon/service/controller/CouponPlatformRpcController.java` — 全量 gRPC 接口实现入口
- `app/coupon/service/src/main/java/ogv/app/coupon/service/service/CouponPlatformService.java` — 核心业务逻辑（领取、使用、查询）
- `app/coupon/service/src/main/java/ogv/app/coupon/service/service/CouponService.java` — 补充业务逻辑（多券核销、取消）
- `app/coupon/service/src/main/java/ogv/app/coupon/service/service/BindingRuleService.java` — 绑定规则服务
- `app/coupon/service/src/main/java/ogv/app/coupon/service/service/CacheService.java` — 缓存服务
- `app/coupon/service/src/main/java/ogv/app/coupon/service/dao/` — 数据访问层（Master/Slave Mapper）
- `app/coupon/service/src/main/resources/application.yml` — MySQL、Redis、Databus、RPC 客户端配置

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
