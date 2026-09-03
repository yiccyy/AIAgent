package com.aiagent.rag.service.controller;

import com.aiagent.rag.service.api.request.RagDocumentIngestRequest;
import com.aiagent.rag.service.api.response.RagChunkResponse;
import com.aiagent.rag.service.api.response.RagDocumentIngestResponse;
import com.aiagent.rag.service.api.response.RagDocumentResponse;
import com.aiagent.rag.service.service.RagDocumentManagementService;

import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
/** 面向 rag-manager 的文档查询、编辑、删除和 Chunk 预览接口。 */
@RestController
@RequestMapping("/internal/v1/rag/documents")
public class InternalRagDocumentManagementController {

    private final RagDocumentManagementService documentService;

    public InternalRagDocumentManagementController(RagDocumentManagementService documentService) {
        this.documentService = documentService;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public RagDocumentIngestResponse create(@RequestBody RagDocumentIngestRequest request) {
        return documentService.save(request);
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public List<RagDocumentResponse> list(@RequestParam String knowledgeBaseId) {
        return documentService.list(knowledgeBaseId).stream()
            .map(RagDocumentResponse::summary).toList();
    }

    @GetMapping(value = "/{documentId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public RagDocumentResponse get(@RequestParam String knowledgeBaseId,
        @PathVariable String documentId) {
        return RagDocumentResponse.detail(documentService.get(knowledgeBaseId, documentId));
    }

    @GetMapping(value = "/{documentId}/chunks", produces = MediaType.APPLICATION_JSON_VALUE)
    public List<RagChunkResponse> chunks(@RequestParam String knowledgeBaseId,
        @PathVariable String documentId) {
        return documentService.listChunks(knowledgeBaseId, documentId).stream()
            .map(RagChunkResponse::from).toList();
    }

    @PutMapping(value = "/{documentId}", consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = MediaType.APPLICATION_JSON_VALUE)
    public RagDocumentIngestResponse update(@PathVariable String documentId,
        @RequestBody RagDocumentIngestRequest request) {
        request.setDocumentId(documentId);
        return documentService.save(request);
    }

    @DeleteMapping("/{documentId}")
    public void delete(@RequestParam String knowledgeBaseId, @PathVariable String documentId) {
        documentService.delete(knowledgeBaseId, documentId);
    }
}
