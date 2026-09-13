package com.aiagent.agent.web.controller;

import com.aiagent.agent.common.user.CurrentUserService;
import com.aiagent.agent.common.user.UserRequestContext;
import com.aiagent.agent.config.properties.AppProperties.EvaluationProperties;
import com.aiagent.agent.task.api.EvaluationTraceResponse;
import com.aiagent.agent.task.service.EvaluationTraceQueryService;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 本地评测专用追踪接口，默认关闭。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/eval/tasks")
public class EvaluationTraceController {

    private final CurrentUserService currentUserService;
    private final EvaluationTraceQueryService evaluationTraceQueryService;
    private final EvaluationProperties evaluationProperties;

    /** 1、检查评测开关；2、校验任务归属；3、返回规则评测所需追踪。 */
    @GetMapping("/{taskId}/trace")
    @ResponseStatus(HttpStatus.OK)
    public EvaluationTraceResponse getTrace(
        @RequestHeader(name = "X-Tenant-Id", required = false) String tenantId,
        @RequestHeader(name = "X-User-Id", required = false) String userId,
        @PathVariable String taskId) {
        if (!evaluationProperties.isEnabled()) {
            throw new org.springframework.web.server.ResponseStatusException(
                HttpStatus.NOT_FOUND, "评测追踪未开启");
        }
        UserRequestContext userContext = currentUserService.getCurrentUser(tenantId, userId);
        return evaluationTraceQueryService.getTrace(userContext, taskId);
    }
}
