package com.haozgpt.module.knowledge.service;

import com.haozgpt.ai.core.model.ChatMessage;
import com.haozgpt.ai.core.model.ChatResult;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 使用对话模型从来源分片提取可校验的问答对。
 */
@Service
public class KnowledgeQaExtractor {

    private static final String SYSTEM_PROMPT = """
            你是知识库问答对提取器。请只根据用户提供的原文生成问答对。
            只返回 JSON 数组，每一项必须包含非空 question 和 answer 字段。
            不输出 Markdown 代码块、解释、思考过程或原文之外的信息。
            """;

    private final KnowledgeModelInvoker modelInvoker;
    private final ObjectMapper objectMapper;

    /**
     * 创建问答对提取器。
     *
     * @param modelInvoker 模型调用器
     * @param objectMapper JSON 编解码器
     */
    public KnowledgeQaExtractor(
            KnowledgeModelInvoker modelInvoker,
            ObjectMapper objectMapper) {
        this.modelInvoker = modelInvoker;
        this.objectMapper = objectMapper;
    }

    /**
     * 从一段来源正文提取有效问答对。
     *
     * @param modelConfigId 对话模型配置主键
     * @param sourceContent 来源正文
     * @return 有效问答对和模型请求标识
     */
    public ExtractionResult extract(long modelConfigId, String sourceContent) {
        if (sourceContent == null || sourceContent.isBlank()) {
            return new ExtractionResult(List.of(), 0, null);
        }
        String requestId = UUID.randomUUID().toString();
        ChatResult result;
        JsonNode root;
        try {
            result = modelInvoker.chat(
                    modelConfigId,
                    List.of(
                            new ChatMessage("system", SYSTEM_PROMPT),
                            new ChatMessage("user", sourceContent)));
            requestId = firstNonBlank(result.providerRequestId(), requestId);
            root = parseArray(result.content());
        } catch (QaExtractionException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new QaExtractionException(requestId, exception);
        }
        List<QaPair> pairs = new ArrayList<>();
        int invalidItemCount = 0;
        for (JsonNode item : root) {
            String question = item.path("question").asText("").strip();
            String answer = item.path("answer").asText("").strip();
            if (!question.isEmpty() && !answer.isEmpty()) {
                pairs.add(new QaPair(question, answer));
            } else {
                invalidItemCount++;
            }
        }
        return new ExtractionResult(
                List.copyOf(pairs),
                invalidItemCount,
                requestId);
    }

    /**
     * 解析模型返回的 JSON 数组。
     *
     * @param content 模型返回正文
     * @return JSON 数组节点
     */
    private JsonNode parseArray(String content) {
        try {
            JsonNode root = objectMapper.readTree(stripCodeFence(content));
            if (root == null || !root.isArray()) {
                throw invalidResponse();
            }
            return root;
        } catch (JacksonException exception) {
            throw invalidResponse();
        }
    }

    /**
     * 兼容供应商偶尔附带的 JSON 代码块外壳。
     *
     * @param content 模型正文
     * @return 去除代码块后的正文
     */
    private String stripCodeFence(String content) {
        String value = content == null ? "" : content.strip();
        if (!value.startsWith("```")) {
            return value;
        }
        int firstLineEnd = value.indexOf('\n');
        int lastFence = value.lastIndexOf("```");
        if (firstLineEnd < 0 || lastFence <= firstLineEnd) {
            return value;
        }
        return value.substring(firstLineEnd + 1, lastFence).strip();
    }

    /**
     * 创建固定且不包含供应商原始响应的错误。
     *
     * @return 模型响应异常
     */
    private IllegalStateException invalidResponse() {
        return new IllegalStateException("问答对提取模型返回格式无效");
    }

    /**
     * 选择供应商请求标识，缺失时使用服务端生成的请求标识。
     *
     * @param providerRequestId 供应商请求标识
     * @param fallbackRequestId 服务端请求标识
     * @return 可追踪请求标识
     */
    private String firstNonBlank(String providerRequestId, String fallbackRequestId) {
        return providerRequestId == null || providerRequestId.isBlank()
                ? fallbackRequestId
                : providerRequestId;
    }

    public record QaPair(String question, String answer) {
    }

    public record ExtractionResult(
            List<QaPair> pairs,
            int invalidItemCount,
            String requestId) {
    }

    /**
     * 表示问答模型调用或响应校验失败，错误中只保留可追踪请求标识。
     */
    public static final class QaExtractionException extends RuntimeException {

        private final String requestId;

        /**
         * 创建脱敏的问答提取异常。
         *
         * @param requestId 请求标识
         * @param cause 内部异常
         */
        public QaExtractionException(String requestId, Throwable cause) {
            super("问答对提取失败", cause);
            this.requestId = requestId;
        }

        /**
         * 返回请求标识。
         *
         * @return 请求标识
         */
        public String requestId() {
            return requestId;
        }
    }
}
