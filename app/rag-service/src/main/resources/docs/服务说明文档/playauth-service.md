# playauth-service · 播放鉴权服务

## 入口卡

- app_id：`playauth-service`
- 服务名：播放鉴权服务
- 入口属性：是
- 负责范围：平台鉴权：当前平台是否支持播放、地区限制：根据用户 IP 地区，检查剧集、付费限制：用户是否已购买、VIP 风控：超级大会员设备数量限制
- 业务范围：平台鉴权：当前平台是否支持播放、地区限制：根据用户 IP 地区，检查剧集、付费限制：用户是否已购买、VIP 风控：超级大会员设备数量限制、清晰度限制：根据用户权益确定可用、DRM 登录检查：DRM 加密视频需要用户登录
- 常见关键词：平台鉴权：当前平台是否支持播放、地区限制：根据用户 IP 地区，检查剧集、付费限制：用户是否已购买、VIP 风控：超级大会员设备数量限制、清晰度限制：根据用户权益确定可用、DRM 登录检查：DRM 加密视频需要用户登录
- 常见标识：`app/playauth-service/`、`pgc/service.playauth`、`app/playauth-service/cmd/main.go`
- 首查判断：用户描述命中 播放鉴权服务 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 功能概述

playauth-service 是 OGV 播放域的核心鉴权服务。对外暴露 gRPC 接口，供 player-gateway 及其他需要判断播放权限的服务调用。

核心能力：**批量判断用户是否有权播放某批剧集**，综合以下维度：

1. **平台鉴权**：当前平台（iOS/Android/Web/OTT）是否支持播放
2. **地区限制**：根据用户 IP 地区，检查剧集的播放地区限制
3. **付费限制**：用户是否已购买（单集付费 / 大会员）
4. **VIP 风控**：超级大会员设备数量限制（防设备共享）
5. **清晰度限制**：根据用户权益确定可用的最高清晰度（qn）
6. **DRM 登录检查**：DRM 加密视频需要用户登录

### 对外接口

#### gRPC 接口

#### PlayAuth（批量播放鉴权）

```protobuf
// buf.bilibili.co/bapis/bapis-gen/pgc/service.playauth
service PlayAuth {
    rpc PlayAuth(AuthRequest) returns (AuthResponse);
}

message AuthRequest {
    repeated string ep_ids = 1;  // 要鉴权的剧集 ID 列表
    // 用户信息、平台信息、设备信息等...
}

message AuthResponse {
    map<int64, Result> result = 1;  // key: epId
}

message Result {
    int64 ep_id      = 1;
    bool  watch_right = 2;   // 是否有观看权限
    int32 qn         = 3;   // 最高可用清晰度
    // 限制原因、付费信息等...
}
```

#### AuthUnite（统一鉴权）

```protobuf
// buf.bilibili.co/bapis/bapis-gen/pgc/service.authunite
service AuthUnite {
    // 统一鉴权接口，供 player-gateway 使用
}
```

### 核心直接下游

#### 下游依赖服务

| 服务 | bapis 包 | 用途 |
|---|---|---|
| season-service | `pgc/service.season.season` | 剧季信息（状态、付费类型） |
| episode-service | `pgc/service.season.episode` | 剧集信息（付费类型、地区限制） |
| location-service | `pgc/service.location` | 用户地区判断 |
| pay-service | `pgc/service.pay` | 付费订单/大会员购买记录 |
| vip-info | `vip/service.vipinfo` | 大会员信息（等级、到期时间） |
| vip-privilege | `vip/privilege.service` | 大会员权益详情 |
| vip-ads | `vip/ads.service` | VIP 广告权益 |
| operation-service | `pgc/service.operation` | 运营配置 |
| activity-resource | `pgc/service.activity.resource`（内部路径） | 活动资源策略 |
| tv-service | `tv/service` | TV 超级大会员信息 |
| ott-service | `ott/service` | OTT 设备服务 |

### 关键代码路径

#### 内部模块

#### service/（业务逻辑层）

| 文件/包 | 职责 |
|---|---|
| `service.go` | Service 结构体、New()、Wire Provider Set |
| `playauth.go` | PlayAuth 核心流程，多维度批量鉴权 |
| `playauth_query_data.go` | 并行获取所有依赖数据（GetPlayAuthDependData） |
| `playauth_valid_request.go` | 请求参数验证和初始化 |
| `authunite.go` | AuthUnite 接口实现 |
| `content/` | 内容服务（分 OGV 和 UGC 两类） |
| `content/ogv/` | OGV 内容鉴权（番剧/影视付费检查） |
| `content/ugc/` | UGC 内容鉴权（UP 主视频） |
| `right/` | 权益服务，整合各类权益判断 |
| `right/watchright/` | 观看权益（是否可以观看） |
| `right/qnright/` | 清晰度权益（最高可用清晰度） |
| `right/cacheright/` | 权益缓存层 |
| `rightprovider/` | 权益提供方，封装外部 RPC 数据获取 |

#### dao/（数据访问层）

| 文件 | 职责 |
|---|---|
| `dao.go` | Dao 接口定义和 New() |
| `db.go` | 数据库访问 |
| `grpc.go` | gRPC 客户端初始化汇总 |
| `grpc_ogv_season.go` | season-service gRPC 客户端 |
| `grpc_ogv_ep.go` | episode-service gRPC 客户端 |
| `grpc_pay.go` | pay-service gRPC 客户端 |
| `grpc_vip.go` | vip-service gRPC 客户端 |
| `grpc_vip_ads.go` | vip-ads gRPC 客户端 |
| `grpc_vip_privilege.go` | vip-privilege gRPC 客户端 |
| `grpc_location.go` | location-service gRPC 客户端 |
| `grpc_operation_dict.go` | operation-service gRPC 客户端 |
| `grpc_ott.go` | ott-service gRPC 客户端 |
| `grpc_activity_resource.go` | activity-resource gRPC 客户端 |

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 配置文件

| 文件 | 关键配置 |
|---|---|
| `application.toml` | `demoExpire`、`time_agent_section_id` |
| `db.toml` | 数据库连接（DSN、连接池） |
| `grpcDep.toml` | gRPC Server 地址（`[Server] addr = "0.0.0.0:9000"`）及各下游客户端配置 |
| `http.toml` | HTTP Server（健康检查用，`[Server] addr = "0.0.0.0:9000"`） |
| `redis.toml` | Redis 连接配置 |
| `memcache.toml` | Memcache 连接配置 |

### 鉴权流程详解

```go
func (s *Service) PlayAuth(ctx, req) (*AuthResponse, error) {
    // 1. 验证请求
    request, err := ValidAndInitRequest(ctx, req)

    // 2. 并行获取所有依赖数据
    depData, err := s.GetPlayAuthDependData(ctx, request)

    // 3. 初始化结果（默认全部可播放）
    res := make(map[int64]*pb.Result)
    initRes(epIds, res)     // WatchRight = true

    // 4. 各维度鉴权（任一失败则修改对应 epId 的结果）
    s.batchCheckOgvPlatform(...)   // 平台鉴权
    s.batchCheckOgvLocation(...)   // 地区限制
    s.batchCheckOgvPay(...)        // 付费限制
    s.batchCheckVipRisk(...)       // VIP 风控
    s.batchCheckOgvQuality(...)    // 清晰度限制
    s.batchDrmIsLoginCheck(...)    // DRM 登录检查

    return &AuthResponse{Result: res}, nil
}
```

### 启动初始化

```go
// main.go 初始化顺序
log.Init(nil)          // 日志
trace.Init(nil)        // 链路追踪
paladin.Init()         // 配置中心
navigator.Init(nil)    // 服务发现
quota.Init()           // 限流
di.InitApp()           // Wire 依赖注入（启动 gRPC + HTTP Server）
```
