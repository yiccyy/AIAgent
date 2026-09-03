package com.aiagent.rag.service.controller;

import com.aiagent.rag.service.api.request.RagSearchRequest;
import com.aiagent.rag.service.api.request.ServiceEntrySearchRequest;
import com.aiagent.rag.service.api.response.RagSearchResponse;
import com.aiagent.rag.service.api.response.ServiceEntrySearchResponse;
import com.aiagent.rag.service.service.RagSearchService;
import com.aiagent.rag.service.service.ServiceEntrySearchService;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
/**
 * RAG 内部检索接口，仅供 mcp-service 的工具适配层调用。
 */
@RestController
@RequestMapping("/internal/v1/rag")
public class InternalRagSearchController {

    private final RagSearchService ragSearchService;
    private final ServiceEntrySearchService serviceEntrySearchService;

    public InternalRagSearchController(RagSearchService ragSearchService,
        ServiceEntrySearchService serviceEntrySearchService) {
        this.ragSearchService = ragSearchService;
        this.serviceEntrySearchService = serviceEntrySearchService;
    }

    /** 为 MCP 工具提供内部检索入口，并保持跨服务请求和响应格式稳定。 */
    @PostMapping(value = "/search", consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = MediaType.APPLICATION_JSON_VALUE)
    public RagSearchResponse search(@RequestBody RagSearchRequest request) {
        return ragSearchService.search(request);
    }

    /** 根据问题现象检索入口卡，并返回带稳定 appId 的服务候选。 */
    @PostMapping(value = "/service-entry/search", consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = MediaType.APPLICATION_JSON_VALUE)
    public ServiceEntrySearchResponse findServiceEntry(@RequestBody ServiceEntrySearchRequest request) {
        return serviceEntrySearchService.search(request);
    }
}
