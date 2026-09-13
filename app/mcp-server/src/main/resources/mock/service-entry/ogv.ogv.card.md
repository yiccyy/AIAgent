# ogv.ogv.card

## 入口卡

- app_id：`ogv.ogv.card`
- 服务名：OGV 卡片信息聚合服务，同时暴露 HTTP REST 接口和 gRPC 接口，负责将 Season/Episode 基础数据与播放权益、实验、地区限制、关注状态、搜索、Story 播放列表、Inline 播放器等多维信息聚合为卡片结构
- 入口属性：是
- 负责范围：Season / Episode 元数据与播放权益，对外暴露统一卡片 gRPC 接口、App 端卡片接口，支持 Feed、关注列表、Tag 卡、Freya 卡、按播放 ID / Season ID 查询等场景、Inline 播放器卡片，支持高能物料 EP 卡、搜索卡片，支持按 SEP 批量查询卡片与媒资信息
- 业务范围：Season / Episode 元数据与播放权益，对外暴露统一卡片 gRPC 接口、App 端卡片接口，支持 Feed、关注列表、Tag 卡、Freya 卡、按播放 ID / Season ID 查询等场景、Inline 播放器卡片，支持高能物料 EP 卡、搜索卡片，支持按 SEP 批量查询卡片与媒资信息、评论区卡片，支持 URL 转标题、关键词搜索 Season、Story 模式播放列表及选集浮层
- 常见关键词：Season / Episode 元数据与播放权益，对外暴露统一卡片 gRPC 接口、App 端卡片接口，支持 Feed、关注列表、Tag 卡、Freya 卡、按播放 ID / Season ID 查询等场景、Inline 播放器卡片，支持高能物料 EP 卡、搜索卡片，支持按 SEP 批量查询卡片与媒资信息、评论区卡片，支持 URL 转标题、关键词搜索 Season、Story 模式播放列表及选集浮层
- 常见标识：`app_id`、`HTTP`、`gRPC`、`pleiades.app.season.card`、`Season`、`Episode`、`ID`、`EP`
- 首查判断：用户描述命中 OGV 卡片信息聚合服务，同时暴露 HTTP REST 接口和 gRPC 接口，负责将 Season/Episode 基础数据与播放权益、实验、地区限制、关注状态、搜索、Story 播放列表、Inline 播放器等多维信息聚合为卡片结构 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

OGV 卡片信息聚合服务，同时暴露 HTTP REST 接口和 gRPC 接口，负责将 Season/Episode 基础数据与播放权益、实验、地区限制、关注状态、搜索、Story 播放列表、Inline 播放器等多维信息聚合为卡片结构，是 App 端、搜索、评论等各消费方获取 OGV 卡片数据的统一出口。

#### 核心职责

- 聚合 Season / Episode 元数据与播放权益，对外暴露统一卡片 gRPC 接口（pgc.service.card.Card）
- 提供 App 端卡片接口（pgc.service.card.app.AppCard），支持 Feed、关注列表、Tag 卡、Freya 卡、按播放 ID / Season ID 查询等场景
- 提供 Inline 播放器卡片（pgc.service.card.inline.InlineCard），支持高能物料 EP 卡（HeVideo）
- 提供搜索卡片（pgc.service.card.search.Search），支持按 SEP 批量查询卡片与媒资信息
- 提供评论区卡片（pgc.service.card.comment.CommentCard），支持 URL 转标题、关键词搜索 Season
- 提供 Story 模式播放列表及选集浮层（pgc.service.card.story.Story）
- 提供合集列表查询（pgc.service.card.ugc.Ugc）
- 提供媒资卡信息聚合（pgc.service.card.media.MediaCard）

### 对外接口

#### HTTP 接口

| Controller | 路径前缀 | 说明 |
|-----------|---------|------|
| CardRESTController | `/pgc/internal/card` | 内部接口：按 season_ids / episode_ids 批量查询卡片信息 |
| InlineRESTController | `/pgc/card` | 获取高能物料 EP 卡信息（接入 Inline 播放能力） |

#### RPC 接口

| Service（Proto） | Controller | 主要方法 | 说明 |
|-----------------|-----------|---------|------|
| `pgc.service.card.Card` | CardRpcController | epCards / seasonCards 等 | EP / Season 卡片核心接口 |
| `pgc.service.card.app.AppCard` | AppCardRPCController | feed / follow / tagCards / tagCardsWithPlay / freyaCards / locationLimit / seasonBySeasonId / seasonByPlayId / queryWid / user | App 端各场景卡片接口 |
| `pgc.service.card.inline.InlineCard` | InlineRPCController | epCard / epHeVideoCard | Inline 播放器 EP 卡接口 |
| `pgc.service.card.search.Search` | SearchCardRPCController | card / （其他） | 搜索结果卡片聚合 |
| `pgc.service.card.comment.CommentCard` | CommentCardRPCController | urlToTitle / search | 评论区 URL 转 Season 标题、关键词搜索 |
| `pgc.service.card.story.Story` | StoryRpcController | queryPlayList / appStorySeasonPageList | Story 模式播放列表 & 选集浮层 |
| `pgc.service.card.ugc.Ugc` | CollectionListRpcController | collectionList | UGC 合集列表查询 |
| `pgc.service.card.media.MediaCard` | MediaCardRPCController | mediaInfos | 媒资卡信息批量查询 |

### 核心直接下游

#### 依赖关系

#### 下游 RPC 服务

- `ogv.season.servant` — Season Servant（callTimeout: 700ms）
- `datacenter.abserver-service.abserver-service` — AB 实验服务（callTimeout: 5000ms，optional）

#### 外部 HTTP 服务

- `uat-api.bilibili.co` — MSM（消息）、上传（upload）

#### 数据存储

| 存储 | 名称 / 数据库 | 用途 |
|------|------------|------|
| Memcache | uat cluster | 卡片热点缓存 |
| Redisson | pgc_common_redis（card） | 分布式锁 |
| Taishan | vip_info_user_profile_group_d | VIP 用户画像数据 |
| Infoc | log/recordio/data.log | 数据上报日志 |

### 关键代码路径

- `pleiades.app.season.card.controller` — 全部 Controller 层
- `pleiades.app.season.card.module.card.service` — CardService（内部卡片聚合）、EpisodeCardService、SeasonCardService、MediaCardService
- `pleiades.app.season.card.module.feed.service.FeedService` — 关注 Feed 卡片
- `pleiades.app.season.card.module.follow.service.FollowService` — 关注状态
- `pleiades.app.season.card.module.inline.service` — InlineService / InlineServiceV2（Inline 播放器卡片）
- `pleiades.app.season.card.module.search.service.SearchCardService` — 搜索卡片聚合
- `pleiades.app.season.card.module.story.StoryService` — Story 播放列表
- `pleiades.app.season.card.module.comment.service.CommentCardService` — 评论区卡片
- `pleiades.app.season.card.module.ugc.CollectionListService` — UGC 合集列表

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
