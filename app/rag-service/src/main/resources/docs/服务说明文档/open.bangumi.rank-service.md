# open.bangumi.rank-service

## 入口卡

- app_id：`open.bangumi.rank-service`
- 服务名：番剧榜单服务
- 入口属性：否
- 负责范围：按 seasontype + styleid + day + group 维度查询 PGC 风格榜单，支持 HTTP 和 gRPC 两种访问方式、多种榜单类型：分区排行榜、新热榜、免费榜、会员榜等，一次接口可返回多榜聚合结果、按 seasonid + seasontype + styleids 查询单部剧在多个风格榜中排名位置的接口，用于详情页展示榜单角标、gRPC 接口根据 RpcContext 中
- 业务范围：按 seasontype + styleid + day + group 维度查询 PGC 风格榜单，支持 HTTP 和 gRPC 两种访问方式、多种榜单类型：分区排行榜、新热榜、免费榜、会员榜等，一次接口可返回多榜聚合结果、按 seasonid + seasontype + styleids 查询单部剧在多个风格榜中排名位置的接口，用于详情页展示榜单角标、gRPC 接口根据 RpcContext 中、榜单数据读取使用 Memcache 缓存加速，通过 RankDao 封装统一的榜单查询逻辑
- 常见关键词：按 seasontype + styleid + day + group 维度查询 PGC 风格榜单，支持 HTTP 和 gRPC 两种访问方式、多种榜单类型：分区排行榜、新热榜、免费榜、会员榜等，一次接口可返回多榜聚合结果、按 seasonid + seasontype + styleids 查询单部剧在多个风格榜中排名位置的接口，用于详情页展示榜单角标、gRPC 接口根据 RpcContext 中、榜单数据读取使用 Memcache 缓存加速，通过 RankDao 封装统一的榜单查询逻辑
- 常见标识：`seasonStyleRanks`、`MemcacheKeys`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

番剧榜单服务，负责提供 PGC 各内容类型（动画、电影、纪录片、国创、剧集、综艺等）的风格榜单数据。通过 gRPC（RankService）和内部 HTTP 接口向上游服务返回榜单排名、评分及标签信息。数据来源于 `pgc_stat` 数据库中的榜单表，并结合 `bili2_platform` 中的 Season 标题信息进行组装。使用 Memcache 和本地缓存（Caffeine）进行读取加速。

#### 核心职责

1. 提供按 season_type + style_id + day + group 维度查询 PGC 风格榜单（分区热播榜），支持 HTTP 和 gRPC 两种访问方式。
2. 支持多种榜单类型（`RankTypeEnum`）：分区排行榜（ZONE_RANK）、新热榜（NEW_HOT_RANK）、免费榜（FREE_RANK）、会员榜（MEMBER_RANK）等，一次接口可返回多榜聚合结果。
3. 提供按 season_id + season_type + style_ids 查询单部剧在多个风格榜中排名位置的接口（`seasonStyleRanks`），用于详情页展示榜单角标。
4. gRPC 接口根据 RpcContext 中的 mirror 标记（机房镜像请求）快速降级，返回空榜单，避免跨机房读取带来的数据不一致。
5. 榜单数据读取使用 Memcache 缓存（`MemcacheKeys`）加速，通过 `RankDao` 封装统一的榜单查询逻辑。

### 对外接口

#### HTTP Controller

| Controller | 路由前缀 | 方法 | 说明 |
|---|---|---|---|
| RankRESTController | `/pgc/internal/rank` | GET `style/list` | 按 season_type/style_id/day/group 查询风格榜单（含标题） |
| RankRESTController | `/pgc/internal/rank` | GET `rankList/hotlist` | 查询热榜聚合列表（新热榜+免费/会员榜） |

#### RPC Service

| 服务名 | Proto Module | 方法 | 说明 |
|---|---|---|---|
| RankGrpc | `buf.bilibili.co/pgc/service.rank` | `pgcRank` | 查询指定维度榜单（返回 Proto 结构） |
| RankGrpc | `buf.bilibili.co/pgc/service.rank` | `seasonStyleRank` | 查询 Season 在多个风格榜中的排名 |
| RankGrpc | `buf.bilibili.co/pgc/service.rank` | `pgcRankList` | 查询多种榜单聚合列表 |

### 核心直接下游

#### 依赖关系

#### 下游 RPC

本服务无下游 RPC 调用，所有数据直接从数据库读取。

#### 外部 HTTP

无外部 HTTP 调用。

#### 数据存储

| 数据源 | 连接库 | 数据源 Bean | 用途 |
|---|---|---|---|
| MySQL `stat`（`pgc_stat`） | stat | `StatDataSourceConfig` | 读取榜单数据（`style_rank_list`、`rank_list_info` 等表） |
| MySQL `bangumi`（`bili2_platform`） | season | `BangumiDataSourceConfig` | 读取 Season 标题信息（`t_jp_season2`、`t_movie_season2` 等分表） |
| Redis 集群 | `172.18.33.60:7001` 等 | — | 榜单缓存（`application.yml` redis 配置） |
| Memcache | `172.22.33.31:12039` | — | 榜单 L2 缓存（`MemcacheKeys` 定义 key 策略） |

### 关键代码路径

| 功能 | 路径 |
|---|---|
| HTTP Controller | `app/rank/service/src/main/java/pleiades/business/service/rank/controller/RankRESTController.java` |
| gRPC Controller | `app/rank/service/src/main/java/pleiades/business/service/rank/controller/RankRPCController.java` |
| 榜单核心业务逻辑 | `app/rank/service/src/main/java/pleiades/business/service/rank/service/StyleRankService.java` |
| 榜单 DAO（统一查询入口） | `app/rank/service/src/main/java/pleiades/business/service/rank/dao/RankDao.java` |
| 榜单 DB Mapper（stat 库） | `app/rank/service/src/main/java/pleiades/business/service/rank/mapper/stat/` |
| Season 标题 Mapper（bangumi 库） | `app/rank/service/src/main/java/pleiades/business/service/rank/mapper/bangumi/SeasonMapper.java` |
| 榜单类型枚举 | `app/rank/service/src/main/java/pleiades/business/service/rank/enums/RankTypeEnum.java` |
| Memcache Key 定义 | `app/rank/service/src/main/java/pleiades/business/service/rank/utility/MemcacheKeys.java` |
| 应用配置 | `app/rank/service/src/main/resources/application.yml` |
| 环境配置 | `app/rank/service/src/main/resources/env.properties` |

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
