# ogv.ogv-pay.pay-manager

## 入口卡

- app_id：`ogv.ogv-pay.pay-manager`
- 服务名：支付管理后台服务。面向内部运营人员
- 入口属性：否
- 负责范围：订单查询：提供多维度付费订单查询，支持 OTT 订单专用查询接口、退款管理：触发单片付费退款流程，调用支付中心完成退款，记录操作日志、户行为追踪：查询指定用户在指定剧集、优惠券追踪：查询指定用户
- 业务范围：订单查询：提供多维度付费订单查询，支持 OTT 订单专用查询接口、退款管理：触发单片付费退款流程，调用支付中心完成退款，记录操作日志、户行为追踪：查询指定用户在指定剧集、优惠券追踪：查询指定用户、对账单追踪：查询用户在指定剧集下
- 常见关键词：订单查询：提供多维度付费订单查询，支持 OTT 订单专用查询接口、退款管理：触发单片付费退款流程，调用支付中心完成退款，记录操作日志、户行为追踪：查询指定用户在指定剧集、优惠券追踪：查询指定用户、对账单追踪：查询用户在指定剧集下
- 常见标识：`app_id`、`HTTP`、`gRPC`、`mid`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

支付管理后台服务。面向内部运营人员，提供付费订单查询、退款触发、播放权益撤销、用户行为追踪、优惠券记录追踪及对账单追踪等管理功能。

#### 核心职责

1. **订单查询**：提供多维度付费订单查询（按 mid、订单号、剧集、支付方式、平台、状态、时间范围过滤），支持 OTT 订单专用查询接口。
2. **退款管理**：触发单片付费退款流程，调用支付中心完成退款，记录操作日志；同时支持播放权益查看与撤销。
3. **用户行为追踪**：查询指定用户在指定剧集的观看进度。
4. **优惠券追踪**：查询指定用户的优惠券使用记录，用于运营排查。
5. **对账单追踪**：查询用户在指定剧集下的付费权益和历史订单，辅助对账。

### 对外接口

#### HTTP Controller

| Controller | 路径前缀 | 主要接口 | 说明 |
|---|---|---|---|
| `CommonOrderController` | `/pgc/pay/mng/commonorder` | GET `list` | 通用订单查询（需 PGC_CHECK / PGC_REFUND / COUPON_BATCH 权限） |
| `CommonOrderController` | `/pgc/pay/mng/commonorder` | GET `ottOrderlist` | OTT 平台订单查询 |
| `RefundController` | `/pgc/pay/mng/refund` | POST `trigger` | 触发退款（需 PGC_REFUND 权限） |
| `RefundController` | `/pgc/pay/mng/refund` | POST `pay_center` | 支付中心退款后门（密钥校验） |
| `RefundController` | `/pgc/pay/mng/refund` | GET `play-right-list` | 查询用户播放权益列表 |
| `RefundController` | `/pgc/pay/mng/refund` | GET `remove-play-right` | 撤销用户播放权益 |
| `BehaviorTrackController` | `/pgc/pay/mng/track/behavior` | GET `progress` | 查询用户观看进度 |
| `CouponTrackController` | `/pgc/pay/mng/track/coupon` | GET `coupons` | 查询用户优惠券列表 |
| `ShiguangdailirenController` | `/pgc/pay/mng/shiguangdailiren` | POST `addSectionRight` | 批量补发分节购买权益（专项运营接口） |
| `StatementTrackController` | `/pgc/pay/mng/track/statement` | GET `rights` | 查询用户付费权益 |
| `StatementTrackController` | `/pgc/pay/mng/track/statement` | GET `orders` | 查询用户历史订单 |

#### RPC Service

无对外暴露的 gRPC 服务（仅作为 RPC 调用方）。

### 核心直接下游

#### 依赖关系

#### 下游 RPC（调用方）

| 服务 | 文件 | 用途 |
|---|---|---|
| `season.service` | `SeasonRpcService` | 查询剧集/分集信息 |
| `pgc.service.pay` | `PayRpcService` | 查询付费状态 |
| `progress.service` | `ProgressRpcService` | 查询观看进度 |
| `vip.service` | `VipInfoRpcService` | 查询用户 VIP 信息 |

#### 外部 HTTP

| 标识 | Host | 用途 |
|---|---|---|
| `pay` | `http://uat-pay.bilibili.co` | 调用旧支付平台退款 |
| `search` / `manager` | `http://uat-api.bilibili.co` / `http://uat-manager.bilibili.co` | 搜索、管理平台通用接口 |
| `dashboard` | — | 数据看板接口 |
| `NewPayApi` / `OrderCenterApi` | 新支付中心 | 新支付平台订单操作 |

#### Databus

| 方向 | Topic | Group | 用途 |
|---|---|---|---|
| 发布 | `LogAudit-T` | `LogAudit-MainSearch-P` | 操作审计日志上报 |

#### 数据存储

| 标识 | 数据库/集群 | Schema |
|---|---|---|
| `statement.master` | MySQL `bili2_statement` | 支付订单主库（读写） |
| `coupon.slave` | MySQL `pugv_coupon` | 优惠券只读库 |
| `pay` (Redis) | Redis 集群 `pgc_common_redis` | 退款幂等缓存 |

### 关键代码路径

- `app/pay/manager/src/main/java/pleiades/business/manager/pay/controller/` — HTTP Controllers（`CommonOrderController`、`RefundController`、`manual/`）
- `app/pay/manager/src/main/java/pleiades/business/manager/pay/service/` — 业务服务层（`OrderService`、`RefundService`、`PayRemoteService`）
- `app/pay/manager/src/main/java/pleiades/business/manager/pay/service/inner/` — 追踪服务（`BehaviorTrackService`、`CouponTrackService`、`StatementTrackService`）
- `app/pay/manager/src/main/java/pleiades/business/manager/pay/aop/` — 操作日志 AOP（`ActionLogAspect`）
- `app/pay/manager/src/main/resources/application.yml` — MySQL、Redis、HTTP 客户端、Databus 配置

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
