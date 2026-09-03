# main.bangumi.season-gateway

## 入口卡

- app_id：`main.bangumi.season-gateway`
- 服务名：番剧/OGV 内容的对外 HTTP 网关
- 入口属性：是
- 负责范围：来自 App/Web/小程序、处理番剧详情、分集、播放器、推荐、排行、搜索等 C 端核心场景、实验层逻辑，按 buvid/mid 分流到不同推荐策略、对接广告服务，在播放页、相关推荐等场景注入广告数据
- 业务范围：来自 App/Web/小程序、处理番剧详情、分集、播放器、推荐、排行、搜索等 C 端核心场景、实验层逻辑，按 buvid/mid 分流到不同推荐策略、对接广告服务，在播放页、相关推荐等场景注入广告数据、内部 RPC 接口供平台内部服务调用
- 常见关键词：来自 App/Web/小程序、处理番剧详情、分集、播放器、推荐、排行、搜索等 C 端核心场景、实验层逻辑，按 buvid/mid 分流到不同推荐策略、对接广告服务，在播放页、相关推荐等场景注入广告数据、内部 RPC 接口供平台内部服务调用
- 常见标识：`app_id`、`main.bangumi.season-gateway`、`season`、`HTTP`、`gRPC`、`pleiades.business.gateway.season`、`RPC`、`buvid`
- 首查判断：用户描述命中 番剧/OGV 内容的对外 HTTP 网关 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

番剧/OGV 内容的对外 HTTP 网关，负责聚合下游 RPC 服务数据，向客户端（App、Web、小程序等）提供番剧详情页、播放页、推荐、搜索、排行榜等核心 C 端接口。

#### 核心职责

- 接收来自 App/Web/小程序的 HTTP 请求，聚合下游 RPC 数据后返回结构化响应
- 处理番剧详情、分集、播放器、推荐、排行、搜索等 C 端核心场景
- 管理实验层（AB 实验）逻辑，按 buvid/mid 分流到不同推荐策略
- 对接广告（CM）服务，在播放页、相关推荐等场景注入广告数据
- 提供内部 RPC 接口（RecommendRpcController / PlayerCardInternalController）供平台内部服务调用

### 对外接口

#### HTTP 接口

| Controller | 说明 |
|-----------|------|
| SeasonController | 番剧 Season 详情页接口（基本信息、剧集列表、角色、评分等） |
| EpisodeController | 分集详情接口 |
| PlayerController | 播放器页接口（播放信息、播放器 Card、相关推荐） |
| PlayerCardInternalController | 播放器 Card 内部接口，供平台内部服务调用 |
| IndexController | 番剧首页/索引页接口 |
| RecommendController | 相关推荐接口（App 端） |
| WebRecommendController | 相关推荐接口（Web 端） |
| RankController | 番剧排行榜接口 |
| SearchController | 番剧搜索接口 |
| CharacterController | 角色详情与相关内容接口 |

#### RPC 接口

| Service | 说明 |
|---------|------|
| RecommendRpcController | 对内 gRPC 接口，提供推荐数据给平台内其他服务 |

### 核心直接下游

#### 依赖关系

#### 下游 RPC 服务

- `datacenter.abserver-service.abserver-service` — AB 实验分流服务（optional）
- `pgc.service.operation` — 运营服务（direct: 127.0.0.1:9001，本地联调）

#### 外部 HTTP 服务

- `open.bilibili.co` — 开放平台
- `api.bilibili.co` — 内部 API（分享、音乐等）
- `data-test.bilibili.co` — 排行榜数据
- `uat-mall.bilibili.co` — 商品服务
- `uat-manga.bilibili.co` — 漫画服务
- `www.uat.missevan.com` — 猫耳FM
- `bangumi.bilibili.com` — 番剧 API
- `uat-api.bilibili.co` / `uat-api.bilibili.com` — 索引、fairy 聚合接口

#### 数据存储

- MySQL：`pgc_media`（媒资数据库，只读）
- Redis：`uat-redis` 集群（single / all / common 三个连接池）
- Kafka：无（本服务不直接生产/消费消息）

### 关键代码路径

- `src/main/java/pleiades/business/gateway/season/controller/` — HTTP 接口层（所有 Controller）
- `src/main/java/pleiades/business/gateway/season/service/` — 业务聚合逻辑层
- `src/main/java/pleiades/business/gateway/season/integration/` — 下游 RPC / HTTP 调用封装
- `src/main/resources/application.yml` — 主配置（端口、RPC、HTTP 客户端、Redis、MySQL、AB 实验）

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

| 日期 | 更新内容 |
|------|---------|
| 2026-03-12 | 初始生成 |

> 本文件由 Claude Code 自动生成，最后更新：2026-03-12。应用发生迭代后请同步更新本文件。
