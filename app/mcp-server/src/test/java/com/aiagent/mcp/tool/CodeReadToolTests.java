package com.aiagent.mcp.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aiagent.mcp.code.CodeReadService;
import com.aiagent.mcp.code.MockCodeRepositoryGateway;
import com.aiagent.mcp.code.model.CodeFileContent;
import com.aiagent.mcp.code.model.CodeSearchResult;
import com.aiagent.mcp.config.properties.AppProperties.CodeReadProperties;
import com.aiagent.mcp.config.tool.CodeReadExecutor;
import com.aiagent.mcp.tool.request.ReadCodeFileToolRequest;
import com.aiagent.mcp.tool.request.SearchCodeToolRequest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/** 验证代码搜索和文件读取能够使用同一 appId 与 commitId 完成排障闭环。 */
class CodeReadToolTests {

    private static final String APP_ID = "open.bangumi.view-gateway";
    private static final String COMMIT_ID = "efdc10d5b5786b07594e231a8318181fad22a9e3";

    private CodeReadExecutor executor;
    private CodeReadService service;

    @BeforeEach
    void setUp() {
        CodeReadProperties properties = new CodeReadProperties();
        executor = new CodeReadExecutor(properties, new SimpleMeterRegistry());
        service = new CodeReadService(new MockCodeRepositoryGateway(new ObjectMapper()), executor, properties);
    }

    @AfterEach
    void tearDown() {
        executor.close();
    }

    @Test
    void shouldSearchLogKeywordAndReadMatchedFile() {
        // 1、使用现有回归日志中的稳定文本搜索；2、取得命中文件；
        // 3、读取对应方法片段。
        SearchCodeTool searchTool = new SearchCodeTool(service);
        SearchCodeToolRequest searchRequest = searchRequest("baseline view assembler failed after release");

        Map<String, Object> searchEnvelope = searchTool.execute(searchRequest);

        assertThat(searchEnvelope.get("status")).isEqualTo("SUCCESS");
        CodeSearchResult searchResult = (CodeSearchResult) searchEnvelope.get("result");
        assertThat(searchResult.getTotalMatches()).isEqualTo(1);
        assertThat(searchResult.getMatches().get(0).getFilePath()).endsWith("ViewSeasonV2Service.java");

        ReadCodeFileToolRequest readRequest = new ReadCodeFileToolRequest();
        readRequest.setAppId(APP_ID);
        readRequest.setCommitId(COMMIT_ID);
        readRequest.setFilePath(searchResult.getMatches().get(0).getFilePath());
        readRequest.setStartLine(20);
        readRequest.setEndLine(31);
        CodeFileContent content = (CodeFileContent) new ReadCodeFileTool(service)
            .execute(readRequest).get("result");

        assertThat(content.getContent()).contains("responseAssembler.assemble", "NullPointerException");
        assertThat(content.isTruncated()).isFalse();
    }

    @Test
    void shouldReturnSearchMetadataWhenNoCodeMatches() {
        Map<String, Object> envelope = new SearchCodeTool(service)
            .execute(searchRequest("keyword-that-does-not-exist"));

        assertThat(envelope.get("status")).isEqualTo("SUCCESS_NO_DATA");
        CodeSearchResult result = (CodeSearchResult) envelope.get("result");
        assertThat(result.getTotalMatches()).isZero();
        assertThat(result.getQuery()).isEqualTo("keyword-that-does-not-exist");
    }

    @Test
    void shouldLimitSearchResultsAndRejectUnsafeReadInputs() {
        SearchCodeToolRequest request = searchRequest("service");
        request.setMaximumResults(1);
        CodeSearchResult result = (CodeSearchResult) new SearchCodeTool(service).execute(request).get("result");

        assertThat(result.getMatches()).hasSize(1);
        assertThat(result.isTruncated()).isTrue();
        assertThatThrownBy(() -> service.readFile(APP_ID, COMMIT_ID, "../application.yml", 1, 10))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("路径");
        assertThatThrownBy(() -> service.readFile(APP_ID,
            "0000000000000000000000000000000000000000", result.getMatches().get(0).getFilePath(), 1, 10))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("代码快照");
        assertThatThrownBy(() -> service.readFile(APP_ID, COMMIT_ID,
            result.getMatches().get(0).getFilePath(), 1, 201))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("读取行数");
    }

    private SearchCodeToolRequest searchRequest(String query) {
        SearchCodeToolRequest request = new SearchCodeToolRequest();
        request.setAppId(APP_ID);
        request.setCommitId(COMMIT_ID);
        request.setQuery(query);
        return request;
    }
}
