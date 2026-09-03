# open.bangumi.player-service

## 入口卡

- app_id：`open.bangumi.player-service`
- 服务名：播放器业务服务
- 入口属性：是
- 负责范围：verifyPlay：综合 Season 信息、会员状态、付费票券、地域限制、DRM 等校验用户是否有权播放指定番剧、playInfo：聚合 season/episode/视频流/付费配置等信息，返回完整播放信息、fightingPlay：抢先看场景、verifyPayPlay：付费限免场景校验，判断是否符合免费播放资格
- 业务范围：verifyPlay：综合 Season 信息、会员状态、付费票券、地域限制、DRM 等校验用户是否有权播放指定番剧、playInfo：聚合 season/episode/视频流/付费配置等信息，返回完整播放信息、fightingPlay：抢先看场景、verifyPayPlay：付费限免场景校验，判断是否符合免费播放资格、内置 A/B 实验、多音轨支持、视频质量过滤、通过 Databus 发布风险事件，关联风控系统
- 常见关键词：verifyPlay：综合 Season 信息、会员状态、付费票券、地域限制、DRM 等校验用户是否有权播放指定番剧、playInfo：聚合 season/episode/视频流/付费配置等信息，返回完整播放信息、fightingPlay：抢先看场景、verifyPayPlay：付费限免场景校验，判断是否符合免费播放资格、内置 A/B 实验、多音轨支持、视频质量过滤、通过 Databus 发布风险事件，关联风控系统
- 常见标识：`open.bangumi.player-service`、`app/player/service`、`pleiades.business.service.player`、`verifyPlay`、`playInfo`、`fightingPlay`、`verifyPayPlay`、`FastPlayQnExpService`
- 首查判断：用户描述命中 播放器业务服务 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

播放器业务服务，为番剧/OGV 播放场景提供核心的播放鉴权与视频信息聚合能力。通过 gRPC 对上游网关（player-gateway 等）提供播放验证、播放信息查询、抢先看判断、付费播放校验等接口，整合 season 信息、付费/会员状态、视频流地址、地域限制等多方数据。

#### 核心职责

- 提供 `verifyPlay`：综合 Season 信息、会员状态、付费票券、地域限制、DRM 等校验用户是否有权播放指定番剧
- 提供 `playInfo`：聚合 season/episode/视频流/付费配置等信息，返回完整播放信息（含批量视频 URL，支持 DASH/HDR/多音轨）
- 提供 `fightingPlay`：抢先看场景的播放权限验证
- 提供 `verifyPayPlay`：付费限免（limit-free）场景校验，判断是否符合免费播放资格
- 内置 A/B 实验（秒开画质实验 `FastPlayQnExpService`）、多音轨支持（`MultiAudioService`）、视频质量过滤（`VideoFilterService`）
- 通过 Databus 发布风险事件（GaiaEvent-T），关联风控系统
- 定时任务（`DictTask`）同步播放器字典数据

### 对外接口

#### HTTP Controller

无。

#### RPC Service

| Controller | Proto Service | 主要方法 |
|-----------|--------------|---------|
| `PlayerRPCController` | `com.bapis.pgc.service.player.PlayerGrpc` | `verifyPlay`（播放鉴权）、`playInfo`（播放信息聚合）、`fightingPlay`（抢先看）、`verifyPayPlay`（付费限免校验） |

### 核心直接下游

#### 依赖关系

#### 下游 RPC

| 服务名 | Proto | 用途 |
|-------|-------|------|
| `season.service` | `SeasonGrpc` | 查询 season 卡片信息（cards）、分区信息（sections）、season 档案（profile） |
| `video.vod.playurlpgcbatch` | `PlayurlServiceGrpc` | 批量获取番剧视频流 URL（`protobufPlayurl`，支持 DASH/HDR/多音轨/4K） |
| `pgc.pay.service` | `PayServiceGrpc` / `PayConfigGrpc` | 查询付费配置（`payConfigs`）、查询票券（`seasonAndEpsTicket`） |
| `pgc.service.operation` | `OperationRPCService` | 运营数据查询（参见 operation-service） |
| `account.service` | `AccountService` | 用户账户信息查询 |
| `location.main` / `location.admin` | `LocationRPCService` / `MainLocationRPCService` | 地域信息查询，用于区域限制判断 |

#### 外部 HTTP

| 名称 | Host | 用途 |
|------|------|------|
| `location` | `http://uat-api.bilibili.co` | 地理位置信息查询（connectTimeout=200ms） |

#### 数据存储

| 类型 | 标识 | 说明 |
|------|------|------|
| MySQL | `bili2_platform`（`season` 数据源） | 读取 episode/cid 映射等本地数据 |
| Memcache | 5 节点（`172.18.33.60/61`） | 播放器缓存（`PlayerMemcacheKeys`） |
| Databus（生产） | `GaiaEvent-T` / `GaiaEvent-MainBangumi-P` | 风险行为事件上报 |
| infoc | `log/recordio/data.log` | 杜比/播放行为埋点日志 |

### 关键代码路径

- gRPC 入口：`pleiades/business/service/player/controller/PlayerRPCController.java`
- 播放核心逻辑：`pleiades/business/service/player/module/service/PlayerService.java`
- 付费限免逻辑：`pleiades/business/service/player/module/service/LimitFreeService.java`
- 视频流获取：`pleiades/business/service/player/module/rpc/VideoRPCService.java`
- season 信息获取：`pleiades/business/service/player/module/rpc/SeasonService.java`
- 付费信息获取：`pleiades/business/service/player/module/rpc/PayService.java`
- DRM 服务：`pleiades/business/service/player/module/service/DrmService.java`
- 多音轨服务：`pleiades/business/service/player/module/service/MultiAudioService.java`
- 配置文件：`src/main/resources/application.yml`

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
