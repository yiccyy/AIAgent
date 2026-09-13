# ogv.ogv.pay-job

## 入口卡

- app_id：`ogv.ogv.pay-job`
- 服务名：支付相关批处理服务。负责定时扫描支付订单状态、同步订单数据、向用户发送到期私信提醒
- 入口属性：部分
- 负责范围：订单状态核查：定时调用 CheckOsOrderProcessor 检查未推送成功的订单状态，补发权益、数据库同步：通过 DbSyncProcessor 将 bangumi-read 库的番剧信息同步到 statement 主库、到期私信发送：VcSendScheduler 扫描 48 小时内到期、SKU 权益补偿重试：OrderRightRetryScheduler 负责重试因下游异常未能正常授权的购买权益
- 业务范围：订单状态核查：定时调用 CheckOsOrderProcessor 检查未推送成功的订单状态，补发权益、数据库同步：通过 DbSyncProcessor 将 bangumi-read 库的番剧信息同步到 statement 主库、到期私信发送：VcSendScheduler 扫描 48 小时内到期、SKU 权益补偿重试：OrderRightRetryScheduler 负责重试因下游异常未能正常授权的购买权益、Databus 消费：订阅 BangumiPayBinlog-T，消费支付 Binlog 事件，维护本地订单数据一致性
- 常见关键词：订单状态核查：定时调用 CheckOsOrderProcessor 检查未推送成功的订单状态，补发权益、数据库同步：通过 DbSyncProcessor 将 bangumi-read 库的番剧信息同步到 statement 主库、到期私信发送：VcSendScheduler 扫描 48 小时内到期、SKU 权益补偿重试：OrderRightRetryScheduler 负责重试因下游异常未能正常授权的购买权益、Databus 消费：订阅 BangumiPayBinlog-T，消费支付 Binlog 事件，维护本地订单数据一致性
- 常见标识：`app_id`、`HTTP`、`gRPC`
- 首查判断：用户描述命中 支付相关批处理服务。负责定时扫描支付订单状态、同步订单数据、向用户发送到期私信提醒 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

支付相关批处理服务。负责定时扫描支付订单状态、同步订单数据、向用户发送到期私信提醒，以及处理票务 VC（私信）日志等后台任务，通过 PowerJob 调度。

#### 核心职责

1. **订单状态核查**：定时调用 `CheckOsOrderProcessor` 检查未推送成功的订单状态，补发权益。
2. **数据库同步**：通过 `DbSyncProcessor` 将 `bangumi-read` 库的番剧信息同步到 `statement` 主库。
3. **到期私信发送**：`VcSendScheduler` 扫描 48 小时内到期的单片/票务权益，通过 Databus（BizMsg-T）向用户发送站内私信提醒。
4. **SKU 权益补偿重试**：`OrderRightRetryScheduler` 负责重试因下游异常未能正常授权的购买权益。
5. **Databus 消费**：订阅 `BangumiPayBinlog-T`，消费支付 Binlog 事件，维护本地订单数据一致性。

### 对外接口

#### HTTP Controller

| Controller | 路径前缀 | 方法 | 说明 |
|---|---|---|---|
| `ManualController` | `/pay/job/manual` | GET `/checkOrder` | 手动触发订单核查 |
| `ManualController` | `/pay/job/manual` | GET `/dbsync` | 手动触发数据库同步 |
| `TicketVcLogController` | `/pay/ticket/test/vc` | POST `/add` | 测试接口：插入私信发送日志（测试自用） |

> 以上接口为运维/测试辅助接口，不对外部用户暴露。

#### RPC Service

无对外暴露的 gRPC 服务（仅作为 RPC 调用方）。

### 核心直接下游

#### 依赖关系

#### 下游 RPC（调用方）

| 服务 | 用途 |
|---|---|
| `pgc.service.coupon` | 查询优惠券信息（optional） |
| `season.service` | 查询番剧卡片、分集信息 |
| `pgc.service.pay`（PayRpcService） | 查询用户付费状态 |
| `account.service`（AccountService） | 查询用户是否为 VIP |

#### 外部 HTTP

| 标识 | Host | 用途 |
|---|---|---|
| `msm` / `vc` | `http://uat-api.bilibili.co` | 私信消息键获取（VC 接口） |
| `OrderCenterApi` | 订单中心 | 订单状态查询与推送 |

#### Databus

| 方向 | Topic | Group | 用途 |
|---|---|---|---|
| 订阅 | `BangumiPayBinlog-T` | `BangumiPayBinlog-OpenBangumi-S` | 消费支付 Binlog |
| 发布 | `BizMsg-T` | `BizMsg-OgvOgv-P` | 发送站内私信 |
| 发布/订阅 | `ActivityRetry-T` | `ActivityRetry-OgvOgvPayJob-P/S` | 活动重试消息 |

#### 数据存储

| 标识 | 数据库/集群 | Schema |
|---|---|---|
| `statement.master` | MySQL `bili2_statement` | 支付订单主库（读写） |
| `bangumi-read` | MySQL `bili2_platform` | 番剧平台只读库 |
| `pay` / `jdpay` (Redisson) | Redis 集群 `pgc-common-redis` | 分布式锁、缓存 |

### 关键代码路径

- `app/pay/job/src/main/java/pleiades/business/job/pay/scheduler/` — PowerJob Processor（`CheckOsOrderProcessor`、`DbSyncProcessor`、`VcSendScheduler`、`OrderRightRetryScheduler`）
- `app/pay/job/src/main/java/pleiades/business/job/pay/service/` — 业务服务层（`CheckOsOrderService`、`DbSyncService`、`TicketVcService`、`VcService`）
- `app/pay/job/src/main/java/pleiades/business/job/pay/task/` — Databus 消费任务（`AutoCommitMessageListener`、`RetrySubTask`、`TicketSubTask`）
- `app/pay/job/src/main/java/pleiades/business/job/pay/controller/` — 运维手动触发接口
- `app/pay/job/src/main/resources/application.yml` — Databus、MySQL、Redis、RPC 配置

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
