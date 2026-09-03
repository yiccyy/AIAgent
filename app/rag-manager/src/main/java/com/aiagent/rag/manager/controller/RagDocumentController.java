package com.aiagent.rag.manager.controller;

import com.aiagent.rag.manager.api.request.RagDocumentRequest;
import com.aiagent.rag.manager.api.response.RagChunkResponse;
import com.aiagent.rag.manager.api.response.RagDocumentIngestResponse;
import com.aiagent.rag.manager.api.response.RagDocumentResponse;
import com.aiagent.rag.manager.client.RagServiceClient;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** RAG 管理端文档 CRUD 和 Chunk 预览接口。 */
@RestController
@RequestMapping("/api/v1/documents")
public class RagDocumentController {

    private final RagServiceClient ragServiceClient;

    public RagDocumentController(RagServiceClient ragServiceClient) {
        this.ragServiceClient = ragServiceClient;
    }

    @GetMapping
    public List<RagDocumentResponse> list(@RequestParam String knowledgeBaseId) {
        return ragServiceClient.listDocuments(knowledgeBaseId);
    }

    @GetMapping("/{documentId}")
    public RagDocumentResponse get(@RequestParam String knowledgeBaseId, @PathVariable String documentId) {
        return ragServiceClient.getDocument(knowledgeBaseId, documentId);
    }

    @GetMapping("/{documentId}/chunks")
    public List<RagChunkResponse> chunks(@RequestParam String knowledgeBaseId, @PathVariable String documentId) {
        return ragServiceClient.listChunks(knowledgeBaseId, documentId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public RagDocumentIngestResponse create(@RequestBody RagDocumentRequest request) {
        return ragServiceClient.createDocument(request);
    }

    @PutMapping("/{documentId}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public RagDocumentIngestResponse update(@PathVariable String documentId,
        @RequestBody RagDocumentRequest request) {
        request.setDocumentId(documentId);
        return ragServiceClient.updateDocument(documentId, request);
    }

    @DeleteMapping("/{documentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@RequestParam String knowledgeBaseId, @PathVariable String documentId) {
        ragServiceClient.deleteDocument(knowledgeBaseId, documentId);
    }
}
