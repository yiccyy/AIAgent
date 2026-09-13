# open.bangumi.review-job

## 入口卡

- app_id：`open.bangumi.review-job`
- 服务名：番剧/OGV 点评异步任务服务
- 入口属性：部分
- 负责范围：通过 PowerJob Worker 承载定时/触发式任务：媒资评分重算、电影排行榜更新、豆瓣评分同步、长评点赞排行等、消费 PgcReviewBinlog-T 等多个 Databus topic，实时处理评分变更、UGC 数据推送、ES 内容同步、订阅 VideoAggRecoRes-T 处理版权变更，订阅 ip-community-manager-T 同步 IP 社区数据、向 CommTemplate-T 发布动态媒资消息，向搜索 ES推送短评/长评内容
- 业务范围：通过 PowerJob Worker 承载定时/触发式任务：媒资评分重算、电影排行榜更新、豆瓣评分同步、长评点赞排行等、消费 PgcReviewBinlog-T 等多个 Databus topic，实时处理评分变更、UGC 数据推送、ES 内容同步、订阅 VideoAggRecoRes-T 处理版权变更，订阅 ip-community-manager-T 同步 IP 社区数据、向 CommTemplate-T 发布动态媒资消息，向搜索 ES推送短评/长评内容、通过 AdminController 提供 HTTP 接口手动触发各类任务
- 常见关键词：通过 PowerJob Worker 承载定时/触发式任务：媒资评分重算、电影排行榜更新、豆瓣评分同步、长评点赞排行等、消费 PgcReviewBinlog-T 等多个 Databus topic，实时处理评分变更、UGC 数据推送、ES 内容同步、订阅 VideoAggRecoRes-T 处理版权变更，订阅 ip-community-manager-T 同步 IP 社区数据、向 CommTemplate-T 发布动态媒资消息，向搜索 ES推送短评/长评内容、通过 AdminController 提供 HTTP 接口手动触发各类任务
- 常见标识：`VideoAggRecoRes-T`
- 首查判断：用户描述命中 番剧/OGV 点评异步任务服务 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

番剧/OGV 点评异步任务服务，通过 PowerJob（app-name: open.bangumi.review-job）调度定时任务，同时消费多个 Warp Databus topic 处理评分计算、排行榜更新、IP 社区同步、UGC 数据推送、ES 内容同步等异步流程。AdminController 提供 HTTP 接口用于手动触发任务。

#### 核心职责

- 通过 PowerJob Worker 承载定时/触发式任务：媒资评分重算、电影排行榜更新、豆瓣评分同步、长评点赞排行等
- 消费 `PgcReviewBinlog-T` 等多个 Databus topic，实时处理评分变更、UGC 数据推送、ES 内容同步
- 订阅 `VideoAggRecoRes-T` 处理版权变更，订阅 `ip-community-manager-T` 同步 IP 社区数据
- 向 `CommTemplate-T` 发布动态媒资消息，向搜索 ES（Search-Config 系列 topic）推送短评/长评内容
- 通过 AdminController 提供 HTTP 接口手动触发各类任务（评分计算、排行榜、Hive 数据同步等）

### 对外接口

#### HTTP 接口

| Controller | 路径前缀 | 说明 |
|-----------|---------|------|
| AdminController | `/pgc/admin/review`（推测） | 手动触发任务：评分重算、排行榜刷新、豆瓣评分同步、Hive 数据导入、治理任务等 |

#### RPC 接口

无对外 gRPC 接口。

### 核心直接下游

#### 依赖关系

#### 下游 RPC 服务

- `main.channel.baike` — 百科服务（optional）
- `community.service.favorite` — 收藏服务（optional）
- `pgc.service.card` — 卡片服务（optional）

#### 外部 HTTP 服务

- `uat-wormhole.bilibili.co` — Wormhole 消息推送
- `uat-api.bilibili.com` — 点评相关接口
- Berserker — Hive 数据查询（HTTP）
- 搜索服务（`uat-api.bilibili.co`）

#### 数据存储

| 存储 | 名称 / 数据库 | 用途 |
|------|------------|------|
| MySQL（读写分离） | `pgc_review`（reviewread / reviewwrite） | 点评、评分数据读写 |
| MySQL（只读） | `pgc_media`（mediaread / mediawrite） | 媒资基础数据 |
| MySQL | `bili2_platform`（biliplatform） | 番剧基础数据 |
| MySQL | `pgc_follow_push`（push.master） | 推送数据写入 |
| Memcache | pgc_common_mc | 缓存 |
| Redis | pgc_common_redis | 热点缓存 |
| Redisson | pgc_common_redis（media / review / reviewjd） | 分布式锁 |
| Databus（Warp sub） | PgcReviewBinlog-T / PgcReviewMediaScoreBinlog-T / PgcNewReviewMediaScoreCalBinlog-T / MediaRankEvent-Uat-T / Ogv-ip-community-operate-ugc-aid-list-T / VideoAggRecoRes-T / ip-community-manager-T / Ogv-ip-comunity-feed-content-T / Ogv-review-content-score-binlog-T / UpActReserveRelationTableMonitor-Uat-T | 消费评分/排行/社区/版权等各类事件 |
| Databus（Warp pub） | CommTemplate-T / Search-Config-Review-Short-Content-A-T / Search-Config-Ogv-Review-Long-Content-A-T | 发布动态消息及 ES 内容同步 |
| Taishan | ads_ogv_media_score_evaluate_a_hr / ads_ogv_bikan_score_stats_a_hr / ogv_review_recommend_degree | 媒资评分 Hive 数据、比看评分、推荐度 |

### 关键代码路径

- `pleiades.business.job.review.controller.AdminController` — HTTP 手动触发入口
- `pleiades.business.job.review.task.mediascore` — 媒资评分计算任务（MediaAvgScoreCalTask、ReviewScoreCalService 等）
- `pleiades.business.job.review.service.reviewscore` — 评分相关服务（DouBanScoreService、ReviewLikeRankScoreService、LongReviewTopService）
- `pleiades.business.job.review.service.movierank.MovieRankService` — 电影排行榜服务
- `pleiades.business.job.review.service.community` — 社区相关服务（IpCommunityFeedContentService、UgcAidDataPushService 等）
- `pleiades.business.job.review.newreviewscore.handler.ReviewBinlogHandler` — 评分 binlog 处理器

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
