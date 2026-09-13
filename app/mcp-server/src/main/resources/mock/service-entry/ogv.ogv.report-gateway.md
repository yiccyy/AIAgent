# ogv.ogv.report-gateway

## 入口卡

- app_id：`ogv.ogv.report-gateway`
- 服务名：OGV 内容上报网关
- 入口属性：是
- 负责范围：App 端杜比行为上报请求，解密参数后完成签名验证、Web 端杜比行为上报请求，识别登录态 mid、passport identify RPC 解析 accesskey 获取 mid，确保上报行为关联到实际用户、将解析后
- 业务范围：App 端杜比行为上报请求，解密参数后完成签名验证、Web 端杜比行为上报请求，识别登录态 mid、passport identify RPC 解析 accesskey 获取 mid，确保上报行为关联到实际用户、将解析后
- 常见关键词：App 端杜比行为上报请求，解密参数后完成签名验证、Web 端杜比行为上报请求，识别登录态 mid、passport identify RPC 解析 accesskey 获取 mid，确保上报行为关联到实际用户、将解析后
- 常见标识：`ogv.ogv.report-gateway`、`app/report/gateway`、`ogv.app.gateway.report`、`identify`
- 首查判断：用户描述命中 OGV 内容上报网关 的职责范围时，可先查本服务。
- 分流原则：先在本服务确认请求、接口版本、下游调用与最终响应，再按证据转向具体下游或数据所有方。

## 详情卡

### 服务职责

#### 应用概述

OGV 内容上报网关，当前主要提供杜比音效（Dolby）相关行为的上报接口，接受来自 App 端（加密 octet-stream）和 Web 端（CSRF 校验）的上报请求，通过 infoc 记录行为日志，并依赖 passport 服务鉴别用户身份。

#### 核心职责

- 接收 App 端杜比行为上报请求（AES 加密 octet-stream），解密参数后完成签名验证
- 接收 Web 端杜比行为上报请求（CSRF 校验），识别登录态 mid
- 调用 passport `identify` RPC 解析 access_key 获取 mid，确保上报行为关联到实际用户
- 将解析后的杜比行为数据（seasonId、epId、aid、cid、scene）写入 infoc 行为日志

### 对外接口

#### HTTP Controller

| Controller | 路由前缀 | 主要方法 | 说明 |
|-----------|---------|---------|------|
| `DolbyController` | `POST /pgc/report` | `/dolby`（App 端，`application/octet-stream`）、`/web/dolby`（Web 端，`@Identify(csrf=true)`） | 杜比行为上报（播放场景 scene 上报） |

#### RPC Service

无。

### 核心直接下游

#### 依赖关系

#### 下游 RPC

| 服务名 | Proto | 用途 |
|-------|-------|------|
| `passport.service.identify` | `IdentifyGrpc` | 解析 access_key 获取 mid（`getTokenInfo`）、解析 Cookie 获取用户信息（`getCookieInfo`） |

#### 外部 HTTP

| 名称 | Host | 用途 |
|------|------|------|
| `open` | `http://uat-open.bilibili.co` | 开放平台接口 |
| `msm` | `http://uat-api.bilibili.co` | 主站接口 |

#### 数据存储

| 类型 | 标识 | 说明 |
|------|------|------|
| infoc | `log/recordio/data.log` | 杜比行为埋点日志（recordio 格式） |

### 关键代码路径

- 上报入口：`ogv/app/gateway/report/controller/DolbyController.java`
- infoc 日志服务：`ogv/app/gateway/report/module/dolby/DolbyInfocService.java`
- passport RPC 鉴权：`ogv/app/gateway/report/api/rpc/AppIdentifyService.java`
- AES 签名解密工具：`ogv/app/gateway/report/utility/SignEncoder.java`
- 应用配置（key/iv/signToken）：`ogv/app/gateway/report/config/properties/AppProperties.java`
- 配置文件：`src/main/resources/application.yml`

### 日志关联字段

- 以 `app_id`、接口路径、业务主键、`trace_id` 和下游目标为主。
- 若原文未明确记录专用字段，则先按服务职责中的关键标识组合查询。

### 知识边界

- 本文仅整理当前语料中明确写出的事实。
- 未在原文确认的调用条件、错误码、降级语义和完整分支，不作推断。

### 更新记录

> 本文件由 Claude Code 自动生成，最后更新：2026-03-13。应用发生迭代后请同步更新本文件。
