package com.aiagent.rag.service.api.request;

import java.util.ArrayList;
import java.util.List;
import lombok.Getter;

/**
 * 入口服务检索请求，使用主故障现象和背景线索定位首查服务。
 */
@Getter
public class ServiceEntrySearchRequest {

    /** 需要优先定位的核心故障现象；多个现象时由上层选择主问题。 */
    private String problemDescription;
    /** 页面来源、环境、用户、时间、接口、错误码和业务标识等背景线索。 */
    private List<String> clues = new ArrayList<>();

    public void setProblemDescription(String problemDescription) {
        this.problemDescription = problemDescription;
    }

    public void setClues(List<String> clues) {
        this.clues = clues == null ? new ArrayList<>() : new ArrayList<>(clues);
    }
}
