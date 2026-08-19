package com.haozgpt.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haozgpt.ai.adapter.bailian.BailianModelClient;
import com.haozgpt.ai.adapter.openai.OpenAiCompatibleModelClient;
import com.haozgpt.ai.core.exception.ModelClientErrorCode;
import com.haozgpt.ai.core.exception.ModelClientException;
import com.haozgpt.ai.core.model.ChatMessage;
import com.haozgpt.ai.core.model.ChatRequest;
import com.haozgpt.ai.core.model.EmbeddingItem;
import com.haozgpt.ai.core.model.EmbeddingRequest;
import com.haozgpt.ai.core.model.ModelCapability;
import com.haozgpt.ai.core.model.ModelClientConfig;
import com.haozgpt.ai.core.model.ProviderType;
import com.haozgpt.ai.core.model.RerankItem;
import com.haozgpt.ai.core.model.RerankRequest;
import com.haozgpt.ai.core.port.ChatModelClient;
import com.haozgpt.ai.core.port.EmbeddingModelClient;
import com.haozgpt.ai.core.port.RerankModelClient;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class ModelClientHttpContractTest {

    private static final String API_KEY = "secret-api-key";
    private static final String MODEL = "test-model";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AtomicInteger requestCount = new AtomicInteger();

    private HttpServer server;
    private String requestPath;
    private String authorization;
    private String requestBody;
    private int responseStatus;
    private String responseBody;
    private List<String> responseBodies;

    /**
     * 为每个测试启动本地 HTTP 服务。
     */
    @BeforeEach
    void startServer() throws IOException {
        responseStatus = 200;
        responseBody = "{}";
        responseBodies = List.of();
        server = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                0);
        server.createContext("/", this::handleRequest);
        server.start();
    }

    /**
     * 测试结束后关闭本地 HTTP 服务。
     */
    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    /**
     * 验证 OpenAI-compatible Chat 使用默认端点、Bearer 和统一结果。
     */
    @Test
    void callsOpenAiCompatibleChat() throws Exception {
        responseBody = """
                {"choices":[{"message":{"content":"你好"}}]}
                """;
        ChatModelClient client = openAiClient();

        var result = client.chat(
                config(ProviderType.OPENAI_COMPATIBLE, ModelCapability.CHAT, null),
                new ChatRequest(List.of(new ChatMessage("user", "打个招呼"))));

        JsonNode json = capturedJson();
        assertThat(result.content()).isEqualTo("你好");
        assertThat(requestPath).isEqualTo("/chat/completions");
        assertThat(authorization).isEqualTo("Bearer " + API_KEY);
        assertThat(json.path("model").stringValue()).isEqualTo(MODEL);
        assertThat(json.path("messages").get(0).path("role").stringValue()).isEqualTo("user");
        assertThat(json.path("messages").get(0).path("content").stringValue()).isEqualTo("打个招呼");
    }

    /**
     * 验证 OpenAI-compatible Chat 可以消费标准 SSE 并逐段返回文本。
     */
    @Test
    void streamsOpenAiCompatibleChatDeltas() throws Exception {
        responseBody = """
                data: {"choices":[{"delta":{"content":"你"}}]}

                data: {"choices":[{"delta":{"content":"好"}}]}

                data: [DONE]

                """;
        ChatModelClient client = openAiClient();
        List<String> deltas = new java.util.ArrayList<>();

        var result = client.chatStream(
                config(ProviderType.OPENAI_COMPATIBLE, ModelCapability.CHAT, null),
                new ChatRequest(List.of(new ChatMessage("user", "打个招呼"))),
                deltas::add);

        JsonNode json = capturedJson();
        assertThat(result.content()).isEqualTo("你好");
        assertThat(deltas).containsExactly("你", "好");
        assertThat(json.path("stream").asBoolean()).isTrue();
    }

    /**
     * 验证百炼 Embedding 复用 OpenAI-compatible 编解码。
     */
    @Test
    void reusesOpenAiCompatibleEmbeddingForBailian() throws Exception {
        responseBody = """
                {"data":[
                  {"index":0,"embedding":[0.1,0.2]},
                  {"index":1,"embedding":[0.3,0.4]}
                ]}
                """;
        EmbeddingModelClient client = bailianClient();

        var result = client.embed(
                config(ProviderType.BAILIAN, ModelCapability.EMBEDDING, null),
                new EmbeddingRequest(List.of("甲", "乙")));

        JsonNode json = capturedJson();
        assertThat(result.items()).containsExactly(
                new EmbeddingItem(0, List.of(0.1, 0.2)),
                new EmbeddingItem(1, List.of(0.3, 0.4)));
        assertThat(requestPath).isEqualTo("/embeddings");
        assertThat(authorization).isEqualTo("Bearer " + API_KEY);
        assertThat(json.path("model").stringValue()).isEqualTo(MODEL);
        assertThat(json.path("input").get(0).stringValue()).isEqualTo("甲");
        assertThat(json.path("input").get(1).stringValue()).isEqualTo("乙");
    }

    /**
     * 验证百炼 Embedding 超过单次 20 条限制时自动分批并恢复全局索引。
     */
    @Test
    void batchesBailianEmbeddingInputs() {
        responseBodies = List.of(
                embeddingResponse(0, 20),
                embeddingResponse(20, 1));
        EmbeddingModelClient client = bailianClient();
        List<String> inputs = IntStream.range(0, 21)
                .mapToObj(index -> "文本-" + index)
                .toList();

        var result = client.embed(
                config(ProviderType.BAILIAN, ModelCapability.EMBEDDING, null),
                new EmbeddingRequest(inputs));

        assertThat(requestCount).hasValue(2);
        assertThat(result.items()).hasSize(21);
        assertThat(result.items().getFirst()).isEqualTo(
                new EmbeddingItem(0, List.of(0.0)));
        assertThat(result.items().getLast()).isEqualTo(
                new EmbeddingItem(20, List.of(20.0)));
    }

    /**
     * 验证 OpenAI-compatible Rerank 使用项目默认契约。
     */
    @Test
    void callsOpenAiCompatibleRerank() throws Exception {
        responseBody = """
                {"results":[{"index":1,"score":0.92},{"index":0,"score":0.71}]}
                """;
        RerankModelClient client = openAiClient();

        var result = client.rerank(
                config(ProviderType.OPENAI_COMPATIBLE, ModelCapability.RERANK, null),
                new RerankRequest("问题", List.of("文档一", "文档二"), 2));

        JsonNode json = capturedJson();
        assertThat(result.items()).containsExactly(
                new RerankItem(1, 0.92),
                new RerankItem(0, 0.71));
        assertThat(requestPath).isEqualTo("/rerank");
        assertThat(json.path("model").stringValue()).isEqualTo(MODEL);
        assertThat(json.path("query").stringValue()).isEqualTo("问题");
        assertThat(json.path("documents").get(1).stringValue()).isEqualTo("文档二");
        assertThat(json.path("top_n").asInt()).isEqualTo(2);
    }

    /**
     * 验证百炼 Rerank 使用专有端点、请求结构和统一结果。
     */
    @Test
    void callsBailianRerankProtocol() throws Exception {
        responseBody = """
                {"output":{"results":[
                  {"index":1,"relevance_score":0.95},
                  {"index":0,"relevance_score":0.68}
                ]}}
                """;
        RerankModelClient client = bailianClient();

        var result = client.rerank(
                config(ProviderType.BAILIAN, ModelCapability.RERANK, null),
                new RerankRequest("问题", List.of("文档一", "文档二"), 2));

        JsonNode json = capturedJson();
        assertThat(result.items()).containsExactly(
                new RerankItem(1, 0.95),
                new RerankItem(0, 0.68));
        assertThat(requestPath)
                .isEqualTo("/api/v1/services/rerank/text-rerank/text-rerank");
        assertThat(authorization).isEqualTo("Bearer " + API_KEY);
        assertThat(json.path("model").stringValue()).isEqualTo(MODEL);
        assertThat(json.path("input").path("query").stringValue()).isEqualTo("问题");
        assertThat(json.path("input").path("documents").get(0).stringValue()).isEqualTo("文档一");
        assertThat(json.path("parameters").path("top_n").asInt()).isEqualTo(2);
    }

    /**
     * 验证百炼 Qwen3 Rerank 使用当前兼容端点和顶层请求结构。
     */
    @Test
    void callsBailianQwen3RerankProtocol() throws Exception {
        responseBody = """
                {"results":[
                  {"index":1,"relevance_score":0.96},
                  {"index":0,"relevance_score":0.69}
                ]}
                """;
        RerankModelClient client = bailianClient();
        ModelClientConfig config = new ModelClientConfig(
                ProviderType.BAILIAN,
                ModelCapability.RERANK,
                "http://" + server.getAddress().getHostString() + ":"
                        + server.getAddress().getPort() + "/compatible-mode/v1",
                API_KEY,
                "qwen3-rerank",
                null);

        var result = client.rerank(
                config,
                new RerankRequest("问题", List.of("文档一", "文档二"), 2));

        JsonNode json = capturedJson();
        assertThat(result.items()).containsExactly(
                new RerankItem(1, 0.96),
                new RerankItem(0, 0.69));
        assertThat(requestPath).isEqualTo("/compatible-api/v1/reranks");
        assertThat(json.path("model").stringValue()).isEqualTo("qwen3-rerank");
        assertThat(json.path("query").stringValue()).isEqualTo("问题");
        assertThat(json.path("documents").get(0).stringValue()).isEqualTo("文档一");
        assertThat(json.path("top_n").asInt()).isEqualTo(2);
        assertThat(json.path("input").isMissingNode()).isTrue();
        assertThat(json.path("parameters").isMissingNode()).isTrue();
    }

    /**
     * 验证百炼 Rerank 从域名根路径调用专有端点。
     */
    @Test
    void resolvesBailianRerankFromProviderRoot() {
        responseBody = """
                {"output":{"results":[{"index":0,"relevance_score":0.95}]}}
                """;
        RerankModelClient client = bailianClient();
        ModelClientConfig config = new ModelClientConfig(
                ProviderType.BAILIAN,
                ModelCapability.RERANK,
                "http://" + server.getAddress().getHostString() + ":"
                        + server.getAddress().getPort() + "/compatible-mode/v1",
                API_KEY,
                MODEL,
                null);

        client.rerank(
                config,
                new RerankRequest("问题", List.of("文档"), 1));

        assertThat(requestPath)
                .isEqualTo("/api/v1/services/rerank/text-rerank/text-rerank");
    }

    /**
     * 验证端点覆盖会替代能力默认路径。
     */
    @Test
    void usesEndpointOverride() {
        responseBody = """
                {"choices":[{"message":{"content":"覆盖成功"}}]}
                """;
        ChatModelClient client = openAiClient();

        var result = client.chat(
                config(
                        ProviderType.OPENAI_COMPATIBLE,
                        ModelCapability.CHAT,
                        "/custom/chat"),
                new ChatRequest(List.of(new ChatMessage("user", "测试覆盖"))));

        assertThat(result.content()).isEqualTo("覆盖成功");
        assertThat(requestPath).isEqualTo("/custom/chat");
    }

    /**
     * 验证能力不匹配时在发起 HTTP 请求前失败。
     */
    @Test
    void rejectsCapabilityMismatchBeforeHttpRequest() {
        ChatModelClient client = openAiClient();
        ModelClientConfig config =
                config(ProviderType.OPENAI_COMPATIBLE, ModelCapability.EMBEDDING, null);

        assertThatThrownBy(() -> client.chat(
                        config,
                        new ChatRequest(List.of(new ChatMessage("user", "不会发送")))))
                .isInstanceOfSatisfying(
                        ModelClientException.class,
                        exception -> assertThat(exception.code())
                                .isEqualTo(ModelClientErrorCode.CAPABILITY_UNSUPPORTED));
        assertThat(requestCount).hasValue(0);
    }

    /**
     * 验证非 2xx 错误不会暴露 API Key 或响应正文。
     */
    @Test
    void redactsNonSuccessfulResponse() {
        responseStatus = 401;
        responseBody = "forbidden-body " + API_KEY;
        ChatModelClient client = openAiClient();

        assertThatThrownBy(() -> client.chat(
                        config(ProviderType.OPENAI_COMPATIBLE, ModelCapability.CHAT, null),
                        new ChatRequest(List.of(new ChatMessage("user", "失败")))))
                .isInstanceOfSatisfying(ModelClientException.class, exception -> {
                    assertThat(exception.code()).isEqualTo(ModelClientErrorCode.HTTP_ERROR);
                    assertThat(exception)
                            .hasMessage("模型服务返回错误")
                            .hasNoCause();
                    assertThat(exception.toString())
                            .doesNotContain(API_KEY)
                            .doesNotContain(responseBody);
                });
    }

    /**
     * 验证非法成功响应映射为稳定且脱敏的错误。
     */
    @Test
    void redactsInvalidResponse() {
        responseBody = "{\"choices\":[{\"message\":{\"content\":";
        ChatModelClient client = openAiClient();

        assertThatThrownBy(() -> client.chat(
                        config(ProviderType.OPENAI_COMPATIBLE, ModelCapability.CHAT, null),
                        new ChatRequest(List.of(new ChatMessage("user", "失败")))))
                .isInstanceOfSatisfying(ModelClientException.class, exception -> {
                    assertThat(exception.code()).isEqualTo(ModelClientErrorCode.INVALID_RESPONSE);
                    assertThat(exception)
                            .hasMessage("模型服务响应无效")
                            .hasNoCause();
                    assertThat(exception.toString()).doesNotContain(responseBody);
                });
    }

    /**
     * 验证语义无效的成功响应也映射为稳定错误。
     */
    @Test
    void rejectsSemanticallyInvalidResponse() {
        responseBody = """
                {"data":[{"index":-1,"embedding":[0.1]}]}
                """;
        EmbeddingModelClient client = openAiClient();

        assertThatThrownBy(() -> client.embed(
                        config(
                                ProviderType.OPENAI_COMPATIBLE,
                                ModelCapability.EMBEDDING,
                                null),
                        new EmbeddingRequest(List.of("测试"))))
                .isInstanceOfSatisfying(ModelClientException.class, exception -> {
                    assertThat(exception.code()).isEqualTo(ModelClientErrorCode.INVALID_RESPONSE);
                    assertThat(exception).hasMessage("模型服务响应无效");
                });
    }

    /**
     * 验证 Embedding 响应不接受重复索引，避免向量和输入静默错配。
     */
    @Test
    void rejectsDuplicateEmbeddingIndexes() {
        responseBody = """
                {"data":[
                  {"index":0,"embedding":[0.1]},
                  {"index":0,"embedding":[0.2]}
                ]}
                """;
        EmbeddingModelClient client = openAiClient();

        assertThatThrownBy(() -> client.embed(
                        config(
                                ProviderType.OPENAI_COMPATIBLE,
                                ModelCapability.EMBEDDING,
                                null),
                        new EmbeddingRequest(List.of("甲", "乙"))))
                .isInstanceOfSatisfying(ModelClientException.class, exception ->
                        assertThat(exception.code())
                                .isEqualTo(ModelClientErrorCode.INVALID_RESPONSE));
    }

    /**
     * 验证 Rerank 响应不接受重复候选索引。
     */
    @Test
    void rejectsDuplicateRerankIndexes() {
        responseBody = """
                {"results":[{"index":0,"score":0.9},{"index":0,"score":0.8}]}
                """;
        RerankModelClient client = openAiClient();

        assertThatThrownBy(() -> client.rerank(
                        config(
                                ProviderType.OPENAI_COMPATIBLE,
                                ModelCapability.RERANK,
                                null),
                        new RerankRequest("问题", List.of("文档一", "文档二"), 2)))
                .isInstanceOfSatisfying(ModelClientException.class, exception ->
                        assertThat(exception.code())
                                .isEqualTo(ModelClientErrorCode.INVALID_RESPONSE));
    }

    /**
     * 验证 Rerank 响应数量不得超过请求的 topN。
     */
    @Test
    void rejectsRerankResultsBeyondTopN() {
        responseBody = """
                {"results":[{"index":0,"score":0.9},{"index":1,"score":0.8}]}
                """;
        RerankModelClient client = openAiClient();

        assertThatThrownBy(() -> client.rerank(
                        config(
                                ProviderType.OPENAI_COMPATIBLE,
                                ModelCapability.RERANK,
                                null),
                        new RerankRequest("问题", List.of("文档一", "文档二"), 1)))
                .isInstanceOfSatisfying(ModelClientException.class, exception ->
                        assertThat(exception.code())
                                .isEqualTo(ModelClientErrorCode.INVALID_RESPONSE));
    }

    /**
     * 验证连接失败映射为稳定且脱敏的服务不可用错误。
     */
    @Test
    void redactsUnavailableProvider() {
        server.stop(0);
        ChatModelClient client = openAiClient();

        assertThatThrownBy(() -> client.chat(
                        config(ProviderType.OPENAI_COMPATIBLE, ModelCapability.CHAT, null),
                        new ChatRequest(List.of(new ChatMessage("user", "连接失败")))))
                .isInstanceOfSatisfying(ModelClientException.class, exception -> {
                    assertThat(exception.code())
                            .isEqualTo(ModelClientErrorCode.PROVIDER_UNAVAILABLE);
                    assertThat(exception)
                            .hasMessage("模型服务不可用")
                            .hasNoCause();
                    assertThat(exception.toString()).doesNotContain(API_KEY);
                });
    }

    /**
     * 创建 OpenAI-compatible 测试客户端。
     *
     * @return OpenAI-compatible 客户端
     */
    private OpenAiCompatibleModelClient openAiClient() {
        return new OpenAiCompatibleModelClient(httpClient(), objectMapper);
    }

    /**
     * 创建百炼测试客户端。
     *
     * @return 百炼客户端
     */
    private BailianModelClient bailianClient() {
        return new BailianModelClient(httpClient(), objectMapper);
    }

    /**
     * 创建连接超时为十秒的 JDK HTTP 客户端。
     *
     * @return JDK HTTP 客户端
     */
    private HttpClient httpClient() {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /**
     * 创建指向本地测试服务的模型配置。
     *
     * @param providerType 供应商类型
     * @param capability 模型能力
     * @param endpointOverride 可选端点覆盖
     * @return 模型配置
     */
    private ModelClientConfig config(
            ProviderType providerType,
            ModelCapability capability,
            String endpointOverride) {
        return new ModelClientConfig(
                providerType,
                capability,
                "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort(),
                API_KEY,
                MODEL,
                endpointOverride);
    }

    /**
     * 读取测试服务器捕获的 JSON 请求体。
     *
     * @return JSON 请求树
     */
    private JsonNode capturedJson() throws Exception {
        return objectMapper.readTree(requestBody);
    }

    /**
     * 创建指定数量的 Embedding 测试响应。
     *
     * @param valueOffset 向量值偏移
     * @param count 结果数量
     * @return Embedding JSON 响应
     */
    private String embeddingResponse(int valueOffset, int count) {
        String data = IntStream.range(0, count)
                .mapToObj(index -> """
                        {"index":%d,"embedding":[%s]}
                        """.formatted(index, valueOffset + index + ".0").trim())
                .collect(java.util.stream.Collectors.joining(","));
        return "{\"data\":[" + data + "]}";
    }

    /**
     * 捕获请求并返回当前测试设置的响应。
     *
     * @param exchange 当前 HTTP 交换
     */
    private void handleRequest(HttpExchange exchange) throws IOException {
        int currentRequest = requestCount.getAndIncrement();
        requestPath = exchange.getRequestURI().getPath();
        authorization = exchange.getRequestHeaders().getFirst("Authorization");
        requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String currentResponse = responseBodies.isEmpty()
                ? responseBody
                : responseBodies.get(currentRequest);
        byte[] body = currentResponse.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(responseStatus, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }
}
