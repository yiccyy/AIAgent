# ogv.ogv.ogv-coupon-manager

## 入口卡

- app_id：`ogv.ogv.ogv-coupon-manager`
- 服务名：优惠券管理后台服务。面向内部运营人员
- 入口属性：否
- 负责范围：批次生命周期管理：创建/更新优惠券批次，配置发放规则和使用规则，支持审核/撤销审核、发放冻结/使用冻结、追加券数量等操作、优惠券发放：支持单次发放、定时任务发放、文件批量发放三种方式创建发券 Job、户优惠券管理：分页查询用户持有、观影券商品管理：增删改查观影券商品，支持商品复制，集成活动道具包
- 业务范围：批次生命周期管理：创建/更新优惠券批次，配置发放规则和使用规则，支持审核/撤销审核、发放冻结/使用冻结、追加券数量等操作、优惠券发放：支持单次发放、定时任务发放、文件批量发放三种方式创建发券 Job、户优惠券管理：分页查询用户持有、观影券商品管理：增删改查观影券商品，支持商品复制，集成活动道具包、兑换码管理：为批次生成并下载兑换券码，支持批次绑定/黑名单关系
- 常见关键词：批次生命周期管理：创建/更新优惠券批次，配置发放规则和使用规则，支持审核/撤销审核、发放冻结/使用冻结、追加券数量等操作、优惠券发放：支持单次发放、定时任务发放、文件批量发放三种方式创建发券 Job、户优惠券管理：分页查询用户持有、观影券商品管理：增删改查观影券商品，支持商品复制，集成活动道具包、兑换码管理：为批次生成并下载兑换券码，支持批次绑定/黑名单关系
- 常见标识：`app_id`、`HTTP`、`gRPC`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

优惠券管理后台服务。面向内部运营人员，提供优惠券批次的全生命周期管理（创建、审核、发放、冻结）、用户优惠券查询与冻结、观影券商品管理、兑换码管理等功能。

#### 核心职责

1. **批次生命周期管理**：创建/更新优惠券批次，配置发放规则和使用规则，支持审核/撤销审核、发放冻结/使用冻结、追加券数量等操作。
2. **优惠券发放**：支持单次发放（JSON 参数）、定时任务发放（configIssue）、文件批量发放（CSV 上传）三种方式创建发券 Job。
3. **用户优惠券管理**：分页查询用户持有的优惠券，支持对单张用户券进行冻结操作；查看优惠券使用详情。
4. **观影券商品管理**：增删改查观影券商品（`CouponGoodsController`），支持商品复制，集成活动道具包（`ogv.ogv.activity-manager`）。
5. **兑换码管理**：为批次生成并下载兑换券码，支持批次绑定/黑名单关系的分页查询。

### 对外接口

#### HTTP Controller

| Controller | 路径前缀 | 主要接口 | 说明 |
|---|---|---|---|
| `AdminController` | `/pgc` | POST `/admin/issue-freeze` | 运营侧批次发放冻结（无权限校验） |
| `CouponManagerController` | `/pgc/internal/coupon/manage` | POST `/issue` | 发放优惠券（参数方式） |
| `CouponManagerController` | `/pgc/internal/coupon/manage` | POST `/config/issue` | 配置定时发券任务 |
| `CouponManagerController` | `/pgc/internal/coupon/manage` | POST `/file/issue` | 文件批量发券（CSV 上传） |
| `CouponManagerController` | `/pgc/internal/coupon/manage` | POST `/audit` | 审核/撤销批次 |
| `CouponManagerController` | `/pgc/internal/coupon/manage` | POST `/issue-freeze` | 批次发放冻结 |
| `CouponManagerController` | `/pgc/internal/coupon/manage` | POST `/use-freeze` | 批次使用冻结 |
| `CouponManagerController` | `/pgc/internal/coupon/manage` | POST `/add-num` | 追加批次库存数量 |
| `CouponManagerController` | `/pgc/internal/coupon/manage` | GET `/user-coupon/list` | 分页查询用户优惠券 |
| `CouponManagerController` | `/pgc/internal/coupon/manage` | POST `/user-coupon/freeze` | 冻结单张用户优惠券 |
| `CouponManagerController` | `/pgc/internal/coupon/manage` | GET `/coupon-use-detail/list` | 优惠券使用详情分页查询 |
| `CouponManagerController` | `/pgc/internal/coupon/manage` | POST `/batch/save` | 新增/更新优惠券批次 |
| `CouponManagerController` | `/pgc/internal/coupon/manage` | GET `/batch/page` | 批次列表分页查询 |
| `CouponManagerController` | `/pgc/internal/coupon/manage` | GET `/batch/bind/page` | 批次绑定关系分页查询 |
| `CouponManagerController` | `/pgc/internal/coupon/manage` | GET `/batch/black/page` | 批次黑名单分页查询 |
| `CouponManagerController` | `/pgc/internal/coupon/manage` | GET `/coupon/exchange/code/download` | 下载兑换码 |
| `CouponGoodsController` | `/pgc/internal/coupon/manage/goods` | POST `/addGoods` | 新增观影券商品（需 GOODS_UPDATE） |
| `CouponGoodsController` | `/pgc/internal/coupon/manage/goods` | POST `/updateGoods` | 更新观影券商品（需 GOODS_UPDATE） |
| `CouponGoodsController` | `/pgc/internal/coupon/manage/goods` | POST `/queryGoods` | 查询单个商品（需 GOODS_DETAIL） |
| `CouponGoodsController` | `/pgc/internal/coupon/manage/goods` | POST `/listGoods` | 商品列表查询（需 GOODS_DETAIL） |
| `CouponGoodsController` | `/pgc/internal/coupon/manage/goods` | POST `/copyGoods` | 复制商品（需 GOODS_UPDATE） |

#### RPC Service

无对外暴露的 gRPC 服务（仅作为 RPC 调用方）。

### 核心直接下游

#### 依赖关系

#### 下游 RPC（调用方）

| 服务 | 文件 | 用途 |
|---|---|---|
| `account.service` | `AccountRpcService` | 查询用户信息 |
| `pgc.service.pay` | `PayRpcService` | 查询付费状态 |
| `season.service` | `SeasonRpcService` | 查询剧集信息 |
| `playlist.service` | `PlaylistRpcService` | 查询播单信息 |

#### 外部 HTTP

| 标识 | Host | 用途 |
|---|---|---|
| `msm` | `http://uat-api.bilibili.co` | 消息服务 |
| `manager` | `http://uat-manager.bilibili.co` | 管理平台通用接口 |
| `dashboard` | — | 数据看板接口 |
| `proppackage` | `discovery://ogv.ogv.activity-manager` | 道具包商品接口（活动管理服务） |

#### Databus

| 方向 | Topic | Group | 用途 |
|---|---|---|---|
| 发布 | `IssueCouponTask-T` | `IssueCouponTask-OgvPugv-P` | 发布发券任务事件 |

#### 数据存储

| 标识 | 数据库/集群 | Schema |
|---|---|---|
| `coupon.master` | MySQL `pugv_coupon` | 优惠券主库（读写） |
| `coupon.slave` | MySQL `pugv_coupon` | 优惠券从库（只读） |
| `coupon` (Redis) | Redis 集群 `pgc_common_redis` | 缓存 |
| `coupon` (Redisson) | Redis 集群 `pgc_common_redis` | 分布式锁 |

### 关键代码路径

- `app/coupon/manager/src/main/java/ogv/app/coupon/manager/controller/` — HTTP Controllers（`AdminController`、`CouponManagerController`、`CouponGoodsController`）
- `app/coupon/manager/src/main/java/ogv/app/coupon/manager/service/` — 业务服务层（`CouponService`、`CouponGoodsService`）
- `app/coupon/manager/src/main/java/ogv/app/coupon/manager/module/http/` — 外部 HTTP 集成（`PropPackageApi`）
- `app/coupon/manager/src/main/java/ogv/app/coupon/manager/rpc/` — RPC 调用封装
- `app/coupon/manager/src/main/resources/application.yml` — MySQL、Redis、Databus、HTTP 客户端配置

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
