# open.bangumi.media-search-job

## 入口卡

- app_id：`open.bangumi.media-search-job`
- 服务名：媒资搜索索引 Job
- 入口属性：否
- 负责范围：媒资风格标签迁移：将旧风格 ID 映射为新风格 ID 并批量写入 pgcmedia 库、稿件搜索属性同步：调用 HTTP 接口批量修改稿件、媒资/Season 搜索索引发布：向 MediaSearch-T Topic 发布索引消息，支持单条及后门触发、消费多路 Databus 消息，实现搜索索引的实时增量更新
- 业务范围：媒资风格标签迁移：将旧风格 ID 映射为新风格 ID 并批量写入 pgcmedia 库、稿件搜索属性同步：调用 HTTP 接口批量修改稿件、媒资/Season 搜索索引发布：向 MediaSearch-T Topic 发布索引消息，支持单条及后门触发、消费多路 Databus 消息，实现搜索索引的实时增量更新
- 常见关键词：媒资风格标签迁移：将旧风格 ID 映射为新风格 ID 并批量写入 pgcmedia 库、稿件搜索属性同步：调用 HTTP 接口批量修改稿件、媒资/Season 搜索索引发布：向 MediaSearch-T Topic 发布索引消息，支持单条及后门触发、消费多路 Databus 消息，实现搜索索引的实时增量更新
- 常见标识：`app_id`、`season`、`HTTP`、`gRPC`、`Season`、`ID`、`Topic`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

媒资搜索索引 Job，负责将 PGC 媒资（Season、Media）的搜索相关数据同步到搜索平台（天马/天兔等），包括风格标签同步、稿件搜索属性修改（天马推荐、搜索开关）及媒资/Season 索引发布。同时消费 Databus 消息，实现数据变更的实时索引更新。

#### 核心职责

- 媒资风格标签迁移：将旧风格 ID 映射为新风格 ID 并批量写入 pgc_media 库。
- 稿件搜索属性同步：调用 HTTP 接口批量修改稿件的天马推荐和搜索开关属性。
- 媒资/Season 搜索索引发布：向 `MediaSearch-T` Topic 发布索引消息，支持单条及后门触发。
- 消费多路 Databus 消息（Season 变更、媒资变更、稿件归档），实现搜索索引的实时增量更新。

### 对外接口

#### HTTP Controller 表格

| Controller | 路由前缀 | 主要功能 |
|---|---|---|
| `JobController` | `/job` | 风格标签批量同步（`/job/style`）、稿件天马属性批量修改（`/job/sync/tianma`、`/job/admin/archive/tianma`）、标签同步（`/job/sync/tag`）、媒资索引发布（`/job/publish/media`）、Season 索引后门发布（`/job/publish/season/backdoor`） |

#### RPC Service 表格

无对外暴露的 gRPC Service。

### 核心直接下游

#### 依赖关系

#### 下游 RPC 调用

无。

#### 外部 HTTP 调用

| 标识 | 用途 |
|---|---|
| `archive` | 稿件服务接口（uat-api.bilibili.co），天马属性修改 |

#### 数据存储

| 类型 | 标识 | 数据库/集群 |
|---|---|---|
| MySQL Master | `media.master` | pgc_media（cluster: fat-db） |
| MySQL Slave/Offline | `media.slave` | pgc_media（cluster: fat-db） |

#### 消息队列（Databus 消费）

| Topic | Group | 用途 |
|---|---|---|
| Pgc-T | Pgc-OpenBangumi-MediaSearch-S | Season 变更触发索引更新 |
| Pgc-T | Pgc-OgvOgv-MediaSearchArchive-S | Season + 稿件归档索引更新 |
| PgcMedia-T | PgcMedia-OpenBangumi-MediaSearch-S | 媒资变更触发索引更新 |

#### 消息队列（Databus 发布）

| Topic | Group | 用途 |
|---|---|---|
| MediaSearch-T | MediaSearch-OpenBangumi-P | 发布媒资搜索索引消息 |

### 关键代码路径

```
app/season/job/media-search/src/main/java/pleiades/app/job/media/search/
├── controller/
│   └── JobController.java              # HTTP 触发接口（风格同步、天马同步、索引发布）
├── module/
│   ├── bangumi/service/ArchiveService.java   # 稿件天马属性批量同步逻辑
│   ├── media/
│   │   ├── mapper/master/MediaMasterMapper.java  # pgc_media Master 写入
│   │   ├── mapper/offline/MediaMapper.java        # pgc_media Slave 读取
│   │   ├── model/MediaStyle.java                  # 媒资风格模型
│   │   └── model/MediaRStyle.java                 # 媒资旧风格模型
│   ├── search/service/SearchPublishService.java   # 搜索索引发布服务
│   └── http/HttpService.java                      # HTTP 调用封装（天马接口）
├── scheduler/FtpScheduler.java         # （已注释停用）FTP 文件定时上传
└── src/main/resources/
    ├── application.yml                 # 数据库、Databus、HTTP 客户端配置
    └── env.properties                  # 环境变量（app_id, zone, deploy_env 等）
```

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
