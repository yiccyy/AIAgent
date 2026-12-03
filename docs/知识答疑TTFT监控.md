# 知识答疑 TTFT 监控

## 统计口径

TTFT 表示新建知识答疑任务从进入任务生命周期服务，到首段非空回答成功写入 SSE 的服务端耗时。

执行步骤：

1. 请求进入时使用单调时钟记录起点。
2. 任务完成排队、上下文构建、知识检索和模型生成。
3. 首个非空 `content_delta` 或携带回答的终态事件成功写入 SSE 后结束计时。

重复提交复用已有任务时不重新统计，阶段事件和工具事件不算首 Token。任务结束仍没有成功写出回答时，
`app.agent.task.ttft.missing` 会增加，防止只观察成功请求导致 P95 偏低。

## Prometheus 查询

最近五分钟知识答疑 TTFT P95：

```promql
histogram_quantile(
  0.95,
  sum by (le) (rate(app_agent_task_ttft_seconds_bucket{mode="knowledge"}[5m]))
)
```

最近五分钟没有首字的任务比例：

```promql
sum(rate(app_agent_task_ttft_missing_total{mode="knowledge"}[5m]))
/
sum(rate(app_agent_task_ttft_started_total{mode="knowledge"}[5m]))
```

本地启动服务后可从 `/actuator/prometheus` 检查原始指标。部署层需要限制该端点只能被内部监控系统访问。

## 边界说明

该指标覆盖服务端接收任务到成功调用 SSE 写出的完整链路，但不包含数据离开服务端后的网络传输、浏览器解析和页面渲染。
若要衡量用户真实感知的 TTFT，还需要前端在发起请求和收到首个 `content_delta` 时分别打点，并把结果上报到监控平台。
