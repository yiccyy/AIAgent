# ogv.activity.resource-strategy-service

## 入口卡

- app_id：`ogv.activity.resource-strategy-service`
- 服务名：活动资源策略服务
- 入口属性：否
- 负责范围：OGV 活动配置，支持活动、活动资源定义，提供资源列表查询、投放策略，支持基于 A/B 实验、用户人群、频次等条件的投放规则配置、通过 gRPC向客户端下发资源并处理用户行为上报
- 业务范围：OGV 活动配置，支持活动、活动资源定义，提供资源列表查询、投放策略，支持基于 A/B 实验、用户人群、频次等条件的投放规则配置、通过 gRPC向客户端下发资源并处理用户行为上报、集成 Taishan 存储活动用户荣誉数据，使用 Redisson 做分布式锁与缓存
- 常见关键词：OGV 活动配置，支持活动、活动资源定义，提供资源列表查询、投放策略，支持基于 A/B 实验、用户人群、频次等条件的投放规则配置、通过 gRPC向客户端下发资源并处理用户行为上报、集成 Taishan 存储活动用户荣誉数据，使用 Redisson 做分布式锁与缓存
- 常见标识：`ResourceGrpc`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

活动资源策略服务，负责 OGV 活动场景下的资源管理与投放策略。提供客户端侧的资源下发（gRPC）与运营后台的活动/资源/策略管理（HTTP），支持基于 A/B 实验、用户画像、频次控制等多维度的资源投放策略。

#### 核心职责

- 管理 OGV 活动配置，支持活动的创建、修改、上下架操作
- 管理活动资源定义（如播放页浮窗、导流条等资源位），提供资源列表查询
- 管理投放策略，支持基于 A/B 实验（abserver）、用户人群（crowd）、频次（frequency）等条件的投放规则配置
- 通过 gRPC（`ResourceGrpc`）向客户端下发资源（receive）并处理用户行为上报（report）
- 集成 Taishan 存储活动用户荣誉数据（`ogv_activity_moe2024_user_honer`），使用 Redisson 做分布式锁与缓存

### 对外接口

#### HTTP Controller

| Controller | 路由前缀 | 主要功能 |
|-----------|---------|---------|
| `ActivityManagerController` | `POST/GET /pgc/admin/rss/activity` | 活动新增/修改、详情查询、列表查询、上下架 |
| `ResourceManagerController` | `POST /pgc/admin/rss/resource` | 资源列表查询 |
| `StrategyManagerController` | `POST /pgc/admin/rss/strategy` | 策略新增/修改、列表查询、上下线 |

> 以上接口均需 `PGC_ACTIVITY_BASE` 权限（通过 `@Verify` 鉴权）。

#### RPC Service

| Controller | Proto Service | 主要方法 |
|-----------|--------------|---------|
| `ResourceRpcController` | `com.bapis.pgc.service.activity.resource.ResourceGrpc` | `receive`（资源下发）、`report`（行为上报） |

### 核心直接下游

#### 依赖关系

#### 下游 RPC

| 服务名 | Proto | 用途 |
|-------|-------|------|
| `account.service` | `AccountGrpc` | 查询用户注册时间，用于新用户判断 |
| `pgc.service.operation` | `OperationGrpc` | 查询运营字典列表（dictList，带本地缓存） |
| `datacenter.abserver-service.abserver-service` | abserver | A/B 实验分流（optional，可不可用） |

#### 外部 HTTP

| 名称 | Host | 用途 |
|------|------|------|
| `open` | `discovery://manager.service.open` | 开放平台接口调用 |
| `manager` | `discovery://main.admin.manager` | 管理后台接口调用 |
| `dashboard` | —（secret only） | 大盘接口 |

#### 数据存储

| 类型 | 标识 | 说明 |
|------|------|------|
| MySQL | `pgc_activity` (cluster: `uat-mysql`) | 活动、资源、策略等核心业务数据 |
| Redisson（Redis Cluster） | `pgc_common_redis` | 分布式锁、活动缓存 |
| Taishan | `ogv_activity_moe2024_user_honer` | 用户荣誉记录（KV 存储） |
| infoc | `log/recordio/data.log` | 行为数据埋点上报 |

### 关键代码路径

- 资源 gRPC 入口：`com/bilibili/ogv/activity/resource/controller/ResourceRpcController.java`
- 运营后台 Controller：`com/bilibili/ogv/activity/resource/controller/manager/`
- 投放策略服务：`com/bilibili/ogv/activity/resource/module/strategy/`
  - 频次控制：`module/strategy/frequency/`
  - 人群/A/B 定向：`module/strategy/target/`
- 资源定义（浮窗、导流条）：`com/bilibili/ogv/activity/resource/module/resource/resources/`
- 外部服务编排（优惠券等 Workflow）：`com/bilibili/ogv/activity/resource/module/external/`
- 配置文件：`src/main/resources/app.yml`、`src/main/resources/strategy.yml`

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
