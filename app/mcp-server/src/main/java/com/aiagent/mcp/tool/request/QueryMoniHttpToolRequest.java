package com.aiagent.mcp.tool.request;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

/** Moni HTTP 指标查询请求。 */
@Getter
@Setter
public class QueryMoniHttpToolRequest {

    @JsonProperty("start_time")
    @Schema(description = "开始时间，格式 yyyy-MM-dd HH:mm", requiredMode = Schema.RequiredMode.REQUIRED)
    private String startTime;

    @JsonProperty("end_time")
    @Schema(description = "结束时间，格式 yyyy-MM-dd HH:mm", requiredMode = Schema.RequiredMode.REQUIRED)
    private String endTime;

    @JsonProperty("app_id")
    @Schema(description = "被查询的 HTTP 服务 appid", requiredMode = Schema.RequiredMode.REQUIRED)
    private String appId;

    @Schema(description = "环境", allowableValues = {"uat", "pre", "prod"}, defaultValue = "prod",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String env = "prod";

    @JsonProperty("caller_app_id")
    @Schema(description = "可选调用方 appid", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String callerAppId;

    @Schema(description = "可选集群", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String cluster;

    @JsonProperty("path_include")
    @Schema(description = "可选 HTTP path 正则过滤", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String pathInclude;

    @Schema(description = "可选 HTTP 状态码或业务错误码", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String code;

    @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    @ArraySchema(maxItems = 10, arraySchema = @Schema(description = "可选 Prometheus label 分组",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED),
        items = @Schema(allowableValues = {"app", "app_group", "app_type", "bu", "caller", "cluster", "color",
            "container_id", "env", "identity", "instance", "instance_name", "job", "le", "path", "pod_name",
            "product", "region", "revision", "code", "zone", "method"}))
    private List<String> groupBy = new ArrayList<>();

    @JsonProperty("instance_name")
    @Schema(description = "可选实例 host.name", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String instanceName;

    @Schema(description = "可选机房", allowableValues = {"sh001", "sh004"},
        requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private String zone;

    @JsonProperty("max_data_points")
    @Schema(description = "返回的数据点数量", minimum = "1", maximum = "200", defaultValue = "20",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    private Integer maxDataPoints = 20;
}
