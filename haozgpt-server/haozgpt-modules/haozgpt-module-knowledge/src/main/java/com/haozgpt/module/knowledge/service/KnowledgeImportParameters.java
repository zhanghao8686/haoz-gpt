package com.haozgpt.module.knowledge.service;

import com.haozgpt.module.knowledge.document.ChunkStrategy;
import com.haozgpt.module.knowledge.document.DocumentChunkingRequest;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 知识导入批次的规范化处理参数。
 */
public record KnowledgeImportParameters(
        String processingMode,
        ChunkStrategy chunkStrategy,
        int maxTokens,
        int overlapTokens,
        List<String> delimiters,
        Long qaModelConfigId) {

    private static final int MAX_TOKENS_LIMIT = 16_000;

    /**
     * 校验并复制导入参数。
     */
    public KnowledgeImportParameters {
        processingMode = processingMode == null
                ? ""
                : processingMode.trim().toUpperCase();
        if (!List.of("CHUNK", "QA").contains(processingMode)) {
            throw new IllegalArgumentException("文档处理方式不受支持");
        }
        if (chunkStrategy == null) {
            throw new IllegalArgumentException("文档分块策略不能为空");
        }
        if (maxTokens <= 0 || maxTokens > MAX_TOKENS_LIMIT) {
            throw new IllegalArgumentException("最大分片 Token 数必须在 1 到 16000 之间");
        }
        if (overlapTokens < 0 || overlapTokens >= maxTokens) {
            throw new IllegalArgumentException("分片重叠 Token 数必须小于最大 Token 数");
        }
        delimiters = delimiters == null
                ? List.of()
                : delimiters.stream()
                        .filter(value -> value != null && !value.isEmpty())
                        .map(String::strip)
                        .filter(value -> !value.isEmpty())
                        .distinct()
                        .toList();
        if (chunkStrategy == ChunkStrategy.DELIMITER && delimiters.isEmpty()) {
            throw new IllegalArgumentException("指定分隔符策略至少需要一个分隔符");
        }
        if (chunkStrategy != ChunkStrategy.DELIMITER && !delimiters.isEmpty()) {
            throw new IllegalArgumentException("只有指定分隔符策略可以配置分隔符");
        }
        if ("QA".equals(processingMode) && (qaModelConfigId == null || qaModelConfigId <= 0)) {
            throw new IllegalArgumentException("问答对提取必须配置对话模型");
        }
        if ("CHUNK".equals(processingMode) && qaModelConfigId != null) {
            throw new IllegalArgumentException("分块存储不能配置问答提取模型");
        }
    }

    /**
     * 将导入参数转换为统一分块请求。
     *
     * @return 文档分块请求
     */
    public DocumentChunkingRequest toChunkingRequest() {
        return new DocumentChunkingRequest(
                chunkStrategy,
                maxTokens,
                overlapTokens,
                delimiters);
    }

    /**
     * 判断当前批次是否使用问答对提取。
     *
     * @return 使用问答对提取时返回 true
     */
    public boolean isQaMode() {
        return "QA".equals(processingMode);
    }

    /**
     * 将参数编码为稳定的 JSON 对象。
     *
     * @param objectMapper JSON 编解码器
     * @return 参数 JSON
     */
    public String toJson(ObjectMapper objectMapper) {
        ObjectNode object = objectMapper.createObjectNode()
                .put("maxTokens", maxTokens)
                .put("overlapTokens", overlapTokens);
        ArrayNode delimiterArray = object.putArray("delimiters");
        delimiters.forEach(delimiterArray::add);
        return objectMapper.writeValueAsString(object);
    }

    /**
     * 从数据库参数快照读取分块参数。
     *
     * @param objectMapper JSON 编解码器
     * @param processingMode 处理方式
     * @param chunkStrategy 分块策略
     * @param parametersJson 参数 JSON
     * @param qaModelConfigId 问答模型主键
     * @return 规范化导入参数
     */
    public static KnowledgeImportParameters fromJson(
            ObjectMapper objectMapper,
            String processingMode,
            String chunkStrategy,
            String parametersJson,
            Long qaModelConfigId) {
        JsonNode parameters = objectMapper.readTree(
                parametersJson == null || parametersJson.isBlank()
                        ? "{}"
                        : parametersJson);
        List<String> delimiters = new ArrayList<>();
        for (JsonNode delimiter : parameters.path("delimiters")) {
            if (delimiter.isTextual()) {
                delimiters.add(delimiter.asText());
            }
        }
        int maxTokens = parameters.path("maxTokens").asInt(800);
        int overlapTokens = parameters.path("overlapTokens").asInt(80);
        return new KnowledgeImportParameters(
                processingMode,
                ChunkStrategy.valueOf(chunkStrategy),
                maxTokens,
                overlapTokens,
                delimiters,
                qaModelConfigId);
    }

    /**
     * 将接口中的分隔符字符串按字面竖线拆分。
     *
     * @param delimiterText 分隔符字符串
     * @return 普通文本分隔符列表
     */
    public static List<String> parseDelimiterText(String delimiterText) {
        if (delimiterText == null || delimiterText.isBlank()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        int start = 0;
        for (int index = 0; index <= delimiterText.length(); index++) {
            if (index == delimiterText.length() || delimiterText.charAt(index) == '|') {
                String value = delimiterText.substring(start, index).strip();
                if (!value.isEmpty() && !result.contains(value)) {
                    result.add(value);
                }
                start = index + 1;
            }
        }
        return List.copyOf(result);
    }
}
