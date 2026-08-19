package com.haozgpt.module.system.service;

import com.haozgpt.ai.core.ModelClientRegistry;
import com.haozgpt.ai.core.exception.ModelClientErrorCode;
import com.haozgpt.ai.core.exception.ModelClientException;
import com.haozgpt.ai.core.model.ChatMessage;
import com.haozgpt.ai.core.model.ChatRequest;
import com.haozgpt.ai.core.model.EmbeddingRequest;
import com.haozgpt.ai.core.model.EmbeddingResult;
import com.haozgpt.ai.core.model.ModelCapability;
import com.haozgpt.ai.core.model.ModelClientConfig;
import com.haozgpt.ai.core.model.ProviderType;
import com.haozgpt.ai.core.model.RerankRequest;
import com.haozgpt.module.system.api.ModelRuntimeConfiguration;
import com.haozgpt.web.error.HaozGptProblemException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class ModelConnectionTestService {

    private final ModelConfigurationService modelConfigurationService;
    private final ModelClientRegistry modelClientRegistry;

    /**
     * 创建模型连接测试服务。
     *
     * @param modelConfigurationService 模型配置服务
     * @param modelClientRegistry 模型客户端注册表
     */
    public ModelConnectionTestService(
            ModelConfigurationService modelConfigurationService,
            ModelClientRegistry modelClientRegistry) {
        this.modelConfigurationService = modelConfigurationService;
        this.modelClientRegistry = modelClientRegistry;
    }

    /**
     * 按模型声明的能力执行最小连接测试，失败不会修改现有配置。
     *
     * @param modelConfigId 模型配置主键
     * @return 连接测试结果
     */
    public ConnectionTestResult test(long modelConfigId) {
        ModelRuntimeConfiguration runtimeConfiguration =
                modelConfigurationService.resolve(modelConfigId);
        ProviderType providerType = ProviderType.valueOf(runtimeConfiguration.providerType());
        ModelCapability capability = ModelCapability.valueOf(runtimeConfiguration.capability());
        ModelClientConfig clientConfig = new ModelClientConfig(
                providerType,
                capability,
                runtimeConfiguration.baseUrl(),
                runtimeConfiguration.apiKey(),
                runtimeConfiguration.modelName(),
                runtimeConfiguration.endpointOverride());
        try {
            return switch (capability) {
                case CHAT -> testChat(clientConfig, providerType);
                case EMBEDDING -> testEmbedding(
                        clientConfig,
                        providerType,
                        runtimeConfiguration.embeddingDimension());
                case RERANK -> testRerank(clientConfig, providerType);
            };
        } catch (ModelClientException exception) {
            throw mapClientError(exception);
        }
    }

    /**
     * 调用对话模型并验证返回文本。
     *
     * @param clientConfig 模型客户端配置
     * @param providerType 供应商类型
     * @return 连接测试结果
     */
    private ConnectionTestResult testChat(
            ModelClientConfig clientConfig,
            ProviderType providerType) {
        String content = modelClientRegistry
                .chat(providerType)
                .chat(
                        clientConfig,
                        new ChatRequest(List.of(new ChatMessage("user", "ping"))))
                .content();
        if (content.isBlank()) {
            throw new ModelClientException(ModelClientErrorCode.INVALID_RESPONSE);
        }
        return new ConnectionTestResult(true, "对话模型连接成功", null);
    }

    /**
     * 调用 Embedding 模型并严格校验返回向量维度。
     *
     * @param clientConfig 模型客户端配置
     * @param providerType 供应商类型
     * @param expectedDimension 配置的向量维度
     * @return 连接测试结果
     */
    private ConnectionTestResult testEmbedding(
            ModelClientConfig clientConfig,
            ProviderType providerType,
            Integer expectedDimension) {
        EmbeddingResult result = modelClientRegistry
                .embedding(providerType)
                .embed(
                        clientConfig,
                        new EmbeddingRequest(List.of("HaozGPT connection test")));
        if (result.items().size() != 1) {
            throw new ModelClientException(ModelClientErrorCode.INVALID_RESPONSE);
        }
        int actualDimension = result.items().getFirst().vector().size();
        if (expectedDimension == null || actualDimension != expectedDimension) {
            throw modelConfigurationService.modelUnavailable(
                    "Embedding 向量维度不匹配，配置为 "
                            + expectedDimension
                            + "，实际返回 "
                            + actualDimension);
        }
        return new ConnectionTestResult(true, "Embedding 模型连接成功", actualDimension);
    }

    /**
     * 调用 Rerank 模型并验证返回至少一个有效排序结果。
     *
     * @param clientConfig 模型客户端配置
     * @param providerType 供应商类型
     * @return 连接测试结果
     */
    private ConnectionTestResult testRerank(
            ModelClientConfig clientConfig,
            ProviderType providerType) {
        var result = modelClientRegistry
                .rerank(providerType)
                .rerank(
                        clientConfig,
                        new RerankRequest(
                                "HaozGPT connection test",
                                List.of("relevant document", "other document"),
                                1));
        if (result.items().isEmpty()) {
            throw new ModelClientException(ModelClientErrorCode.INVALID_RESPONSE);
        }
        return new ConnectionTestResult(true, "Rerank 模型连接成功", null);
    }

    /**
     * 将模型组件错误转换为稳定且脱敏的管理 API 错误。
     *
     * @param exception 模型组件错误
     * @return 管理 API 错误
     */
    private HaozGptProblemException mapClientError(ModelClientException exception) {
        if (exception.code() == ModelClientErrorCode.CAPABILITY_UNSUPPORTED) {
            return new HaozGptProblemException(
                    HttpStatus.UNPROCESSABLE_CONTENT,
                    "model-capability-unsupported",
                    "模型能力不受支持",
                    "当前供应商不支持该模型能力");
        }
        return modelConfigurationService.modelUnavailable("模型服务连接测试失败");
    }

    public record ConnectionTestResult(
            boolean success,
            String detail,
            Integer actualEmbeddingDimension) {
    }
}
