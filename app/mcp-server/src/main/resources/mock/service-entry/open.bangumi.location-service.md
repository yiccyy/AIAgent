# open.bangumi.location-service

## 入口卡

- app_id：`open.bangumi.location-service`
- 服务名：地理位置权限服务
- 入口属性：否
- 负责范围：根据用户 IP、CDN IP、地区组 ID批量查询播放/下载权限，供上游剧集服务鉴权、灰度切换：通过 app.area 配置将旧 gid 路由到新 gid，新 gid 走内部 RPC，旧 gid 走外部 HTTP、处理局域网 IP、共享 IP、非法 IP 等异常情况、OTT 场景下
- 业务范围：根据用户 IP、CDN IP、地区组 ID批量查询播放/下载权限，供上游剧集服务鉴权、灰度切换：通过 app.area 配置将旧 gid 路由到新 gid，新 gid 走内部 RPC，旧 gid 走外部 HTTP、处理局域网 IP、共享 IP、非法 IP 等异常情况、OTT 场景下、queryOldNewGidMap RPC 接口供上游服务获取 gid 映射关系、全地域白名单处理，对特定用户放通限制
- 常见关键词：根据用户 IP、CDN IP、地区组 ID批量查询播放/下载权限，供上游剧集服务鉴权、灰度切换：通过 app.area 配置将旧 gid 路由到新 gid，新 gid 走内部 RPC，旧 gid 走外部 HTTP、处理局域网 IP、共享 IP、非法 IP 等异常情况、OTT 场景下、queryOldNewGidMap RPC 接口供上游服务获取 gid 映射关系、全地域白名单处理，对特定用户放通限制
- 常见标识：`queryOldNewGidMap`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

地理位置（Location）权限服务，同时暴露 HTTP REST 和 gRPC 接口，根据用户 IP / CDN IP 及地区组（gid）配置判断用户的播放权限（play）和下载权限（down），支持灰度新老地区组切换策略及 OTT 特殊逻辑处理。

#### 核心职责

- 根据用户 IP（`userIp`）、CDN IP（`cdnIp`）、地区组 ID（gid）批量查询播放/下载权限（`LimitProto`），供上游剧集服务鉴权
- 支持灰度切换：通过 `app.area` 配置将旧 gid 路由到新 gid，新 gid 走内部 RPC（`location.service`），旧 gid 走外部 HTTP
- 处理局域网 IP、共享 IP、非法 IP 等异常情况的降级策略，保障播放可用性
- 支持 OTT 场景下的特殊地区策略（特定国家映射为中国大陆）
- 提供 `queryOldNewGidMap` RPC 接口供上游服务获取 gid 映射关系
- 全地域白名单处理（`HonourEnjoyService`），对特定用户（mid）放通限制

### 对外接口

#### HTTP 接口

| Controller | 路由 | 说明 |
|-----------|------|------|
| LocationRESTController | `GET /pgc/internal/location/limit?ip=&cdnip=&gid=&type=` | 单 gid 播放/下载权限查询，返回 `LimitProto` JSON |

#### RPC 接口

| Service | Proto 方法 | 说明 |
|---------|-----------|------|
| LocationRPCController | `Location.limit(LimitReq) → LimitReply` | 批量 gid 播放/下载权限查询，支持 userIp + cdnIp + type + mid |
| LocationRPCController | `Location.queryOldNewGidMap(Empty) → OldNewGidMapReply` | 查询旧 gid 到新 gid 的映射关系 |

### 核心直接下游

#### 依赖关系

#### 下游 RPC 服务

| 服务 | 用途 |
|------|------|
| `location.service`（community，`com.bapis.community.service.location`） | 新地区组 IP 限制查询（`zlimitInfo2`），用于灰度切换后的新 gid 处理 |

#### 外部 HTTP 服务

| 标识 | 说明 |
|------|------|
| `http.client.location`（`discovery://sss.sss.sss`，可替换为 `uat-api.bilibili.co`） | 旧地区组 IP 限制查询（`limitGroup` / `limitGroups`） |

#### 数据存储

无持久化存储，地区组策略通过 RPC/HTTP 实时查询，gid 灰度配置来自 `app.area` 属性（`application.yml`）。

### 关键代码路径

- `app/location/service/src/main/java/pleiades/business/service/location/controller/LocationRESTController.java` — HTTP 入口
- `app/location/service/src/main/java/pleiades/business/service/location/controller/LocationRPCController.java` — gRPC 入口
- `app/location/service/src/main/java/pleiades/business/service/location/module/service/LocationService.java` — 核心业务逻辑（灰度路由、IP 异常处理、权限计算）
- `app/location/service/src/main/java/pleiades/business/service/location/module/rpc/LocationRPCService.java` — 下游 community location.service RPC 调用
- `app/location/service/src/main/java/pleiades/business/service/location/module/http/HttpService.java` — 旧地区组 HTTP 查询
- `app/location/service/src/main/java/pleiades/business/service/location/module/service/HonourEnjoyService.java` — 全地域白名单处理
- `app/location/service/src/main/resources/application.yml` — `app.area` 灰度配置、HTTP 客户端配置

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
