package com.haozgpt.module.knowledge.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.verify;

import com.haozgpt.module.knowledge.document.DocumentParserAdapter.DocumentParseRequest;
import com.haozgpt.module.knowledge.document.DocumentParserAdapter.DocumentSource;
import com.haozgpt.module.system.api.ExternalServiceRuntimeConfiguration;
import com.haozgpt.security.core.PublicHttpTargetPolicy;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import tools.jackson.databind.json.JsonMapper;

class MineruHttpDocumentParserAdapterTest {

    private HttpServer server;
    private PublicHttpTargetPolicy targetPolicy;
    private MineruHttpDocumentParserAdapter adapter;

    /**
     * 创建本地 MinerU 模拟服务。
     *
     * @throws Exception 模拟服务启动失败
     */
    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        targetPolicy = Mockito.mock(PublicHttpTargetPolicy.class);
        adapter = new MineruHttpDocumentParserAdapter(
                targetPolicy,
                JsonMapper.builder().build());
    }

    /**
     * 停止本地模拟服务。
     */
    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    /**
     * 验证通用 MinerU 契约返回 Markdown，并执行目标安全校验。
     */
    @Test
    void parsesBoundedMarkdownResponse() {
        server.createContext("/parse", exchange -> {
            assertThat(exchange.getRequestMethod()).isEqualTo("POST");
            assertThat(exchange.getRequestHeaders().getFirst("Authorization"))
                    .isEqualTo("Bearer secret-token");
            assertThat(exchange.getRequestBody().readAllBytes())
                    .isEqualTo("source".getBytes(StandardCharsets.UTF_8));
            byte[] response = """
                    {"format":"markdown","content":"# 标题\\n\\n解析正文",
                     "rawProviderResponse":"must-not-be-used"}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });

        ParsedDocument result = adapter.parse(request(Map.of(
                "parsePath", "/parse",
                "requestTimeoutMs", 2000,
                "maxFileBytes", 1024,
                "maxResponseBytes", 2048)));

        assertThat(result.blocks()).singleElement().satisfies(block -> {
            assertThat(block.headingPath()).isEqualTo("标题");
            assertThat(block.content()).isEqualTo("解析正文");
        });
        verify(targetPolicy).validate(any(), anySet());
    }

    /**
     * 验证不允许的文件类型在发起 HTTP 请求前失败。
     */
    @Test
    void rejectsUnsupportedContentTypeBeforeRequest() {
        assertThatThrownBy(() -> adapter.parse(request(
                        Map.of(
                                "parsePath", "/parse",
                                "allowedContentTypes", java.util.List.of("application/pdf")),
                        "text/markdown",
                        6)))
                .isInstanceOf(DocumentParsingException.class)
                .hasMessage("文档内容无法解析");
    }

    /**
     * 验证供应商超限响应被终止且错误不包含原始正文。
     */
    @Test
    void rejectsOversizedProviderResponse() {
        server.createContext("/parse", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] response = "sensitive-provider-body".repeat(20)
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });

        assertThatThrownBy(() -> adapter.parse(request(Map.of(
                        "parsePath", "/parse",
                        "requestTimeoutMs", 2000,
                        "maxFileBytes", 1024,
                        "maxResponseBytes", 64))))
                .isInstanceOf(DocumentParsingException.class)
                .hasMessage("文档内容无法解析")
                .hasMessageNotContaining("sensitive-provider-body");
    }

    /**
     * 创建固定解析请求。
     *
     * @param config 非敏感配置
     * @return 解析请求
     */
    private DocumentParseRequest request(Map<String, Object> config) {
        return request(config, "text/markdown", 6);
    }

    /**
     * 创建指定类型和大小的解析请求。
     *
     * @param config 非敏感配置
     * @param contentType 内容类型
     * @param contentSize 内容大小
     * @return 解析请求
     */
    private DocumentParseRequest request(
            Map<String, Object> config,
            String contentType,
            long contentSize) {
        byte[] content = "source".getBytes(StandardCharsets.UTF_8);
        DocumentSource source = new DocumentSource(
                "guide.md",
                contentType,
                contentSize,
                () -> new ByteArrayInputStream(content));
        return new DocumentParseRequest(
                source,
                new ExternalServiceRuntimeConfiguration(
                        41L,
                        "MINERU",
                        "GENERIC_HTTP",
                        "http://127.0.0.1:" + server.getAddress().getPort(),
                        1,
                        config,
                        "secret-token"));
    }
}
