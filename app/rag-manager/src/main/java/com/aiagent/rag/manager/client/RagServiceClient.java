package com.aiagent.rag.manager.client;

import com.aiagent.rag.manager.config.properties.AppProperties.RagServiceClientProperties;
import com.aiagent.rag.manager.api.request.RagDocumentRequest;
import com.aiagent.rag.manager.api.response.RagChunkResponse;
import com.aiagent.rag.manager.api.response.RagDocumentIngestResponse;
import com.aiagent.rag.manager.api.response.RagDocumentResponse;
import com.aiagent.rag.manager.api.response.RagKnowledgeBaseResponse;

import java.net.http.HttpClient;
import java.util.List;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

/** rag-manager 到 rag-service 的内部 HTTP 适配器。 */
@Component
public class RagServiceClient {

    private static final ParameterizedTypeReference<List<RagDocumentResponse>> DOCUMENT_LIST =
        new ParameterizedTypeReference<>() { };
    private static final ParameterizedTypeReference<List<RagChunkResponse>> CHUNK_LIST =
        new ParameterizedTypeReference<>() { };
    private static final ParameterizedTypeReference<List<RagKnowledgeBaseResponse>> KNOWLEDGE_BASE_LIST =
        new ParameterizedTypeReference<>() { };

    private final RestClient restClient;

    public RagServiceClient(RagServiceClientProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(properties.getConnectTimeout()).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.getRequestTimeout());
        this.restClient = RestClient.builder().baseUrl(properties.getBaseUrl())
            .requestFactory(requestFactory).build();
    }

    public List<RagDocumentResponse> listDocuments(String knowledgeBaseId) {
        return execute(() -> restClient.get().uri(uri -> uri.path("/internal/v1/rag/documents")
            .queryParam("knowledgeBaseId", knowledgeBaseId).build()).retrieve().body(DOCUMENT_LIST));
    }

    public List<RagKnowledgeBaseResponse> listKnowledgeBases() {
        return execute(() -> restClient.get().uri("/internal/v1/rag/knowledge-bases")
            .retrieve().body(KNOWLEDGE_BASE_LIST));
    }

    public RagDocumentResponse getDocument(String knowledgeBaseId, String documentId) {
        return execute(() -> restClient.get().uri(uri -> uri.path("/internal/v1/rag/documents/{id}")
            .queryParam("knowledgeBaseId", knowledgeBaseId).build(documentId)).retrieve()
            .body(RagDocumentResponse.class));
    }

    public List<RagChunkResponse> listChunks(String knowledgeBaseId, String documentId) {
        return execute(() -> restClient.get().uri(uri -> uri.path("/internal/v1/rag/documents/{id}/chunks")
            .queryParam("knowledgeBaseId", knowledgeBaseId).build(documentId)).retrieve().body(CHUNK_LIST));
    }

    public RagDocumentIngestResponse createDocument(RagDocumentRequest request) {
        return execute(() -> restClient.post().uri("/internal/v1/rag/documents")
            .body(request).retrieve().body(RagDocumentIngestResponse.class));
    }

    public RagDocumentIngestResponse updateDocument(String documentId, RagDocumentRequest request) {
        return execute(() -> restClient.put().uri("/internal/v1/rag/documents/{id}", documentId)
            .body(request).retrieve().body(RagDocumentIngestResponse.class));
    }

    public void deleteDocument(String knowledgeBaseId, String documentId) {
        execute(() -> {
            restClient.delete().uri(uri -> uri.path("/internal/v1/rag/documents/{id}")
                .queryParam("knowledgeBaseId", knowledgeBaseId).build(documentId)).retrieve().toBodilessEntity();
            return null;
        });
    }

    private <T> T execute(java.util.function.Supplier<T> action) {
        try {
            return action.get();
        } catch (RestClientResponseException exception) {
            if (exception.getStatusCode().equals(HttpStatus.PAYLOAD_TOO_LARGE)) {
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                    "RAG 文档超过允许的大小限制", exception);
            }
            throw new IllegalStateException("RAG 服务请求失败: HTTP "
                + exception.getStatusCode().value(), exception);
        } catch (ResourceAccessException exception) {
            throw new IllegalStateException("RAG 服务请求超时或网络不可用", exception);
        }
    }
}
