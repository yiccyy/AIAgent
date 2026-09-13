# open.bangumi.dynamic-service

## 入口卡

- app_id：`open.bangumi.dynamic-service`
- 服务名：动态内容服务
- 入口属性：否
- 负责范围：PGC 动态卡片批量查询接口，供动态 Feed 服务按 epid/aid 拉取内容详情、处理追番提醒相关、作为 gRPC Server 向下游暴露追番卡片查询、追番操作、按 AID 查询剧集信息、追番 Widget等能力、season-service、media-service、video-vod-playurlpgcbatch、location-service 等多个下游 RPC，整合剧集基础信息与播放地址后组装动态卡片数据
- 业务范围：PGC 动态卡片批量查询接口，供动态 Feed 服务按 epid/aid 拉取内容详情、处理追番提醒相关、作为 gRPC Server 向下游暴露追番卡片查询、追番操作、按 AID 查询剧集信息、追番 Widget等能力、season-service、media-service、video-vod-playurlpgcbatch、location-service 等多个下游 RPC，整合剧集基础信息与播放地址后组装动态卡片数据、入 A/B 实验和天马卡片样式实验，支持动态卡片样式灰度
- 常见关键词：PGC 动态卡片批量查询接口，供动态 Feed 服务按 epid/aid 拉取内容详情、处理追番提醒相关、作为 gRPC Server 向下游暴露追番卡片查询、追番操作、按 AID 查询剧集信息、追番 Widget等能力、season-service、media-service、video-vod-playurlpgcbatch、location-service 等多个下游 RPC，整合剧集基础信息与播放地址后组装动态卡片数据、入 A/B 实验和天马卡片样式实验，支持动态卡片样式灰度
- 常见标识：`app_id`、`HTTP`、`gRPC`、`ID`、`ep_ids`、`aids`、`ep_id`、`aid`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

动态内容服务，负责为 B 站动态 Feed 提供 PGC（番剧/影视/纪录片等）内容卡片数据。核心功能包括：按剧集 ID（ep_ids）或稿件 ID（aids）批量查询动态卡片信息、处理追番提醒（天马回调）、向动态系统暴露关注/取关接口，以及对外提供内部文章列表查询。同时作为 gRPC Server 向其他服务暴露关注卡片、追番操作等能力。

#### 核心职责

1. 提供 PGC 动态卡片（视频卡/通用卡）批量查询接口，供动态 Feed 服务按 ep_id/aid 拉取内容详情。
2. 处理追番提醒相关的天马（Tianma）回调，包括追番更新提醒、持续性看番提醒、未追番继续观看、付费状态变更提醒等多种场景。
3. 作为 gRPC Server 向下游暴露追番卡片查询（followCard）、追番操作（addFollow/deleteFollow）、按 AID 查询剧集信息（listByAids2）、追番 Widget（followWidget）等能力。
4. 调用 season-service、media-service、video-vod-playurlpgcbatch、location-service 等多个下游 RPC，整合剧集基础信息与播放地址后组装动态卡片数据。
5. 接入 A/B 实验（datacenter.abserver-service）和天马卡片样式实验，支持动态卡片样式灰度。

### 对外接口

#### HTTP Controller

| Controller | 路由前缀 | 方法 | 说明 |
|---|---|---|---|
| DynamicRESTController | `pgc/internal/dynamic` | GET `/ep/list` | 按 ep_ids 查询动态 EP 卡片（V1） |
| DynamicRESTController | `pgc/internal/dynamic` | GET `/v2/ep/list` | 按 ep_ids 查询动态 EP 卡片（V2/V3 自适应） |
| DynamicRESTController | `pgc/internal/dynamic` | GET `/v3/ep/list` | 按 ep_ids 查询动态 EP 卡片（V3） |
| DynamicRESTController | `pgc/internal/dynamic` | GET `/aid/list` | 按 aids 查询动态视频卡片（V1） |
| DynamicRESTController | `pgc/internal/dynamic` | GET `/v2/aid/list` | 按 aids 查询动态视频卡片（V2） |
| DynamicRESTController | `pgc/internal/dynamic` | GET `/remind` | 查询用户追番更新提醒 |
| DynamicRESTController | `pgc/internal/dynamic` | POST `/tianma/callback` | 天马追番卡片回调 |
| DynamicRESTController | `pgc/internal/dynamic` | POST `/tianma/constant/remind/callback` | 天马持续性看番提醒回调 |
| DynamicRESTController | `pgc/internal/dynamic` | POST `/tianma/nofollow/remind/callback` | 天马未追番继续观看回调 |
| DynamicRESTController | `pgc/internal/dynamic` | POST `/tianma/statuschange/remind/callback` | 天马付费状态变更提醒回调 |
| ArticleRESTController | `pgc/internal/dynamic` | GET `/article/list` | 按 ep_ids/s_ids 查询文章列表 |

#### RPC Service

| 服务名 | Proto | 方法 | 说明 |
|---|---|---|---|
| DynamicServiceGrpc | `com.bapis.pgc.service.dynamic.DynamicServiceGrpc` | `followCard` | 按 AID 列表查询追番状态卡片 |
| DynamicServiceGrpc | `com.bapis.pgc.service.dynamic.DynamicServiceGrpc` | `addFollow` | 追番 |
| DynamicServiceGrpc | `com.bapis.pgc.service.dynamic.DynamicServiceGrpc` | `deleteFollow` | 取消追番 |
| DynamicServiceGrpc | `com.bapis.pgc.service.dynamic.DynamicServiceGrpc` | `listByAids2` | 按 AID 批量查询剧集信息 |
| DynamicServiceGrpc | `com.bapis.pgc.service.dynamic.DynamicServiceGrpc` | `followWidget` | 查询用户追番 Widget 提醒 |

### 核心直接下游

#### 依赖关系

#### 下游 RPC

| 服务 | RPCClient 名称 | 用途 |
|---|---|---|
| season-service | `season.service` | 查询剧集卡片（cards）、分节信息（sections）、系列关联剧集（seriesSeason）、剧集 profile |
| video-vod-playurlpgcbatch | `video.vod.playurlpgcbatch` | 批量获取视频播放地址 |
| pgc.service.media | `pgc.service.media` | 查询媒资风格（styles）、排行 index 信息 |
| location-service | （HTTP + RPC 两路） | 获取地区限制信息 |
| datacenter.abserver-service | `datacenter.abserver-service.abserver-service` | A/B 实验分流（optional） |
| follow-service | （FollowRPCService） | 查询用户追番状态 |
| progress-service | （ProgressRpcService） | 查询播放进度 |
| taishan | （TaiShanRpcService） | 持久化用户提醒状态（KV 存储） |
| operation-service | （OperationRpcService） | 运营配置查询 |
| episode-service | （EpisodeRpcService） | 剧集详情查询 |
| rank-service | （RankRpcService） | 排行榜数据 |
| recommend-service | （RecommendRpcService） | 推荐别名 |

#### 外部 HTTP

| 配置键 | Host | 用途 |
|---|---|---|
| `http.client.video` | `http://uat-videodispatch-pgc.bilibili.co` | 视频分发信息（HTTP 降级通道） |

#### 数据存储

本服务为无状态只读服务，不持有独立数据库。所有数据通过下游 RPC/HTTP 获取；追番提醒状态持久化到 Taishan KV（`ogv_follow_constant_remind` 表）。

### 关键代码路径

| 功能 | 路径 |
|---|---|
| HTTP Controller（动态/文章） | `app/dynamic/service/src/main/java/pleiades/business/service/dynamic/controller/` |
| gRPC Controller | `app/dynamic/service/src/main/java/pleiades/business/service/dynamic/controller/DynamicRPCController.java` |
| 动态卡片核心服务 | `app/dynamic/service/src/main/java/pleiades/business/service/dynamic/module/dynamic/service/` |
| 追番业务服务 | `app/dynamic/service/src/main/java/pleiades/business/service/dynamic/module/follow/service/` |
| 下游 RPC 封装 | `app/dynamic/service/src/main/java/pleiades/business/service/dynamic/module/rpc/` |
| A/B 实验服务 | `app/dynamic/service/src/main/java/pleiades/business/service/dynamic/module/abtest/` |
| 应用配置 | `app/dynamic/service/src/main/resources/app.yml` |
| 环境配置 | `app/dynamic/service/src/main/resources/env.properties` |

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
