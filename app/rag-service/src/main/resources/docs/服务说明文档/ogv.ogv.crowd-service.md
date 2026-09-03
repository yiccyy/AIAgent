# ogv.ogv.crowd-service

## 入口卡

- app_id：`ogv.ogv.crowd-service`
- 服务名：OGV 人群标签服务
- 入口属性：否
- 负责范围：按 mid / buvid 查询用户所属人群包 ID 列表，并支持批量查询、验证用户是否命中指定人群或用户标签、将人群数据同步写入 TaiShan KV 存储、Account 服务判断是否为 App 新用户，支持"BGM Tab 名称"个性化能力
- 业务范围：按 mid / buvid 查询用户所属人群包 ID 列表，并支持批量查询、验证用户是否命中指定人群或用户标签、将人群数据同步写入 TaiShan KV 存储、Account 服务判断是否为 App 新用户，支持"BGM Tab 名称"个性化能力、通过 Operation 服务获取黑名单字典数据，进行人群过滤
- 常见关键词：按 mid / buvid 查询用户所属人群包 ID 列表，并支持批量查询、验证用户是否命中指定人群或用户标签、将人群数据同步写入 TaiShan KV 存储、Account 服务判断是否为 App 新用户，支持"BGM Tab 名称"个性化能力、通过 Operation 服务获取黑名单字典数据，进行人群过滤
- 常见标识：`app_id`、`HTTP`、`gRPC`、`mid`、`buvid`、`ID`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

OGV 人群标签服务，同时暴露 HTTP REST 调试接口和 gRPC 接口，负责对用户（mid/buvid）进行人群包归属判断，将人群数据写入 TaiShan KV 存储，并对外提供批量人群查询与用户标签验证能力。

#### 核心职责

- 按 mid / buvid 查询用户所属人群包 ID 列表，并支持批量查询
- 验证用户是否命中指定人群或用户标签（verifyCrowd / verifyUserLabel）
- 将人群数据同步写入 TaiShan KV 存储（`ogv_crowd` 表）
- 调用 Account 服务判断是否为 App 新用户，支持"BGM Tab 名称"个性化能力
- 通过 Operation 服务获取黑名单字典数据，进行人群过滤

### 对外接口

#### HTTP 接口

| Controller | 路径前缀 | 说明 |
|-----------|---------|------|
| CrowdRESController | `/pgc/crowd` | 人群查询/写入调试接口（info、put、userLabel、verifyCrowd、app/new_user） |

#### RPC 接口

| Controller | Proto Service | 说明 |
|-----------|--------------|------|
| CrowdRpcController | `pgc.service.crowd.CrowdService` | 人群 gRPC 接口：crowd、batchCrowd、verifyCrowd、batchCrowdInfo、verifyUserLabel、getBGMTabName |

### 核心直接下游

#### 依赖关系

#### 下游 RPC 服务

| 服务名 | 用途 |
|--------|------|
| `account.service` | 判断设备/用户注册时间（新用户标识） |
| `pgc.service.operation` | 获取黑名单字典列表 |

#### 外部 HTTP 服务

无直接外部 HTTP 依赖。

#### 数据存储

| 存储 | 标识 | 用途 |
|------|------|------|
| MySQL | `test01`（crowd 库） | 人群规则定义持久化 |
| TaiShan KV | table: `ogv_crowd`，token: `ogv_crowd` | 人群包 mid 映射存储，批量读写 |
| 本地缓存 | Spring Cache（Caffeine/内存） | `getBlackList` 缓存 |

### 关键代码路径

- `app/crowd/service/src/main/java/ogv/app/service/crowd/controller/` — HTTP 及 gRPC Controller 层
- `app/crowd/service/src/main/java/ogv/app/service/crowd/module/crowd/service/CrowdService.java` — 核心人群查询与写入逻辑
- `app/crowd/service/src/main/java/ogv/app/service/crowd/module/rpc/` — 下游 RPC 调用封装（AccountRpcService、OperationRpcService、TaiShanRpcService）
- `app/crowd/service/src/main/resources/application.yml` — 数据源与 TaiShan 配置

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
