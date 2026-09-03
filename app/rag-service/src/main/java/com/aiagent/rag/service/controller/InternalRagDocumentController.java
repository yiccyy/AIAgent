package com.aiagent.rag.service.controller;

import com.aiagent.rag.service.api.request.RagDocumentIngestRequest;
import com.aiagent.rag.service.api.response.RagDocumentIngestResponse;
import com.aiagent.rag.service.service.RagDocumentManagementService;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
/**
 * RAG 文档索引内部接口，后续由 rag-manager 通过 HTTP 调用。
 */
@RestController
@RequestMapping("/internal/v1/rag/documents")
public class InternalRagDocumentController {

    private final RagDocumentManagementService documentService;

    public InternalRagDocumentController(RagDocumentManagementService documentService) {
        this.documentService = documentService;
    }

    /** 执行步骤：1、接收原文；2、委托索引服务；3、返回 Chunk 与模型版本。 */
    @PostMapping(value = "/index", consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = MediaType.APPLICATION_JSON_VALUE)
    public RagDocumentIngestResponse index(@RequestBody RagDocumentIngestRequest request) {
        return documentService.save(request);
    }
}
