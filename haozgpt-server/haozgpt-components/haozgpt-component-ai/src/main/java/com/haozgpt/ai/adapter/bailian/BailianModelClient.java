package com.haozgpt.ai.adapter.bailian;

import com.haozgpt.ai.adapter.openai.OpenAiCompatibleModelClient;
import com.haozgpt.ai.core.model.EmbeddingItem;
import com.haozgpt.ai.core.model.EmbeddingRequest;
import com.haozgpt.ai.core.model.EmbeddingResult;
import com.haozgpt.ai.core.model.ModelCapability;
import com.haozgpt.ai.core.model.ModelClientConfig;
import com.haozgpt.ai.core.model.ProviderType;
import com.haozgpt.ai.core.model.RerankRequest;
import com.haozgpt.ai.core.model.RerankResult;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

public final class BailianModelClient extends OpenAiCompatibleModelClient {

    private static final String RERANK_ENDPOINT =
            "/api/v1/services/rerank/text-rerank/text-rerank";
    private static final String QWEN3_RERANK_MODEL = "qwen3-rerank";
    private static final String QWEN3_RERANK_ENDPOINT = "/compatible-api/v1/reranks";
    private static final int EMBEDDING_BATCH_SIZE = 20;
    private static final Duration RERANK_TIMEOUT = Duration.ofSeconds(60);

    /**
     * 创建百炼模型客户端。
     *
     * @param httpClient JDK HTTP 客户端
     * @param objectMapper JSON 编解码器
     */
    public BailianModelClient(HttpClient httpClient, ObjectMapper objectMapper) {
        super(httpClient, objectMapper);
    }

    /**
     * 返回百炼供应商类型。
     *
     * @return 百炼供应商类型
     */
    @Override
    public ProviderType providerType() {
        return ProviderType.BAILIAN;
    }

    /**
     * 声明百炼首版支持的能力。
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
     * 按百炼单次最多 20 条输入的限制分批调用 Embedding。
     *
     * @param config 模型运行配置
     * @param request Embedding 请求
     * @return 恢复为全局输入索引的 Embedding 结果
     */
    @Override
    public EmbeddingResult embed(ModelClientConfig config, EmbeddingRequest request) {
        requireCapability(config, ModelCapability.EMBEDDING);
        List<EmbeddingItem> items = new ArrayList<>(request.inputs().size());
        for (int offset = 0; offset < request.inputs().size(); offset += EMBEDDING_BATCH_SIZE) {
            int end = Math.min(offset + EMBEDDING_BATCH_SIZE, request.inputs().size());
            EmbeddingResult batchResult = super.embed(
                    config,
                    new EmbeddingRequest(request.inputs().subList(offset, end)));
            for (EmbeddingItem item : batchResult.items()) {
                items.add(new EmbeddingItem(offset + item.index(), item.vector()));
            }
        }
        return new EmbeddingResult(items);
    }

    /**
     * 调用百炼专有 Rerank 端点。
     *
     * @param config 模型运行配置
     * @param request Rerank 请求
     * @return Rerank 结果
     */
    @Override
    public RerankResult rerank(ModelClientConfig config, RerankRequest request) {
        requireCapability(config, ModelCapability.RERANK);
        if (QWEN3_RERANK_MODEL.equals(config.model())) {
            return rerankQwen3(config, request);
        }
        ObjectNode body = objectMapper.createObjectNode().put("model", config.model());
        ObjectNode input = body.putObject("input").put("query", request.query());
        ArrayNode documents = input.putArray("documents");
        request.documents().forEach(documents::add);
        body.putObject("parameters").put("top_n", request.topN());

        return rerankResult(
                post(config, rerankEndpoint(config), RERANK_TIMEOUT, body)
                        .path("output")
                        .path("results"),
                "relevance_score",
                request.documents().size(),
                request.topN());
    }

    /**
     * 使用百炼 Qwen3 Rerank 当前协议执行重排。
     *
     * @param config 模型运行配置
     * @param request 重排请求
     * @return 统一重排结果
     */
    private RerankResult rerankQwen3(ModelClientConfig config, RerankRequest request) {
        ObjectNode body = objectMapper.createObjectNode()
                .put("model", config.model())
                .put("query", request.query())
                .put("top_n", request.topN());
        ArrayNode documents = body.putArray("documents");
        request.documents().forEach(documents::add);

        return rerankResult(
                post(config, qwen3RerankEndpoint(config), RERANK_TIMEOUT, body)
                        .path("results"),
                "relevance_score",
                request.documents().size(),
                request.topN());
    }

    /**
     * 百炼专有端点不位于 OpenAI-compatible 基础路径下，默认从域名根路径解析。
     *
     * @param config 模型运行配置
     * @return 端点覆盖或百炼专有端点
     */
    private String rerankEndpoint(ModelClientConfig config) {
        if (config.endpointOverride() != null) {
            return config.endpointOverride();
        }
        return URI.create(config.baseUrl()).resolve(RERANK_ENDPOINT).toString();
    }

    /**
     * 解析百炼 Qwen3 Rerank 端点。
     *
     * @param config 模型运行配置
     * @return 端点覆盖或当前兼容端点
     */
    private String qwen3RerankEndpoint(ModelClientConfig config) {
        if (config.endpointOverride() != null) {
            return config.endpointOverride();
        }
        return URI.create(config.baseUrl()).resolve(QWEN3_RERANK_ENDPOINT).toString();
    }
}
