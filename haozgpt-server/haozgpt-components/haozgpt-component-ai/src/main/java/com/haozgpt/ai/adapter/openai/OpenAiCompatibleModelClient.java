package com.haozgpt.ai.adapter.openai;

import com.haozgpt.ai.core.exception.ModelClientErrorCode;
import com.haozgpt.ai.core.exception.ModelClientException;
import com.haozgpt.ai.core.model.ChatRequest;
import com.haozgpt.ai.core.model.ChatResult;
import com.haozgpt.ai.core.model.EmbeddingRequest;
import com.haozgpt.ai.core.model.EmbeddingItem;
import com.haozgpt.ai.core.model.EmbeddingResult;
import com.haozgpt.ai.core.model.ModelCapability;
import com.haozgpt.ai.core.model.ModelClientConfig;
import com.haozgpt.ai.core.model.ProviderType;
import com.haozgpt.ai.core.model.RerankItem;
import com.haozgpt.ai.core.model.RerankRequest;
import com.haozgpt.ai.core.model.RerankResult;
import com.haozgpt.ai.core.port.ChatModelClient;
import com.haozgpt.ai.core.port.EmbeddingModelClient;
import com.haozgpt.ai.core.port.RerankModelClient;
import java.io.IOException;
import java.io.InputStream;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

public class OpenAiCompatibleModelClient
        implements ChatModelClient, EmbeddingModelClient, RerankModelClient {

    private static final String CHAT_ENDPOINT = "/chat/completions";
    private static final String EMBEDDING_ENDPOINT = "/embeddings";
    private static final String RERANK_ENDPOINT = "/rerank";
    private static final Duration CHAT_TIMEOUT = Duration.ofSeconds(120);
    private static final Duration MODEL_TIMEOUT = Duration.ofSeconds(60);

    protected final HttpClient httpClient;
    protected final ObjectMapper objectMapper;

    /**
     * 创建 OpenAI-compatible 模型客户端。
     *
     * @param httpClient JDK HTTP 客户端
     * @param objectMapper JSON 编解码器
     */
    public OpenAiCompatibleModelClient(HttpClient httpClient, ObjectMapper objectMapper) {
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 返回 OpenAI-compatible 供应商类型。
     *
     * @return 供应商类型
     */
    @Override
    public ProviderType providerType() {
        return ProviderType.OPENAI_COMPATIBLE;
    }

    /**
     * 声明 OpenAI-compatible 首版支持的能力。
     *
     * @return 三种模型能力
     */
    @Override
    public Set<ModelCapability> supportedCapabilities() {
        return Set.of(
                ModelCapability.CHAT,
                ModelCapability.EMBEDDING,
                ModelCapability.RERANK);
    }

    /**
     * 调用 OpenAI-compatible 对话端点。
     *
     * @param config 模型运行配置
     * @param request 对话请求
     * @return 对话结果
     */
    @Override
    public ChatResult chat(ModelClientConfig config, ChatRequest request) {
        requireCapability(config, ModelCapability.CHAT);
        ObjectNode body = chatBody(config, request);
        long startedNanos = System.nanoTime();
        JsonResponse response = postJsonWithMetadata(
                config,
                CHAT_ENDPOINT,
                CHAT_TIMEOUT,
                body);
        return chatResult(
                response.body(),
                response.providerRequestId(),
                null,
                elapsedMillis(startedNanos));
    }

    /**
     * 调用 OpenAI-compatible 流式对话端点并解析标准 SSE 数据行。
     *
     * @param config 模型运行配置
     * @param request 对话请求
     * @param deltaConsumer 文本增量接收器
     * @return 完整对话结果
     */
    @Override
    public ChatResult chatStream(
            ModelClientConfig config,
            ChatRequest request,
            Consumer<String> deltaConsumer) {
        requireCapability(config, ModelCapability.CHAT);
        ObjectNode body = chatBody(config, request).put("stream", true);
        HttpRequest httpRequest = buildPostRequest(config, CHAT_ENDPOINT, CHAT_TIMEOUT, body);
        long startedNanos = System.nanoTime();
        HttpResponse<InputStream> response;
        try {
            response = httpClient.send(
                    httpRequest,
                    HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpTimeoutException exception) {
            throw new ModelClientException(ModelClientErrorCode.TIMEOUT);
        } catch (IOException exception) {
            throw new ModelClientException(ModelClientErrorCode.PROVIDER_UNAVAILABLE);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ModelClientException(ModelClientErrorCode.PROVIDER_UNAVAILABLE);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            closeQuietly(response.body());
            throw new ModelClientException(ModelClientErrorCode.HTTP_ERROR);
        }
        StringBuilder content = new StringBuilder();
        String model = null;
        String finishReason = null;
        Long promptTokens = null;
        Long completionTokens = null;
        Long firstTokenLatencyMs = null;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith("data:")) {
                    continue;
                }
                String data = line.substring("data:".length()).trim();
                if ("[DONE]".equals(data)) {
                    break;
                }
                JsonNode chunk = readJson(data);
                if (chunk.path("model").isString()) {
                    model = chunk.path("model").stringValue();
                }
                JsonNode choice = chunk.path("choices").path(0);
                if (choice.path("finish_reason").isString()) {
                    finishReason = choice.path("finish_reason").stringValue();
                }
                JsonNode usage = chunk.path("usage");
                if (usage.isObject()) {
                    promptTokens = nullableNonNegativeLong(
                            usage.path("prompt_tokens"));
                    completionTokens = nullableNonNegativeLong(
                            usage.path("completion_tokens"));
                }
                String delta = streamDelta(chunk);
                if (!delta.isEmpty()) {
                    if (firstTokenLatencyMs == null) {
                        firstTokenLatencyMs = elapsedMillis(startedNanos);
                    }
                    content.append(delta);
                    deltaConsumer.accept(delta);
                }
            }
        } catch (IOException exception) {
            throw new ModelClientException(ModelClientErrorCode.PROVIDER_UNAVAILABLE);
        }
        if (content.isEmpty()) {
            throw invalidResponse();
        }
        Long totalLatencyMs = elapsedMillis(startedNanos);
        String providerRequestId = firstHeader(
                response.headers(),
                "x-request-id",
                "request-id");
        return new ChatResult(
                content.toString(),
                model,
                finishReason,
                promptTokens,
                completionTokens,
                providerRequestId,
                firstTokenLatencyMs,
                totalLatencyMs);
    }

    /**
     * 构造统一对话请求体。
     *
     * @param config 模型配置
     * @param request 对话请求
     * @return JSON 请求体
     */
    private ObjectNode chatBody(ModelClientConfig config, ChatRequest request) {
        ObjectNode body = objectMapper.createObjectNode().put("model", config.model());
        ArrayNode messages = body.putArray("messages");
        request.messages().forEach(message -> messages.add(objectMapper.createObjectNode()
                .put("role", message.role())
                .put("content", message.content())));
        return body;
    }

    /**
     * 读取一个标准流式响应块中的文本增量。
     *
     * @param data SSE 数据文本
     * @return 文本增量
     */
    private String streamDelta(JsonNode data) {
        JsonNode content = data.path("choices").path(0).path("delta").path("content");
        if (content.isMissingNode() || content.isNull()) {
            return "";
        }
        if (!content.isString()) {
            throw invalidResponse();
        }
        return content.stringValue();
    }

    /**
     * 调用 OpenAI-compatible Embedding 端点。
     *
     * @param config 模型运行配置
     * @param request Embedding 请求
     * @return Embedding 结果
     */
    @Override
    public EmbeddingResult embed(ModelClientConfig config, EmbeddingRequest request) {
        requireCapability(config, ModelCapability.EMBEDDING);
        ObjectNode body = objectMapper.createObjectNode().put("model", config.model());
        ArrayNode inputs = body.putArray("input");
        request.inputs().forEach(inputs::add);

        JsonNode data = post(config, EMBEDDING_ENDPOINT, MODEL_TIMEOUT, body).path("data");
        if (!data.isArray() || data.size() != request.inputs().size()) {
            throw invalidResponse();
        }
        List<EmbeddingItem> items = new ArrayList<>(data.size());
        boolean[] seenIndexes = new boolean[request.inputs().size()];
        for (JsonNode item : data) {
            JsonNode index = item.path("index");
            JsonNode embedding = item.path("embedding");
            if (!index.isIntegralNumber()
                    || index.asInt() < 0
                    || index.asInt() >= request.inputs().size()
                    || seenIndexes[index.asInt()]
                    || !embedding.isArray()
                    || embedding.isEmpty()) {
                throw invalidResponse();
            }
            seenIndexes[index.asInt()] = true;
            List<Double> vector = new ArrayList<>(embedding.size());
            for (JsonNode value : embedding) {
                if (!value.isNumber() || !Double.isFinite(value.asDouble())) {
                    throw invalidResponse();
                }
                vector.add(value.asDouble());
            }
            items.add(new EmbeddingItem(index.asInt(), vector));
        }
        return new EmbeddingResult(items);
    }

    /**
     * 调用项目约定的 OpenAI-compatible Rerank 端点。
     *
     * @param config 模型运行配置
     * @param request Rerank 请求
     * @return Rerank 结果
     */
    @Override
    public RerankResult rerank(ModelClientConfig config, RerankRequest request) {
        requireCapability(config, ModelCapability.RERANK);
        ObjectNode body = objectMapper.createObjectNode()
                .put("model", config.model())
                .put("query", request.query())
                .put("top_n", request.topN());
        ArrayNode documents = body.putArray("documents");
        request.documents().forEach(documents::add);

        JsonNode results = post(config, RERANK_ENDPOINT, MODEL_TIMEOUT, body).path("results");
        return rerankResult(
                results,
                "score",
                request.documents().size(),
                request.topN());
    }

    /**
     * 校验当前适配器和运行配置是否匹配请求能力。
     *
     * @param config 模型运行配置
     * @param expectedCapability 当前调用需要的能力
     */
    protected final void requireCapability(
            ModelClientConfig config,
            ModelCapability expectedCapability) {
        if (config.providerType() != providerType()
                || config.capability() != expectedCapability
                || !supportedCapabilities().contains(expectedCapability)) {
            throw new ModelClientException(ModelClientErrorCode.CAPABILITY_UNSUPPORTED);
        }
    }

    /**
     * 发送 JSON 请求并只返回合法的成功响应。
     *
     * @param config 模型运行配置
     * @param defaultEndpoint 默认端点
     * @param timeout 读取超时
     * @param body JSON 请求体
     * @return JSON 响应树
     */
    protected final JsonNode post(
            ModelClientConfig config,
            String defaultEndpoint,
            Duration timeout,
            ObjectNode body) {
        return postJsonWithMetadata(config, defaultEndpoint, timeout, body).body();
    }

    /**
     * 发送 JSON 请求并保留供应商请求标识，供对话详情使用。
     *
     * @param config 模型运行配置
     * @param defaultEndpoint 默认端点
     * @param timeout 读取超时
     * @param body JSON 请求体
     * @return JSON 响应和供应商请求标识
     */
    private JsonResponse postJsonWithMetadata(
            ModelClientConfig config,
            String defaultEndpoint,
            Duration timeout,
            ObjectNode body) {
        HttpRequest request = buildPostRequest(config, defaultEndpoint, timeout, body);

        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException exception) {
            throw new ModelClientException(ModelClientErrorCode.TIMEOUT);
        } catch (IOException exception) {
            throw new ModelClientException(ModelClientErrorCode.PROVIDER_UNAVAILABLE);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ModelClientException(ModelClientErrorCode.PROVIDER_UNAVAILABLE);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new ModelClientException(ModelClientErrorCode.HTTP_ERROR);
        }
        try {
            JsonNode json = objectMapper.readTree(response.body());
            if (json == null || !json.isObject()) {
                throw invalidResponse();
            }
            String providerRequestId = firstHeader(
                    response.headers(),
                    "x-request-id",
                    "request-id");
            if (providerRequestId == null && json.path("id").isTextual()) {
                providerRequestId = json.path("id").stringValue();
            }
            return new JsonResponse(json, providerRequestId);
        } catch (JacksonException exception) {
            throw invalidResponse();
        }
    }

    /**
     * 构造带 Bearer 凭证和 JSON 正文的模型请求。
     *
     * @param config 模型运行配置
     * @param defaultEndpoint 默认端点
     * @param timeout 请求超时
     * @param body JSON 请求体
     * @return HTTP 请求
     */
    private HttpRequest buildPostRequest(
            ModelClientConfig config,
            String defaultEndpoint,
            Duration timeout,
            ObjectNode body) {
        try {
            return HttpRequest.newBuilder(resolveEndpoint(config, defaultEndpoint))
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + config.apiKey())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(body)))
                    .build();
        } catch (JacksonException | IllegalArgumentException exception) {
            throw new ModelClientException(ModelClientErrorCode.PROVIDER_UNAVAILABLE);
        }
    }

    /**
     * 尽力关闭未消费的模型响应流。
     *
     * @param inputStream 响应流
     */
    private void closeQuietly(InputStream inputStream) {
        try {
            inputStream.close();
        } catch (IOException ignored) {
            // 已使用稳定模型错误替代外部响应，此处不覆盖原始错误。
        }
    }

    /**
     * 将供应商重排结果转换为平台统一结构。
     *
     * @param results 供应商结果数组
     * @param scoreField 分数字段名
     * @param documentCount 原始候选数量
     * @param maxResultCount 最大返回数量
     * @return 平台统一重排结果
     */
    protected final RerankResult rerankResult(
            JsonNode results,
            String scoreField,
            int documentCount,
            int maxResultCount) {
        if (!results.isArray()
                || results.isEmpty()
                || results.size() > maxResultCount) {
            throw invalidResponse();
        }
        List<RerankItem> items = new ArrayList<>(results.size());
        boolean[] seenIndexes = new boolean[documentCount];
        for (JsonNode result : results) {
            JsonNode index = result.path("index");
            JsonNode score = result.path(scoreField);
            if (!index.isIntegralNumber()
                    || index.asInt() < 0
                    || index.asInt() >= documentCount
                    || seenIndexes[index.asInt()]
                    || !score.isNumber()
                    || !Double.isFinite(score.asDouble())) {
                throw invalidResponse();
            }
            seenIndexes[index.asInt()] = true;
            items.add(new RerankItem(index.asInt(), score.asDouble()));
        }
        return new RerankResult(items);
    }

    /**
     * 合并 Base URL 与默认或覆盖端点。
     *
     * @param config 模型运行配置
     * @param defaultEndpoint 默认端点
     * @return 完整请求地址
     */
    private URI resolveEndpoint(ModelClientConfig config, String defaultEndpoint) {
        String endpoint = config.endpointOverride() == null
                ? defaultEndpoint
                : config.endpointOverride();
        URI endpointUri = URI.create(endpoint);
        if (endpointUri.isAbsolute()) {
            return endpointUri;
        }
        String baseUrl = config.baseUrl().endsWith("/")
                ? config.baseUrl().substring(0, config.baseUrl().length() - 1)
                : config.baseUrl();
        String path = endpoint.startsWith("/") ? endpoint : "/" + endpoint;
        return URI.create(baseUrl + path);
    }

    /**
     * 创建不包含供应商响应正文的非法响应异常。
     *
     * @return 稳定非法响应异常
     */
    private static ModelClientException invalidResponse() {
        return new ModelClientException(ModelClientErrorCode.INVALID_RESPONSE);
    }

    /**
     * 将非流式对话响应转换为包含真实供应商元数据的结果。
     *
     * @param response 供应商响应
     * @param providerRequestId 供应商请求标识
     * @param firstTokenLatencyMs 首字耗时
     * @param totalLatencyMs 总耗时
     * @return 对话结果
     */
    private ChatResult chatResult(
            JsonNode response,
            String providerRequestId,
            Long firstTokenLatencyMs,
            Long totalLatencyMs) {
        JsonNode choice = response.path("choices").path(0);
        JsonNode content = choice.path("message").path("content");
        if (!content.isString()) {
            throw invalidResponse();
        }
        JsonNode usage = response.path("usage");
        return new ChatResult(
                content.stringValue(),
                textOrNull(response.path("model")),
                textOrNull(choice.path("finish_reason")),
                nullableNonNegativeLong(usage.path("prompt_tokens")),
                nullableNonNegativeLong(usage.path("completion_tokens")),
                providerRequestId,
                firstTokenLatencyMs,
                totalLatencyMs);
    }

    /**
     * 解析一行 SSE JSON 数据。
     *
     * @param data SSE 数据
     * @return JSON 节点
     */
    private JsonNode readJson(String data) {
        try {
            return objectMapper.readTree(data);
        } catch (JacksonException exception) {
            throw invalidResponse();
        }
    }

    /**
     * 读取供应商响应中的可选文本。
     *
     * @param value JSON 字段
     * @return 非空文本或空值
     */
    private String textOrNull(JsonNode value) {
        return value.isTextual() && !value.stringValue().isBlank()
                ? value.stringValue()
                : null;
    }

    /**
     * 读取供应商响应中的可选非负长整数。
     *
     * @param value JSON 字段
     * @return 非负数或空值
     */
    private Long nullableNonNegativeLong(JsonNode value) {
        return value.isIntegralNumber() && value.asLong() >= 0
                ? value.asLong()
                : null;
    }

    /**
     * 从响应头按优先级读取供应商请求标识。
     *
     * @param headers 响应头
     * @param names 候选头名称
     * @return 请求标识或空值
     */
    private String firstHeader(
            java.net.http.HttpHeaders headers,
            String... names) {
        for (String name : names) {
            Optional<String> value = headers.firstValue(name);
            if (value.isPresent() && !value.get().isBlank()) {
                return value.get();
            }
        }
        return null;
    }

    /**
     * 计算从请求发出到当前时刻的毫秒耗时。
     *
     * @param startedNanos 单调时钟起点
     * @return 非负毫秒数
     */
    private Long elapsedMillis(long startedNanos) {
        return Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
    }

    private record JsonResponse(JsonNode body, String providerRequestId) {
    }
}
