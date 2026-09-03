package com.aiagent.rag.service.controller;

import com.aiagent.rag.service.api.response.RagKnowledgeBaseResponse;
import com.aiagent.rag.service.service.RagDocumentManagementService;

import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
/** RAG 知识库发现接口，仅供 rag-manager 调用。 */
@RestController
@RequestMapping("/internal/v1/rag/knowledge-bases")
public class InternalRagKnowledgeBaseController {

    private final RagDocumentManagementService documentService;

    public InternalRagKnowledgeBaseController(RagDocumentManagementService documentService) {
        this.documentService = documentService;
    }

    /** 为 rag-manager 提供可选择的知识库列表，隐藏底层文档索引结构。
     *
     * 执行步骤：1、从文档索引聚合知识库；2、转换为管理端接口格式；
     * 3、返回可选择的知识库列表。
     */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public List<RagKnowledgeBaseResponse> list() {
        return documentService.listKnowledgeBases().stream()
            .map(RagKnowledgeBaseResponse::from).toList();
    }
}
