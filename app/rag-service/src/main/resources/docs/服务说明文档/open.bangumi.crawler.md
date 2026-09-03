# open.bangumi.crawler

## 入口卡

- app_id：`open.bangumi.crawler`
- 服务名：番剧内容爬虫服务
- 入口属性：否
- 负责范围：电影简介爬取：通过猫眼搜索 API 精确匹配电影标题，提取电影详情页、剧集分集信息爬取：从百度百科 /item/{title} 页面提取 dramaSerialList 剧集列表，解析各集标题与简介，按顺序与 DB 中分集记录匹配并写入、多义词处理：百度百科存在同名词条时，枚举所有多义词 href 并递归搜索匹配动画类型词条、年份一致性校验：从百度百科提取"出品时间"/"播放期间"/"首播时间"与 DB 中 releasedate 比对，不一致时写入"年份信息比对失败"标记
- 业务范围：电影简介爬取：通过猫眼搜索 API 精确匹配电影标题，提取电影详情页、剧集分集信息爬取：从百度百科 /item/{title} 页面提取 dramaSerialList 剧集列表，解析各集标题与简介，按顺序与 DB 中分集记录匹配并写入、多义词处理：百度百科存在同名词条时，枚举所有多义词 href 并递归搜索匹配动画类型词条、年份一致性校验：从百度百科提取"出品时间"/"播放期间"/"首播时间"与 DB 中 releasedate 比对，不一致时写入"年份信息比对失败"标记、全量/单类型执行：接口支持 type=2 仅运行电影爬虫，不传或 type<=0 则全量爬取所有番剧类型
- 常见关键词：电影简介爬取：通过猫眼搜索 API 精确匹配电影标题，提取电影详情页、剧集分集信息爬取：从百度百科 /item/{title} 页面提取 dramaSerialList 剧集列表，解析各集标题与简介，按顺序与 DB 中分集记录匹配并写入、多义词处理：百度百科存在同名词条时，枚举所有多义词 href 并递归搜索匹配动画类型词条、年份一致性校验：从百度百科提取"出品时间"/"播放期间"/"首播时间"与 DB 中 releasedate 比对，不一致时写入"年份信息比对失败"标记、全量/单类型执行：接口支持 type=2 仅运行电影爬虫，不传或 type<=0 则全量爬取所有番剧类型
- 常见标识：`app_id`、`HTTP`、`gRPC`、`baike.baidu.com`
- 首查判断：用户描述命中本服务职责范围时，优先先查本服务确认请求和下游证据。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

番剧内容爬虫服务，负责从猫眼（maoyan.com）和百度百科（baike.baidu.com）爬取番剧/电影的剧集简介（evaluate）和分集信息，写入 `pgc_media` 数据库（media master 数据源）。支持全量爬取或按番剧类型（如仅电影）单独运行，通过 HTTP 接口手动触发，爬取任务异步执行。使用 Jsoup 进行 HTML 解析，限速 2 次/秒。

#### 核心职责

1. **电影简介爬取**：通过猫眼搜索 API 精确匹配电影标题，提取电影详情页的 `<span class="dra">` 简介文本，写入 `pgc_media` 表。
2. **剧集分集信息爬取**：从百度百科 `/item/{title}` 页面提取 `dramaSerialList` 剧集列表，解析各集标题与简介，按顺序与 DB 中分集记录匹配并写入。
3. **多义词处理**：百度百科存在同名词条时（如动画/漫画/游戏），枚举所有多义词 href 并递归搜索匹配动画类型词条。
4. **年份一致性校验**：从百度百科提取"出品时间"/"播放期间"/"首播时间"与 DB 中 release_date 比对，不一致时写入"年份信息比对失败"标记。
5. **全量/单类型执行**：接口支持 `type=2` 仅运行电影爬虫，不传或 type<=0 则全量爬取所有番剧类型（番剧、电影、国创、纪录片等）。

### 对外接口

#### HTTP Controller

| Controller | 路由前缀 | 端点 | 说明 |
|---|---|---|---|
| ReptileController | `/pgc/crawler/desc` | `GET /season` | 触发爬虫（`?type=2` 仅爬电影；不传则全量），异步执行，立即返回 |

#### gRPC Service

无对外 gRPC 服务。

### 核心直接下游

#### 依赖关系

#### 下游 RPC

无 RPC 调用。

#### 外部 HTTP（爬虫目标）

| 地址 | 用途 |
|---|---|
| `https://maoyan.com/query?kw=...` | 猫眼搜索，获取电影匹配结果及详情 URL |
| `https://maoyan.com/{film-path}` | 猫眼电影详情页，提取 `<span class="dra">` 简介 |
| `https://baike.baidu.com/item/{title}` | 百度百科，提取剧集分集信息（dramaSerialList）及年份 |

#### 数据存储

| 类型 | 标识 | 说明 |
|---|---|---|
| MySQL (season 数据源) | `10.150.19.29:3308/bili2_platform`（cluster: mdb-cluster-name） | 番剧主库，读取各类型 Season 列表（`t_*_season2`）及分集表 |
| MySQL (media master 数据源) | `10.150.19.29:3308/pgc_media`（cluster: media_dbs） | 媒资库，写入爬取的剧集简介数据 |

### 关键代码路径

```
app/crawler/src/main/java/ogv/app/crawler/
├── controller/
│   └── ReptileController.java        # GET /pgc/crawler/desc/season，触发爬虫（异步）
├── service/
│   └── ReptileService.java           # 猫眼/百度百科爬取逻辑，Jsoup 解析，限速2次/秒
├── mapper/
│   ├── season/SeasonMapper.java      # 从 bili2_platform 读取 Season/Episode 列表
│   └── media/master/MediaMasterMapper.java  # 写入爬取结果到 pgc_media
├── constants/
│   └── SeasonTable.java              # allSeasonTable/allEpisodeTable 类型到表名映射
├── enums/
│   └── SeasonTypeEnum.java           # 番剧类型枚举（MOVIE=2 等）
├── config/
│   ├── SeasonDataSourceConfig.java
│   └── MediaMasterDataSourceConfig.java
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
