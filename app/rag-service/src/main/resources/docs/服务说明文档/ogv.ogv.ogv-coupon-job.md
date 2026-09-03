# ogv.ogv.ogv-coupon-job

## 入口卡

- app_id：`ogv.ogv.ogv-coupon-job`
- 服务名：优惠券批处理服务。纯 Job 应用
- 入口属性：部分
- 负责范围：批量发券：定时扫描待执行、库存告警：定期检查各优惠券批次、Databus 消费发券：订阅 OgvCouponstatis-T和 OgvIssueCouponTask-T，驱动异步发券逻辑、唯一键补充：扫描优惠券表中缺少 unikey 的记录并批量补全，保证数据唯一性约束
- 业务范围：批量发券：定时扫描待执行、库存告警：定期检查各优惠券批次、Databus 消费发券：订阅 OgvCouponstatis-T和 OgvIssueCouponTask-T，驱动异步发券逻辑、唯一键补充：扫描优惠券表中缺少 unikey 的记录并批量补全，保证数据唯一性约束、券规则引擎：通过 IssueRuleHandler / CountRuleHandler / UseRule 等 pipeline 组件实现灵活的发券规则校验
- 常见关键词：批量发券：定时扫描待执行、库存告警：定期检查各优惠券批次、Databus 消费发券：订阅 OgvCouponstatis-T和 OgvIssueCouponTask-T，驱动异步发券逻辑、唯一键补充：扫描优惠券表中缺少 unikey 的记录并批量补全，保证数据唯一性约束、券规则引擎：通过 IssueRuleHandler / CountRuleHandler / UseRule 等 pipeline 组件实现灵活的发券规则校验
- 常见标识：`app_id`、`HTTP`、`gRPC`、`mid`、`Hawkeye`、`AddUniKeyScheduler`、`unikey`
- 首查判断：用户描述命中 优惠券批处理服务。纯 Job 应用 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

优惠券批处理服务。纯 Job 应用，无 HTTP Controller。负责按批次定时向用户发放优惠券、监控批次库存并发送告警通知，同时为优惠券表补充唯一键。通过 PowerJob 调度，并消费 Databus 事件驱动发券。

#### 核心职责

1. **批量发券（CouponProcess）**：定时扫描待执行的 `CouponJob` 任务记录，按批次分组，结合发券规则（发放规则、使用规则、人群限制）对每个 mid 逐一执行发券；单批次完成后通过邮件通知运营。
2. **库存告警（StockNotifyProcess）**：定期检查各优惠券批次的剩余库存，低于阈值时通过 Hawkeye 告警通道向指定接收人发送告警通知。
3. **Databus 消费发券**：订阅 `OgvCouponstatis-T`（消费统计事件）和 `OgvIssueCouponTask-T`（发券任务事件），驱动异步发券逻辑。
4. **唯一键补充（AddUniKeyScheduler）**：扫描优惠券表中缺少 unikey 的记录并批量补全，保证数据唯一性约束。
5. **发券规则引擎**：通过 `IssueRuleHandler` / `CountRuleHandler` / `UseRule` 等 pipeline 组件实现灵活的发券规则校验。

### 对外接口

#### HTTP Controller

无（纯 Job 应用）。

#### RPC Service

无对外暴露的 gRPC 服务（仅作为 RPC 调用方）。

### 核心直接下游

#### 依赖关系

#### 下游 RPC（调用方）

| 服务 | 文件 | 用途 |
|---|---|---|
| `account.service` | `AccountRpcService` | 查询用户 VIP 状态，用于人群限制过滤 |
| `activity.domain` | `ActivityDomainRpcService` | 活动域集成（发券 helper） |

#### 外部 HTTP

| 标识 | Host | 用途 |
|---|---|---|
| `hawkeye` | `http://uat-hawkeye.bilibili.co` | 库存不足时发送告警 |
| `msm` / `vc` | `http://uat-api.bilibili.co` | 消息/私信相关接口 |

#### Databus

| 方向 | Topic | Group | 用途 |
|---|---|---|---|
| 订阅 | `OgvCouponstatis-T` | `OgvCouponstatis-OgvOgv-S` | 消费优惠券统计事件 |
| 订阅 | `OgvIssueCouponTask-T` | `OgvIssueCouponTask-OgvOgv-S` | 消费发券任务事件 |

#### 数据存储

| 标识 | 数据库/集群 | Schema |
|---|---|---|
| `coupon.master` | MySQL `pugv_coupon` | 优惠券主库（读写） |
| `coupon.slave` | MySQL `pugv_coupon` | 优惠券从库（只读） |
| `couponplatform` (Redis) | Redis 集群 `pgc_common_redis` | 平台缓存（库存、统计） |
| `coupon` (Redisson) | Redis 集群 `pgc_common_redis` | 分布式锁 |
| SMTP | `smtp.partner.outlook.cn:587` | 批次完成邮件通知 |

### 关键代码路径

- `app/coupon/job/src/main/java/ogv/app/coupon/job/scheduler/` — PowerJob Processor（`CouponProcess`、`StockNotifyProcess`、`AddUniKeyScheduler`）
- `app/coupon/job/src/main/java/ogv/app/coupon/job/service/` — 业务服务层（`CouponService`、`StockNotifyService`、`MailService`）
- `app/coupon/job/src/main/java/ogv/app/coupon/job/service/handler/` — 发券规则引擎（`OgvIssueCouponPipe`、`IssueRuleHandler`、`CountRuleHandler`）
- `app/coupon/job/src/main/java/ogv/app/coupon/job/sub/` — Databus 订阅处理（`CouponBatchStatisSub`、`IssueCouponTaskSub`）
- `app/coupon/job/src/main/resources/application.yml` — MySQL、Redis、Databus、Hawkeye、PowerJob 配置

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
