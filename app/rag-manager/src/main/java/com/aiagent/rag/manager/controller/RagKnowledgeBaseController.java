package com.aiagent.rag.manager.controller;

import com.aiagent.rag.manager.api.response.RagKnowledgeBaseResponse;
import com.aiagent.rag.manager.client.RagServiceClient;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 为浏览器提供知识库发现能力，避免前端写死知识库标识。 */
@RestController
@RequestMapping("/api/v1/knowledge-bases")
public class RagKnowledgeBaseController {

    private final RagServiceClient ragServiceClient;

    public RagKnowledgeBaseController(RagServiceClient ragServiceClient) {
        this.ragServiceClient = ragServiceClient;
    }

    @GetMapping
    public List<RagKnowledgeBaseResponse> list() {
        return ragServiceClient.listKnowledgeBases();
    }
}
