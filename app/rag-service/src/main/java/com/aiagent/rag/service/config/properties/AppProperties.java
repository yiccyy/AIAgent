package com.aiagent.rag.service.config.properties;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * RAG 服务的应用配置根对象。
 *
 * <p>执行步骤：1、统一绑定 app 前缀；2、按 Elasticsearch、模型和检索策略划分内部配置；
 * 3、在根配置上统一管理配置对象生命周期。</p>
 */
@Getter
@Setter
@Validated
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    /** Elasticsearch 存储和检索基础设施配置。 */
    @Valid
    private ElasticsearchProperties elasticsearch = new ElasticsearchProperties();

    /** 硅基流动 Embedding 和 Reranker 模型配置。 */
    @Valid
    private SiliconFlowProperties siliconFlow = new SiliconFlowProperties();

    /** RAG 检索和分块策略配置。 */
    @Valid
    private RagRetrievalProperties ragRetrieval = new RagRetrievalProperties();

    /** 文档入库的请求体、正文和 Chunk 容量保护配置。 */
    @Valid
    private RagIngestionProperties ragIngestion = new RagIngestionProperties();

    /** 入口服务知识库和候选数量配置。 */
    @Valid
    private ServiceEntryProperties serviceEntry = new ServiceEntryProperties();

    /** Elasticsearch 基础设施配置，修改后需要重启服务生效。 */
    @Getter
    @Setter
    public static class ElasticsearchProperties {

        /** Elasticsearch HTTP 地址。 */
        private String baseUrl = "http://localhost:9200";
        /** Chunk 索引名称，实际切换通过 Alias 完成。 */
        private String indexName = "rag-knowledge-chunk-v1";
        /** 文档元数据索引名称，与 Chunk 索引分离，便于管理端分页和原文预览。 */
        private String documentIndexName = "rag-knowledge-document-v1";
        /** 读写请求超时时间。 */
        private Duration requestTimeout = Duration.ofSeconds(5);
    }

    /** 硅基流动模型基础设施配置，API Key 只能从环境变量或配置中心注入。 */
    @Getter
    @Setter
    public static class SiliconFlowProperties {

        /** 硅基流动 OpenAI 兼容 API 基础地址。 */
        private String baseUrl = "https://api.siliconflow.cn/v1";
        /** API Key 不提供默认值，避免密钥进入代码和配置文件。 */
        private String apiKey = "";
        /** Embedding 模型名称。 */
        private String embeddingModel = "BAAI/bge-large-zh-v1.5";
        /** Reranker 模型名称。 */
        private String rerankModel = "BAAI/bge-reranker-v2-m3";
        /** 外部模型请求超时时间。 */
        private Duration requestTimeout = Duration.ofSeconds(15);
        /** 单次向量请求最大输入数量。 */
        private int embeddingBatchSize = 16;
        /** 模型响应最大缓冲大小，Embedding 向量响应通常大于 WebClient 默认的 256KB。 */
        private DataSize maxInMemorySize = DataSize.ofMegabytes(8);
    }

    /** RAG 检索策略配置，修改后需要重启服务生效。 */
    @Getter
    @Setter
    public static class RagRetrievalProperties {

        /** 最终返回给模型的结果数量。 */
        private int topK = 5;
        /** Dense 和 BM25 第一阶段的候选数量。 */
        private int candidateSize = 50;
        /** HNSW 每个分片探索的候选数量。 */
        private int numCandidates = 200;
        /** 送入 Reranker 的候选数量。 */
        private int rerankTopK = 20;
        /** RRF 的平滑常量。 */
        private int rrfK = 60;
        /** Chunk 目标 Token 数量。 */
        private int targetTokens = 360;
        /** retrievalContent 的硬 Token 上限，必须小于 BGE 模型上限。 */
        private int maxTokens = 480;
        /** 固定窗口兜底时的重叠 Token 数量。 */
        private int overlapTokens = 40;
        /** 首轮关键词召回和 Query Embedding 的专用并行线程数，至少保留两路。 */
        private int parallelSearchWorkerCount = 2;
        /** 服务停机时等待首轮检索任务结束的最长时间。 */
        private Duration searchShutdownTimeout = Duration.ofSeconds(5);
    }

    /** 文档入库容量配置，修改后需要重启服务生效。 */
    @Getter
    @Setter
    public static class RagIngestionProperties {

        /** 文档正文允许的最大 UTF-8 字节数。 */
        private DataSize maxContentSize = DataSize.ofMegabytes(1);
        /** JSON 请求体允许的最大字节数，需覆盖正文之外的请求字段。 */
        private DataSize maxRequestBodySize = DataSize.ofMegabytes(2);
        /** 单个文档允许生成的最大 Chunk 数量。 */
        private int maxChunkCount = 10000;
    }

    /** 入口服务检索策略配置，可通过配置中心灰度调整知识库和候选数量。 */
    @Getter
    @Setter
    public static class ServiceEntryProperties {

        /** 服务说明文档所在的知识库标识。 */
        @NotBlank
        private String knowledgeBaseId = "service-description";

        /** 返回给 Agent 的入口服务候选数量。 */
        @Min(1)
        @Max(10)
        private int candidateCount = 3;

        /** 原始 RRF 排名在入口服务融合排序中的权重。 */
        @DecimalMin("0.0")
        @DecimalMax("1.0")
        private double retrievalRankWeight = 0.5D;

    }
}
