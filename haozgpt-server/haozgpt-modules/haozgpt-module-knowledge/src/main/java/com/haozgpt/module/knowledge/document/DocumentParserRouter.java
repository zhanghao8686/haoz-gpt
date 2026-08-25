package com.haozgpt.module.knowledge.document;

import com.haozgpt.module.system.api.ExternalServiceConfigurationApi;
import com.haozgpt.module.system.api.ExternalServiceConfigurationSnapshot;
import com.haozgpt.module.system.api.ExternalServiceRuntimeConfiguration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * 按固定快照选择本地或 MinerU 文档解析器。
 */
@Component
public class DocumentParserRouter {

    private final Map<String, DocumentParserAdapter> adapters;
    private final ExternalServiceConfigurationApi configurationApi;

    /**
     * 创建文档解析路由器并注册编译期适配器。
     *
     * @param adapters 文档解析适配器
     * @param configurationApi 外部服务配置接口
     */
    public DocumentParserRouter(
            List<DocumentParserAdapter> adapters,
            ExternalServiceConfigurationApi configurationApi) {
        Map<String, DocumentParserAdapter> registered = new LinkedHashMap<>();
        for (DocumentParserAdapter adapter : adapters) {
            String key = key(adapter.parserType(), adapter.providerCode());
            if (registered.putIfAbsent(key, adapter) != null) {
                throw new IllegalStateException("文档解析适配器编码重复");
            }
        }
        this.adapters = Map.copyOf(registered);
        this.configurationApi = configurationApi;
    }

    /**
     * 使用固定解析器选择解析文档。
     *
     * @param source 文档来源
     * @param selection 固定解析器选择
     * @return 解析结果
     */
    public DocumentParseResult parse(
            DocumentParserAdapter.DocumentSource source,
            ParserSelection selection) {
        if (selection == null || "LOCAL".equals(selection.parserType())) {
            return new DocumentParseResult(
                    localAdapter().parse(new DocumentParserAdapter.DocumentParseRequest(
                            source,
                            null)),
                    false);
        }
        if (!"MINERU".equals(selection.parserType())
                || selection.serviceConfigurationId() == null
                || selection.snapshot() == null
                || selection.snapshot().id() != selection.serviceConfigurationId()
                || !"MINERU".equals(selection.snapshot().serviceType())) {
            throw parsingFailure();
        }
        ExternalServiceRuntimeConfiguration current = configurationApi.resolveRuntime(
                selection.serviceConfigurationId(),
                "MINERU");
        ExternalServiceConfigurationSnapshot snapshot = selection.snapshot();
        ExternalServiceRuntimeConfiguration pinned =
                new ExternalServiceRuntimeConfiguration(
                        snapshot.id(),
                        snapshot.serviceType(),
                        snapshot.providerCode(),
                        snapshot.baseUrl(),
                        snapshot.configSchemaVersion(),
                        snapshot.config(),
                        current.credential());
        DocumentParserAdapter mineru = adapters.get(key(
                "MINERU",
                snapshot.providerCode()));
        if (mineru == null) {
            throw parsingFailure();
        }
        try {
            return new DocumentParseResult(
                    mineru.parse(new DocumentParserAdapter.DocumentParseRequest(
                            source,
                            pinned)),
                    false);
        } catch (DocumentParsingException exception) {
            if (!"LOCAL".equals(selection.fallbackPolicy())) {
                throw exception;
            }
            ParsedDocument fallback = localAdapter().parse(
                    new DocumentParserAdapter.DocumentParseRequest(source, null));
            return new DocumentParseResult(fallback, true);
        }
    }

    /**
     * 查询本地解析适配器。
     *
     * @return 本地解析适配器
     */
    private DocumentParserAdapter localAdapter() {
        DocumentParserAdapter adapter = adapters.get(key("LOCAL", "LOCAL"));
        if (adapter == null) {
            throw new IllegalStateException("本地文档解析适配器未注册");
        }
        return adapter;
    }

    /**
     * 生成适配器注册键。
     *
     * @param parserType 解析器类型
     * @param providerCode 供应商编码
     * @return 注册键
     */
    private String key(String parserType, String providerCode) {
        return parserType + ":" + providerCode;
    }

    /**
     * 创建不包含供应商细节的解析失败。
     *
     * @return 文档解析异常
     */
    private DocumentParsingException parsingFailure() {
        return new DocumentParsingException(
                new IllegalStateException("document parser unavailable"));
    }

    public record ParserSelection(
            String parserType,
            Long serviceConfigurationId,
            String fallbackPolicy,
            ExternalServiceConfigurationSnapshot snapshot) {

        /**
         * 从数据库固定快照恢复解析器选择。
         *
         * @param objectMapper JSON 编解码器
         * @param parserType 解析器类型
         * @param serviceConfigurationId 外部服务配置主键
         * @param fallbackPolicy 失败回退策略
         * @param snapshotJson 非敏感配置快照
         * @return 固定解析器选择
         */
        public static ParserSelection fromSnapshot(
                ObjectMapper objectMapper,
                String parserType,
                Long serviceConfigurationId,
                String fallbackPolicy,
                String snapshotJson) {
            String normalizedType = parserType == null || parserType.isBlank()
                    ? "LOCAL"
                    : parserType.strip().toUpperCase();
            String normalizedFallback =
                    fallbackPolicy == null || fallbackPolicy.isBlank()
                            ? "FAIL"
                            : fallbackPolicy.strip().toUpperCase();
            if ("LOCAL".equals(normalizedType)) {
                return new ParserSelection(
                        "LOCAL",
                        null,
                        normalizedFallback,
                        null);
            }
            try {
                ExternalServiceConfigurationSnapshot snapshot =
                        objectMapper.readValue(
                                snapshotJson == null || snapshotJson.isBlank()
                                        ? "{}"
                                        : snapshotJson,
                                ExternalServiceConfigurationSnapshot.class);
                return new ParserSelection(
                        normalizedType,
                        serviceConfigurationId,
                        normalizedFallback,
                        snapshot);
            } catch (RuntimeException exception) {
                throw new DocumentParsingException(exception);
            }
        }
    }

    public record DocumentParseResult(
            ParsedDocument document,
            boolean fallbackApplied) {
    }
}
