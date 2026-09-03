# ogv.ogv.video-servant

## 入口卡

- app_id：`ogv.ogv.video-servant`
- 服务名：视频资产服务
- 入口属性：否
- 负责范围：视频物料、集成视频云 BVC，处理视频转码回调及视频拉取流程、视频特征数据，支持批量添加和 AI 生成、音频物料，包括音频信息查询、角色音频绑定/排序、背景音创建等
- 业务范围：视频物料、集成视频云 BVC，处理视频转码回调及视频拉取流程、视频特征数据，支持批量添加和 AI 生成、音频物料，包括音频信息查询、角色音频绑定/排序、背景音创建等、短视频素材库及外部供应商账号与授权体系、消费多路 Databus 消息，维护视频资产数据一致性
- 常见关键词：视频物料、集成视频云 BVC，处理视频转码回调及视频拉取流程、视频特征数据，支持批量添加和 AI 生成、音频物料，包括音频信息查询、角色音频绑定/排序、背景音创建等、短视频素材库及外部供应商账号与授权体系、消费多路 Databus 消息，维护视频资产数据一致性
- 常见标识：`app_id`、`ogv.ogv.video-servant`、`season`、`video-servant`、`gRPC`、`HTTP`、`pleiades.business.video.servant`、`VideoMaterial`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

视频资产服务（video-servant）是 OGV 视频资产管理的核心 Servant，负责视频物料（VideoMaterial）的全生命周期管理，包括视频创建/更新/状态跟踪、视频特征（highlight/feature）管理、音频物料管理、短视频素材与供应商管理，以及与视频云（BVC）的集成。同时提供视频构建（VideoConstruction）相关的 AI 辅助功能。

#### 核心职责

- 管理视频物料的完整生命周期：创建、更新、状态变更、与媒资绑定、视频关联关系维护。
- 集成视频云 BVC（BvcFlow / BvcVod），处理视频转码回调（fetch2 callback）及视频拉取流程。
- 管理视频特征数据（Highlight 精彩片段、Feature 自定义特征），支持批量添加和 AI 生成。
- 管理音频物料，包括音频信息查询、角色音频绑定/排序、背景音创建等。
- 管理短视频素材库及外部供应商（ExternalSupplier）账号与授权体系。
- 消费多路 Databus 消息（视频状态变更、稿件变更、素材状态、视频构建变更等），维护视频资产数据一致性；发布视频相关变更事件。

### 对外接口

#### HTTP Controller

| Controller | 路由前缀 | 主要功能 |
|---|---|---|
| AudioHttpController | /pgc/admin/video/audio | 音频物料创建 |
| AutoProductController | /pgc/admin/video（含子路径） | 视频批量生产、特征导入、高光 AI 创建、视频过滤器批量操作 |
| BvcFlowFetch2CallbackController | /pgc/admin/video | BVC 视频拉取回调处理 |

#### RPC Service（gRPC）

| Controller | gRPC 服务 | 主要功能 |
|---|---|---|
| VideoController | pgc.servant.video.Video | 视频 CRUD、物料信息查询、关联关系管理、特征增删改查、Highlight 管理、视频过滤器、来源变更、视频构建、AI 构建查询、字幕查询、相关稿件账号查询、枚举值管理 |
| AudioRpcController | pgc.servant.video.Audio | 音频信息查询、音频物料搜索、音频绑定视频、角色音频 CRUD、背景音 CRUD |
| ShortVideoController | pgc.servant.video.InternalShortVideo | 短视频素材 CRUD、下载 URL 获取、外部供应商 CRUD、供应商账号管理与授权 |

### 核心直接下游

#### 依赖关系

#### 下游 RPC（调用方）

| 服务 app_id | 用途 |
|---|---|
| ogv.season.servant | Season Servant，剧集/季度信息 |
| ogv.ogv.media-servant | 媒资信息查询 |
| videoup.open.service | 视频上传服务 |

#### 外部 HTTP 客户端

| 客户端 key | 地址/用途 |
|---|---|
| bvcFlow | uat-bvcflow-driver3.bilibili.co，BVC 流程驱动 |
| bvcVod | uat-bvc-vod-resource.bilibili.co，BVC VOD 资源 |
| archive | uat-archive.api.bilibili.co，稿件（Archive）服务 |
| upload | uat-api.bilibili.co，上传服务 |
| manager | uat-manager.bilibili.co，管理端 |
| annotation | uat-manager.bilibili.co，标注服务 |
| elasticSearch | datacenter.search-plat.search-proxy（discovery），ES 搜索 |
| videoupadmin | main.archive.videoup-admin（discovery），视频上传管理 |
| airiskrecognition | ai-gateway.bilibili.co，AI 风险识别 |
| rawvideo | uat-raw-video.bilibili.co，原始视频服务 |
| robot | qyapi.weixin.qq.com，企业微信机器人通知 |

#### 数据存储

| 存储 | 数据库/集群 | 说明 |
|---|---|---|
| MySQL | ogv_video（season_dbs） | 视频资产主库 |
| Redis Cluster | pgc_common_redis（common） | 通用缓存 |
| Redis Cluster | pgc_common_redis（lock） | 分布式锁 |
| Kafka | r_ogv.rts_ogv_video_material | 视频物料反馈（消费） |
| Kafka | r_ogv.rts_ogv_video_material | 视频 AI 高光（消费，group: video_ai_highlight_add） |
| Databus（消费） | Bvc2Ogv-T | BVC 视频状态回调 |
| Databus（消费） | Annotation-Copyright-T | 标注版权事件 |
| Databus（消费） | ArchiveV2-T | 稿件变更 |
| Databus（消费） | videoupEvent-T | 视频上传事件 |
| Databus（消费） | VideoMaterialStatusChange-Uat-T | 视频物料状态变更 |
| Databus（消费） | Video-Construction-Binlog-UAT-T | 视频构建 binlog |
| Databus（消费） | MediaStatusChange-Uat-T | 媒资状态变更 |
| Databus（发布） | VideoRelated-T | 视频关联关系变更 |
| Databus（发布） | Ogv2Bvc-T | 音频提交到 BVC |
| Databus（发布） | Video-SourceChange-T | 视频来源变更 |
| Databus（发布） | Video-Construction-DataChange-UAT-T | 视频构建数据变更 |
| Databus（发布） | Video-CoverText-Material-T | 封面文字物料 |
| Databus（发布） | VideoFilterEvent-T | 视频过滤器变更 |
| BOSS 对象存储 | ogv-shortvideo（uat-boss.bilibili.co） | 短视频文件存储 |

### 关键代码路径

```
app/season/video-servant/src/main/java/pleiades/business/video/servant/
├── facade/
│   ├── VideoController.java               # gRPC Video 服务实现（核心）
│   ├── AudioRpcController.java            # gRPC Audio 服务实现
│   └── ShortVideoController.java          # gRPC 短视频/供应商服务实现
├── web/
│   ├── AudioHttpController.java           # HTTP 音频接口
│   ├── AutoProductController.java         # HTTP 批量生产/特征导入
│   └── BvcFlowFetch2CallbackController.java  # BVC 回调接口
├── service/
│   ├── VideoMaterialService.java          # 视频物料服务
│   ├── VideoHighlightService.java         # Highlight 服务
│   ├── VideoFeatureService.java           # 特征服务
│   └── shortvideo/                        # 短视频业务服务
├── integration/
│   ├── BvcIntegration.java                # BVC 集成
│   ├── ArchiveIntegration.java            # 稿件集成
│   ├── MediaServantRpcIntegration.java    # media-servant RPC
│   └── SeasonServantRpcIntegration.java   # season-servant RPC
├── processor/                             # Databus/Kafka 消息处理
└── Application.java
```

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
