package com.aiagent.agent.task.api;

/** 本地评测 Judge 的模型回答代理。 */
public final class EvaluationJudgeResponse {

    private final String content;

    public EvaluationJudgeResponse(String content) {
        this.content = content == null ? "" : content;
    }

    public String getContent() { return content; }
}
