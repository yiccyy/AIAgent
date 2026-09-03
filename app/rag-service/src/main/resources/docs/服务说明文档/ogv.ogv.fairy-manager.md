# ogv.ogv.fairy-manager

## 入口卡

- app_id：`ogv.ogv.fairy-manager`
- 服务名：特性开关管理后台服务
- 入口属性：否
- 负责范围：特性、A/B 实验、实验组、实验层
- 业务范围：特性、A/B 实验、实验组、实验层、通过 UpdateExpStateTask 定时任务同步实验状态
- 常见关键词：特性、A/B 实验、实验组、实验层、通过 UpdateExpStateTask 定时任务同步实验状态
- 常见标识：`app_id`、`HTTP`、`gRPC`、`ID`、`ExpLayer`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

特性开关（Feature Flag）管理后台服务，通过 HTTP REST 接口为运营/研发提供特性、A/B 实验、实验组、实验层的全生命周期 CRUD 管理能力，并对接 Manager 权限体系进行鉴权。

#### 核心职责

- 提供特性（Feature）的增删改查及分页列表接口，供管理后台操作特性开关配置
- 提供 A/B 实验（Exp）的增删改查，支持实验上线（openExp）、下线（offLine）、全量推送（allPush）
- 提供实验组（ExpGroup）的增删改查，支持按实验 ID 拉取关联实验组
- 提供实验层（ExpLayer）的增删改查及分页列表接口
- 通过 `UpdateExpStateTask` 定时任务同步实验状态；集成 Manager 平台鉴权（`@Verify`）

### 对外接口

#### HTTP 接口

| Controller | 路由前缀 | 主要操作 |
|-----------|---------|---------|
| FeatureController | `/fairy/manager/feature` | 特性增删改查（add / remove / update / getById / list / pageSelect） |
| ExpController | `/fairy/manager/exp` | 实验增删改查 + 上线/下线/全量推送（add / remove / update / openExp / offLine / allPush / getById / list / pageSelect） |
| ExpGroupController | `/fairy/manager/expGroup` | 实验组增删改查（add / remove / update / getById / list / getByExpId / getByExpIdPull） |
| ExpLayerController | `/fairy/manager/expLayer` | 实验层增删改查（add / remove / update / getById / list / pageSelect） |

#### RPC 接口

无（纯 HTTP 服务）。

### 核心直接下游

#### 依赖关系

#### 下游 RPC 服务

无。

#### 外部 HTTP 服务

| 标识 | 说明 |
|------|------|
| `http.client.manager`（`uat-manager.bilibili.co`） | 内部 Manager 平台，用于权限校验 |
| `http.client.dashboard` | Dashboard 服务（鉴权辅助） |

#### 数据存储

| 存储 | 数据源标识 | 用途 |
|------|-----------|------|
| MySQL | `fairy.master`（cluster: `shylf_ogv_ogv_fairy_5561`，库: `ogv_fairy`） | 特性、实验层、实验、实验组等元数据读写 |

### 关键代码路径

- `app/fairy/manager/src/main/java/ogv/app/manager/fairy/controller/` — 4 个 Controller（Feature / Exp / ExpGroup / ExpLayer）
- `app/fairy/manager/src/main/java/ogv/app/manager/fairy/module/fairy/service/` — 对应 4 个 Service 实现
- `app/fairy/manager/src/main/java/ogv/app/manager/fairy/task/UpdateExpStateTask.java` — 定时任务，同步实验状态
- `app/fairy/manager/src/main/java/ogv/app/manager/fairy/config/FairyDataSourceConfig.java` — MySQL 数据源配置
- `app/fairy/manager/src/main/resources/application.yml` — 数据库、HTTP 客户端连接配置

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
