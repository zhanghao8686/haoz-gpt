package com.haozgpt.module.system.service;

import com.haozgpt.module.system.api.ModelRuntimeConfiguration;
import com.haozgpt.module.system.api.ModelRuntimeConfigurationService;
import com.haozgpt.module.system.repository.ModelConfigurationRepository;
import com.haozgpt.module.system.repository.ModelConfigurationRepository.ModelRecord;
import com.haozgpt.module.system.repository.ModelConfigurationRepository.ProviderRecord;
import com.haozgpt.operatelog.core.OperateLogRecorder;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import com.haozgpt.web.error.HaozGptProblemException;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
public class ModelConfigurationService implements ModelRuntimeConfigurationService {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final ModelConfigurationRepository repository;
    private final AesGcmCredentialCipher credentialCipher;
    private final ObjectMapper objectMapper;
    private final OperateLogRecorder operateLogRecorder;

    /**
     * 创建模型配置服务并复用平台统一 JSON 编解码器。
     *
     * @param repository 模型配置仓储
     * @param credentialCipher 凭证加密器
     * @param objectMapper JSON 编解码器
     * @param operateLogRecorder 操作日志记录器
     */
    public ModelConfigurationService(
            ModelConfigurationRepository repository,
            AesGcmCredentialCipher credentialCipher,
            ObjectMapper objectMapper,
            OperateLogRecorder operateLogRecorder) {
        this.repository = repository;
        this.credentialCipher = credentialCipher;
        this.objectMapper = objectMapper;
        this.operateLogRecorder = operateLogRecorder;
    }

    /**
     * 查询全部供应商及其模型，不返回凭证明文或密文。
     *
     * @return 供应商配置列表
     */
    public List<ProviderView> listProviders() {
        return repository.findAllProviders().stream().map(this::toView).toList();
    }

    /**
     * 创建模型供应商并加密保存 API Key。
     *
     * @param command 供应商写入命令
     * @return 已保存供应商
     */
    @Transactional
    public ProviderView createProvider(ProviderCommand command) {
        validateProvider(command, true);
        ProviderRecord provider = new ProviderRecord(
                null,
                command.name().trim(),
                command.providerType(),
                normalizedBaseUrl(command.baseUrl()),
                credentialCipher.encrypt(command.apiKey()),
                writeExtensionConfig(command.extensionConfig()),
                normalizedStatus(command.status()));
        try {
            long providerId = repository.createProvider(provider);
            ProviderView result = toView(requireProvider(providerId));
            operateLogRecorder.recordSuccess(
                    "MODEL_PROVIDER_CREATE",
                    "MODEL_PROVIDER",
                    providerId,
                    Map.of(
                            "name", result.name(),
                            "providerType", result.providerType(),
                            "status", result.status()));
            return result;
        } catch (DataIntegrityViolationException exception) {
            throw configurationConflict("供应商名称或配置已存在");
        }
    }

    /**
     * 更新模型供应商，API Key 留空时保留原密钥。
     *
     * @param providerId 供应商主键
     * @param command 供应商写入命令
     * @return 已保存供应商
     */
    @Transactional
    public ProviderView updateProvider(long providerId, ProviderCommand command) {
        ProviderRecord existing = requireProvider(providerId);
        validateProvider(command, false);
        String encryptedApiKey = command.apiKey() == null || command.apiKey().isBlank()
                ? existing.encryptedApiKey()
                : credentialCipher.encrypt(command.apiKey());
        ProviderRecord provider = new ProviderRecord(
                providerId,
                command.name().trim(),
                command.providerType(),
                normalizedBaseUrl(command.baseUrl()),
                encryptedApiKey,
                writeExtensionConfig(command.extensionConfig()),
                normalizedStatus(command.status()));
        try {
            repository.updateProvider(provider);
            ProviderView result = toView(requireProvider(providerId));
            operateLogRecorder.recordSuccess(
                    "MODEL_PROVIDER_UPDATE",
                    "MODEL_PROVIDER",
                    providerId,
                    Map.of(
                            "name", result.name(),
                            "providerType", result.providerType(),
                            "status", result.status()));
            return result;
        } catch (DataIntegrityViolationException exception) {
            throw configurationConflict("供应商名称或配置已存在");
        }
    }

    /**
     * 在指定供应商下创建模型配置。
     *
     * @param providerId 供应商主键
     * @param command 模型写入命令
     * @return 已保存模型
     */
    @Transactional
    public ModelView createModel(long providerId, ModelCommand command) {
        requireProvider(providerId);
        validateModel(command);
        ModelRecord model = new ModelRecord(
                null,
                providerId,
                command.name().trim(),
                command.capability(),
                command.modelName().trim(),
                command.embeddingDimension(),
                blankToNull(command.endpointOverride()),
                normalizedStatus(command.status()));
        try {
            long modelId = repository.createModel(model);
            return toView(requireModel(modelId));
        } catch (DataIntegrityViolationException exception) {
            throw configurationConflict("该供应商下的模型配置已存在");
        }
    }

    /**
     * 更新模型配置，不允许通过更新操作改变所属供应商。
     *
     * @param modelId 模型配置主键
     * @param command 模型写入命令
     * @return 已保存模型
     */
    @Transactional
    public ModelView updateModel(long modelId, ModelCommand command) {
        ModelRecord existing = requireModel(modelId);
        validateModel(command);
        ModelRecord model = new ModelRecord(
                modelId,
                existing.providerId(),
                command.name().trim(),
                command.capability(),
                command.modelName().trim(),
                command.embeddingDimension(),
                blankToNull(command.endpointOverride()),
                normalizedStatus(command.status()));
        try {
            repository.updateModel(model);
            return toView(requireModel(modelId));
        } catch (DataIntegrityViolationException exception) {
            throw configurationConflict("该供应商下的模型配置已存在");
        }
    }

    /**
     * 解析只供后端内部使用的完整模型配置。
     *
     * @param modelConfigId 模型配置主键
     * @return 模型运行配置
     */
    @Override
    public ModelRuntimeConfiguration resolve(long modelConfigId) {
        ModelRecord model = requireModel(modelConfigId);
        ProviderRecord provider = requireProvider(model.providerId());
        if (!"ENABLED".equals(model.status()) || !"ENABLED".equals(provider.status())) {
            throw modelUnavailable("模型或供应商已停用");
        }
        return new ModelRuntimeConfiguration(
                model.id(),
                provider.providerType(),
                model.capability(),
                provider.baseUrl(),
                credentialCipher.decrypt(provider.encryptedApiKey()),
                model.modelName(),
                model.embeddingDimension(),
                model.endpointOverride(),
                readExtensionConfig(provider.extensionConfig()));
    }

    /**
     * 校验供应商输入。
     *
     * @param command 供应商写入命令
     * @param requireApiKey 是否要求 API Key
     */
    private void validateProvider(ProviderCommand command, boolean requireApiKey) {
        if (command == null
                || command.name() == null
                || command.name().isBlank()
                || command.name().length() > 100) {
            throw invalidConfiguration("供应商名称不能为空且不能超过 100 个字符");
        }
        if (!List.of("OPENAI_COMPATIBLE", "BAILIAN").contains(command.providerType())) {
            throw invalidConfiguration("供应商类型不受支持");
        }
        if (requireApiKey && (command.apiKey() == null || command.apiKey().isBlank())) {
            throw invalidConfiguration("API Key 不能为空");
        }
        normalizedBaseUrl(command.baseUrl());
    }

    /**
     * 校验模型输入和 Embedding 维度约束。
     *
     * @param command 模型写入命令
     */
    private void validateModel(ModelCommand command) {
        if (command == null
                || command.name() == null
                || command.name().isBlank()
                || command.modelName() == null
                || command.modelName().isBlank()) {
            throw invalidConfiguration("模型名称和供应商模型名称不能为空");
        }
        if (!List.of("CHAT", "EMBEDDING", "RERANK").contains(command.capability())) {
            throw invalidConfiguration("模型能力不受支持");
        }
        if ("EMBEDDING".equals(command.capability())) {
            if (command.embeddingDimension() == null || command.embeddingDimension() <= 0) {
                throw invalidConfiguration("Embedding 模型必须配置正整数向量维度");
            }
        } else if (command.embeddingDimension() != null) {
            throw invalidConfiguration("非 Embedding 模型不能配置向量维度");
        }
    }

    /**
     * 验证并规范化模型服务基础地址。
     *
     * @param baseUrl 基础地址
     * @return 去除尾部斜线的地址
     */
    private String normalizedBaseUrl(String baseUrl) {
        try {
            URI uri = URI.create(baseUrl == null ? "" : baseUrl.trim());
            if (!List.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null) {
                throw new IllegalArgumentException();
            }
            String normalized = uri.toString();
            return normalized.endsWith("/")
                    ? normalized.substring(0, normalized.length() - 1)
                    : normalized;
        } catch (IllegalArgumentException exception) {
            throw invalidConfiguration("模型服务 Base URL 必须是有效的 HTTP 或 HTTPS 地址");
        }
    }

    /**
     * 把供应商记录转换为脱敏查询视图。
     *
     * @param provider 供应商记录
     * @return 脱敏供应商视图
     */
    private ProviderView toView(ProviderRecord provider) {
        List<ModelView> models =
                repository.findModelsByProvider(provider.id()).stream().map(this::toView).toList();
        return new ProviderView(
                provider.id(),
                provider.name(),
                provider.providerType(),
                provider.baseUrl(),
                provider.encryptedApiKey() != null && !provider.encryptedApiKey().isBlank(),
                readExtensionConfig(provider.extensionConfig()),
                provider.status(),
                models);
    }

    /**
     * 把模型记录转换为公开查询视图。
     *
     * @param model 模型记录
     * @return 模型视图
     */
    private ModelView toView(ModelRecord model) {
        return new ModelView(
                model.id(),
                model.name(),
                model.capability(),
                model.modelName(),
                model.embeddingDimension(),
                model.endpointOverride(),
                model.status());
    }

    /**
     * 查询必须存在的供应商。
     *
     * @param providerId 供应商主键
     * @return 供应商记录
     */
    private ProviderRecord requireProvider(long providerId) {
        return repository.findProvider(providerId)
                .orElseThrow(() -> notFound("模型供应商不存在"));
    }

    /**
     * 查询必须存在的模型配置。
     *
     * @param modelId 模型配置主键
     * @return 模型记录
     */
    private ModelRecord requireModel(long modelId) {
        return repository.findModel(modelId)
                .orElseThrow(() -> notFound("模型配置不存在"));
    }

    /**
     * 将扩展配置序列化为 JSON。
     *
     * @param extensionConfig 扩展配置
     * @return JSON 文本
     */
    private String writeExtensionConfig(Map<String, Object> extensionConfig) {
        try {
            return objectMapper.writeValueAsString(
                    extensionConfig == null ? Map.of() : extensionConfig);
        } catch (JacksonException exception) {
            throw invalidConfiguration("供应商扩展配置不是有效 JSON");
        }
    }

    /**
     * 将数据库 JSON 解析为只读 Map。
     *
     * @param extensionConfig JSON 文本
     * @return 扩展配置
     */
    private Map<String, Object> readExtensionConfig(String extensionConfig) {
        try {
            return Collections.unmodifiableMap(objectMapper.readValue(extensionConfig, MAP_TYPE));
        } catch (JacksonException exception) {
            throw new IllegalStateException("数据库中的供应商扩展配置无效", exception);
        }
    }

    /**
     * 把空字符串转换为 null。
     *
     * @param value 输入文本
     * @return 规范化文本
     */
    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 规范化启停状态。
     *
     * @param status 输入状态
     * @return 数据库状态
     */
    private String normalizedStatus(String status) {
        String normalized = status == null || status.isBlank() ? "ENABLED" : status;
        if (!List.of("ENABLED", "DISABLED").contains(normalized)) {
            throw invalidConfiguration("配置状态不受支持");
        }
        return normalized;
    }

    /**
     * 创建配置输入错误。
     *
     * @param detail 错误说明
     * @return 配置错误
     */
    private HaozGptProblemException invalidConfiguration(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "validation-failed",
                "模型配置校验失败",
                detail);
    }

    /**
     * 创建配置冲突错误。
     *
     * @param detail 错误说明
     * @return 冲突错误
     */
    private HaozGptProblemException configurationConflict(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "model-configuration-conflict",
                "模型配置冲突",
                detail);
    }

    /**
     * 创建资源不存在错误。
     *
     * @param detail 错误说明
     * @return 资源不存在错误
     */
    private HaozGptProblemException notFound(String detail) {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "resource-not-found",
                "资源不存在",
                detail);
    }

    /**
     * 创建模型不可用错误。
     *
     * @param detail 错误说明
     * @return 模型不可用错误
     */
    public HaozGptProblemException modelUnavailable(String detail) {
        return new HaozGptProblemException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "model-unavailable",
                "模型不可用",
                detail);
    }

    public record ProviderCommand(
            String name,
            String providerType,
            String baseUrl,
            String apiKey,
            Map<String, Object> extensionConfig,
            String status) {
    }

    public record ModelCommand(
            String name,
            String capability,
            String modelName,
            Integer embeddingDimension,
            String endpointOverride,
            String status) {
    }

    public record ProviderView(
            long id,
            String name,
            String providerType,
            String baseUrl,
            boolean apiKeyConfigured,
            Map<String, Object> extensionConfig,
            String status,
            List<ModelView> models) {
    }

    public record ModelView(
            long id,
            String name,
            String capability,
            String modelName,
            Integer embeddingDimension,
            String endpointOverride,
            String status) {
    }
}
