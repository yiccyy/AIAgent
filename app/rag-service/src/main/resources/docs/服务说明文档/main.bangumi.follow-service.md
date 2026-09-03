# main.bangumi.follow-service

## 入口卡

- app_id：`main.bangumi.follow-service`
- 服务名：番剧/OGV 核心关注关系服务，同时暴露 HTTP REST 接口和 gRPC 接口，管理用户对番剧 Season 及媒资的追番/追剧关系，提供关注状态查询、追番/取消追番、追番提醒、我的追番列表等能力
- 入口属性：否
- 负责范围：户对 Season、户对 Media、关注状态批量查询与全量关系链导出、户追番提醒数据，支持红点清除
- 业务范围：户对 Season、户对 Media、关注状态批量查询与全量关系链导出、户追番提醒数据，支持红点清除、通过 Databus 发布用户行为日志、与收藏夹服务进行数据融合，支持追番/收藏双写读灰度切换
- 常见关键词：户对 Season、户对 Media、关注状态批量查询与全量关系链导出、户追番提醒数据，支持红点清除、通过 Databus 发布用户行为日志、与收藏夹服务进行数据融合，支持追番/收藏双写读灰度切换
- 常见标识：`app_id`、`HTTP`、`gRPC`、`discovery_http_port`、`Season`、`season_id`、`remindByMid`、`topic`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

番剧/OGV 核心关注关系服务，同时暴露 HTTP REST 接口和 gRPC 接口，管理用户对番剧 Season 及媒资（Media）的追番/追剧关系，提供关注状态查询、追番/取消追番、追番提醒、我的追番列表等能力，是关注相关全链路的核心数据层。

#### 核心职责

- 管理用户对 Season（番剧/影视）的关注关系（追番、取消追番、状态更新）
- 管理用户对 Media（媒资）的关注关系，并自动映射到对应 Season
- 提供关注状态批量查询（最多 50 个 season_id）与全量关系链导出
- 维护用户追番提醒数据（remindByMid、remindByUpdateTime），支持红点清除
- 通过 Databus 发布用户行为日志（topic: LogUserAction-T）；监听 binlog 通知实时清除缓存
- 与收藏夹（Fav）服务进行数据融合，支持追番/收藏双写读灰度切换

### 对外接口

#### HTTP 接口

| Controller | 路径前缀 | 说明 |
|-----------|---------|------|
| FollowRESTController | `/pgc/internal/follow` | 内部关注接口：状态查询（status）、全量关系链（relations）、追番/取消追番、Tab 视图、追番列表（list） |
| FollowPrivateController | `/private` | 私有调试接口：清除缓存、查询空缓存标记、获取追番列表（含 Fav 融合） |
| NotifyController | `/pgc/internal/follow` | binlog 通知接口：`POST /notify`（Season 表变更清缓存）、`POST /media/notify`（Media 表变更清缓存） |
| InnerController | `/inner` | 内部测试接口：Fav 订阅/查询、追番列表、状态更新、续集时间测试等（仅测试用） |

#### RPC 接口

| Controller | Proto Service | 说明 |
|-----------|--------------|------|
| FollowRPCController | `pgc.service.follow.Follow` | Season 关注核心 gRPC 接口：statusByMid、myFollows、myRelations、mySeries、addFollow、deleteFollow、updateStatus、remindByMid、remindByUpdateTime、removeMyRemind、closeWatchedTips、closeTips、myFollowSeasonId、recentWatches、clearFollowCache |
| MediaRPCController | `pgc.service.follow.media.MediaFollow` | 媒资关注 gRPC 接口：statusByMid（媒资）、addMediaFollow、deleteMediaFollow |

### 核心直接下游

#### 依赖关系

#### 下游 RPC 服务

| 服务名 | 用途 |
|--------|------|
| 收藏夹（Fav）服务 | 追番/收藏融合：addSub、isSubs、userSubDetail、updateSubStatus、oidSubCount、oidSubList |

#### 外部 HTTP 服务

| 服务 | 标识 | 用途 |
|------|------|------|
| 开放平台 | `open`（key: `27773a832a67e55f`） | 内部 HTTP 认证 |

#### 数据存储

| 存储 | 标识 | 用途 |
|------|------|------|
| MySQL | `pgc_follow`（follow master/slave） | 用户 Season 关注关系持久化 |
| MySQL | `pgc_follow`（media master/slave） | 用户 Media 关注关系持久化 |
| MySQL | `bili2_platform`（season 库） | Season 元数据查询 |
| Redis | `pgc_common_redis`（progress / remind） | 关注进度与提醒数据缓存 |
| Redisson | `pgc_common_redis`（classify / remind） | 分布式锁；关注分类与提醒 Redis 集群操作 |
| Databus | topic: `LogUserAction-T` | 用户行为日志发布 |
| Infoc | `log/recordio/data.log` | 数据上报日志 |

### 关键代码路径

- `app/follow/service/src/main/java/pleiades/business/service/follow/controller/` — 全部 Controller 层
- `app/follow/service/src/main/java/pleiades/business/service/follow/module/follow/service/FollowService.java` — Season 关注核心业务逻辑
- `app/follow/service/src/main/java/pleiades/business/service/follow/module/media/service/MediaFollowService.java` — Media 关注逻辑
- `app/follow/service/src/main/java/pleiades/business/service/follow/module/follow/service/FollowMergeFavService.java` — 追番/收藏融合逻辑
- `app/follow/service/src/main/java/pleiades/business/service/follow/module/rpc/FavRPCService.java` — 下游 Fav RPC 封装
- `app/follow/service/src/main/resources/app.yml` — 数据源、Redis、Redisson、Databus、HTTP 客户端配置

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
