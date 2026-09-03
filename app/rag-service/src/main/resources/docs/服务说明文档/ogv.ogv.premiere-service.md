# ogv.ogv.premiere-service

## 入口卡

- app_id：`ogv.ogv.premiere-service`
- 服务名：首播/首映服务
- 入口属性：是
- 负责范围：首播 Episode、通过 Broadcast/推送服务向直播房间下发弹幕控制指令，驱动客户端实时展示首播效果、对外提供 HTTP和 gRPC双协议状态查询，支持单个及批量 epid 查询、内部 REST 接口，供运营/媒资侧查询 Episode 是否为首播剧集
- 业务范围：首播 Episode、通过 Broadcast/推送服务向直播房间下发弹幕控制指令，驱动客户端实时展示首播效果、对外提供 HTTP和 gRPC双协议状态查询，支持单个及批量 epid 查询、内部 REST 接口，供运营/媒资侧查询 Episode 是否为首播剧集、内置延迟队列，对首播更新事件进行重试推送，保证消息可靠到达
- 常见关键词：首播 Episode、通过 Broadcast/推送服务向直播房间下发弹幕控制指令，驱动客户端实时展示首播效果、对外提供 HTTP和 gRPC双协议状态查询，支持单个及批量 epid 查询、内部 REST 接口，供运营/媒资侧查询 Episode 是否为首播剧集、内置延迟队列，对首播更新事件进行重试推送，保证消息可靠到达
- 常见标识：`app_id`、`HTTP`、`gRPC`、`Episode`、`StatusRpcController`、`ep_id`
- 首查判断：用户描述命中 首播/首映服务 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

首播/首映服务，负责管理 OGV 视频的"首播（Premiere）"状态机，实时向客户端推送首播进度与状态变更，并通过 Broadcast 推送弹幕控制指令（CMD）。同时暴露 HTTP 和 gRPC 双协议接口供上游网关及内部服务调用。

#### 核心职责

1. 维护首播 Episode 的状态机（未开始 → 直播中 → 结束），通过 Redis 持久化首播状态与进度。
2. 通过 Broadcast/推送服务向直播房间下发弹幕控制指令（start、online、update、emergency），驱动客户端实时展示首播效果。
3. 对外提供 HTTP（StatusRestController）和 gRPC（StatusRpcController / StatusMossController）双协议状态查询，支持单个及批量 ep_id 查询。
4. 暴露内部 REST 接口（StatusInternalRestController），供运营/媒资侧查询 Episode 是否为首播剧集。
5. 内置延迟队列（DelayService + BucketDao），对首播更新事件进行重试推送，保证消息可靠到达。

### 对外接口

#### HTTP Controllers

| Controller | 路径前缀 | 主要端点 |
|---|---|---|
| StatusRestController | `pgc/premiere` | `GET /status?ep_id=`（查询首播状态，携带 buvid） |
| StatusInternalRestController | `pgc/internal/premiere` | `GET /info?ep_id=`（查询该 ep 是否为首播，内部使用） |

#### RPC Services（gRPC 服务端）

| Service | 实现类 | 主要方法 |
|---|---|---|
| pgc.service.premiere.Premiere（内部协议） | StatusRpcController | `status`（单查）、`batchStatus`（批量查）、`pushEvent`（推送事件：start/online/update/emergency）、`update`（触发更新重试）、`emergency`（紧急推送）、`premiereInfo`（是否首播）|
| bilibili.pgc.service.premiere.v1.Premiere（Moss 协议） | StatusMossController | `status`（携带设备信息，供 Moss 框架调用） |

### 核心直接下游

#### 依赖关系

#### 下游 RPC（客户端）

| 服务 | 对应 RPCService 类 |
|---|---|
| pgc/service.season.season | — |
| pgc/service.season.episode | EpisodeRpcService |

#### 外部 HTTP 客户端

| 客户端 | 用途 |
|---|---|
| broadcast（`http.client.broadcast`） | 向 Broadcast 服务下发弹幕 CMD 消息 |

#### 数据存储

| 类型 | 说明 |
|---|---|
| Redis（`redis.premiere`） | 首播状态、在线人数、进度、CMD 房间 ID 等核心数据；集群地址来自配置 |
| Redis（`redis.bangumi`） | 番剧公共缓存（如 ep 基本信息） |
| Broadcast / bilibili.broadcast.message.ogv | 推送通道（CMD Body 协议） |

### 关键代码路径

```
app/premiere/service/src/main/java/ogv/app/service/premiere/
├── controller/
│   ├── StatusRestController.java         # HTTP - 外部状态查询
│   ├── StatusInternalRestController.java # HTTP - 内部首播判断
│   ├── StatusRpcController.java          # gRPC - 内部协议（Premiere proto）
│   └── StatusMossController.java         # gRPC - Moss 协议（v1 Premiere proto）
├── module/
│   ├── premiere/                         # 首播核心逻辑（PremiereService, FakeOnlineService...）
│   ├── episode/                          # Episode 信息查询与缓存（EpisodeService, Cache）
│   ├── broadcast/                        # Broadcast 推送封装（BroadcastService, BroadcastApi）
│   ├── delay/                            # 延迟重试队列（DelayService, BucketDao）
│   └── rpc/                             # 下游 gRPC 客户端
├── config/                              # Redis 配置、Broadcast 配置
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
