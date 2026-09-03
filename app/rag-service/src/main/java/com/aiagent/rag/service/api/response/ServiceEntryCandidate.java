package com.aiagent.rag.service.api.response;

import lombok.Getter;

/**
 * 入口服务候选项，appId 来自文档稳定标识而不是模型推断。
 */
@Getter
public class ServiceEntryCandidate {

    private final int rank;
    private final String appId;
    private final String serviceName;
    private final String entryType;
    private final String responsibility;
    private final String businessScope;
    private final String keywords;
    private final String identifiers;
    private final String firstCheck;
    private final String routingRule;
    private final String documentId;
    private final int documentVersion;
    private final String chunkId;
    private final String source;
    private final double score;

    /** 保存模型下一步选择入口和审计定位来源所需的完整候选信息。 */
    public ServiceEntryCandidate(int rank, String appId, String serviceName, String entryType,
        String responsibility, String businessScope, String keywords, String identifiers, String firstCheck,
        String routingRule, String documentId, int documentVersion, String chunkId, String source, double score) {
        this.rank = rank;
        this.appId = appId;
        this.serviceName = serviceName;
        this.entryType = entryType;
        this.responsibility = responsibility;
        this.businessScope = businessScope;
        this.keywords = keywords;
        this.identifiers = identifiers;
        this.firstCheck = firstCheck;
        this.routingRule = routingRule;
        this.documentId = documentId;
        this.documentVersion = documentVersion;
        this.chunkId = chunkId;
        this.source = source;
        this.score = score;
    }

}
