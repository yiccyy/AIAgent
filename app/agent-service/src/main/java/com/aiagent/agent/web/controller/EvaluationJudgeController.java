package com.aiagent.agent.web.controller;

import com.aiagent.agent.config.properties.AppProperties.EvaluationProperties;
import com.aiagent.agent.llm.Llm;
import com.aiagent.agent.llm.model.LlmMessage;
import com.aiagent.agent.llm.model.ModelCallScope;
import com.aiagent.agent.task.api.EvaluationJudgeResponse;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** 本地评测 Judge 接口，复用 Agent 已配置的模型适配器。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/eval")
public class EvaluationJudgeController {

    private final EvaluationProperties evaluationProperties;
    private final Llm llm;
    private com.aiagent.agent.common.user.CurrentUserService currentUserService;

    /** 评测用途也从现有可信身份解析，不能写入任意默认租户的统计。 */
    @org.springframework.beans.factory.annotation.Autowired
    public void setCurrentUserService(com.aiagent.agent.common.user.CurrentUserService value) {
        currentUserService = value;
    }

    /** 1、校验评测开关；2、以独立用户消息调用模型；3、返回 Judge 原文供 Java 解析。 */
    @PostMapping("/judge")
    @ResponseStatus(HttpStatus.OK)
    public EvaluationJudgeResponse judge(@RequestBody String prompt, jakarta.servlet.http.HttpServletRequest request) {
        if (!evaluationProperties.isEnabled()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "评测 Judge 未开启");
        }
        var user = currentUserService.getCurrentUser(request.getHeader("X-Tenant-Id"), request.getHeader("X-User-Id"));
        String result = llm.generateSummary(List.of(
            LlmMessage.system("你是排障评测 Judge，只输出要求的 JSON。"), LlmMessage.user(prompt)),
            new ModelCallScope(user.tenantId(), null, null, null, "EVALUATION"));
        return new EvaluationJudgeResponse(result);
    }
}
