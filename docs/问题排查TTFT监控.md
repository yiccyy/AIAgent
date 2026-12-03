# 问题排查 TTFT 监控

## 统计口径

问题排查 TTFT 表示新建问题排查任务从进入任务生命周期服务，到首段非空、非闲聊回答成功写入 SSE 的服务端耗时。

执行步骤：

1. 新任务进入时使用单调时钟记录起点。
2. Harness 根据 `chatResponse` 排除普通闲聊，不根据回答文本猜测类型。
3. 首个非空 `content_delta` 或携带回答的非闲聊终态事件成功写入 SSE 后结束计时。
4. 非闲聊任务结束仍没有成功写出回答时，记录为 `missing`。

重复提交复用已有任务时不重复统计，阶段事件和工具事件不算首 Token。
失败、取消、心跳失联和 SSE 写入失败且没有可见回答的非闲聊任务进入 `missing`。

## Prometheus 查询

最近五分钟问题排查 TTFT P95：

```promql
histogram_quantile(
  0.95,
  sum by (le) (rate(app_agent_task_ttft_seconds_bucket{mode="problem"}[5m]))
)
```

最近五分钟没有首段可见回答的非闲聊任务比例：

```promql
sum(rate(app_agent_task_ttft_missing_total{mode="problem"}[5m]))
/
sum(rate(app_agent_task_ttft_started_total{mode="problem"}[5m]))
```

最近五分钟被排除的普通闲聊数量：

```promql
sum(increase(app_agent_task_ttft_excluded_total{mode="problem",reason="chat"}[5m]))
```

## 边界说明

该指标覆盖服务端接收任务到成功调用 SSE 写出的链路，不包含网络传输、浏览器解析和页面渲染。
若要衡量用户真实感知的 TTFT，需要前端在发起请求和收到首个非闲聊 `content_delta` 时分别打点。

端到端评测中的完整排查、查无证据、信息不足追问和跨团队协作 Case 可作为链路回归参考，
但不使用少量 Eval 样本计算生产 P95。
