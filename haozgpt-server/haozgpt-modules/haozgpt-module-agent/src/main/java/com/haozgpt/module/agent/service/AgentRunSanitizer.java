package com.haozgpt.module.agent.service;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Component
public class AgentRunSanitizer {

    private static final String REDACTED = "***";
    private static final Set<String> SENSITIVE_FIELDS = Set.of(
            "apikey",
            "api_key",
            "api-key",
            "authorization",
            "cookie",
            "credential",
            "password",
            "secret",
            "token");
    private static final Pattern BEARER_PATTERN =
            Pattern.compile("(?i)Bearer\\s+[^\\s,;]+");
    private static final Pattern SECRET_KEY_PATTERN =
            Pattern.compile("(?i)\\bsk-[A-Za-z0-9_-]{8,}\\b");
    private static final Pattern ASSIGNMENT_PATTERN = Pattern.compile(
            "(?i)(api[_-]?key|authorization|credential|password|secret|token)"
                    + "(\\s*[:=]\\s*)[^\\s,;]+");

    private final ObjectMapper objectMapper;

    /**
     * 创建运行数据脱敏器。
     *
     * @param objectMapper JSON 编解码器
     */
    public AgentRunSanitizer(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 递归脱敏 JSON 字段和普通文本中的常见凭证。
     *
     * @param value 原始 JSON
     * @return 脱敏副本
     */
    public JsonNode sanitize(JsonNode value) {
        if (value == null || value.isNull() || value.isMissingNode()) {
            return objectMapper.getNodeFactory().nullNode();
        }
        if (value.isObject()) {
            ObjectNode result = objectMapper.createObjectNode();
            value.properties().forEach(entry -> result.set(
                    entry.getKey(),
                    isSensitiveField(entry.getKey())
                            ? objectMapper.getNodeFactory().stringNode(REDACTED)
                            : sanitize(entry.getValue())));
            return result;
        }
        if (value.isArray()) {
            ArrayNode result = objectMapper.createArrayNode();
            value.forEach(item -> result.add(sanitize(item)));
            return result;
        }
        if (value.isString()) {
            return objectMapper.getNodeFactory().stringNode(sanitizeText(value.asString()));
        }
        return value.deepCopy();
    }

    /**
     * 脱敏普通文本中的 Bearer、sk- 密钥和常见键值凭证。
     *
     * @param value 原始文本
     * @return 脱敏文本
     */
    public String sanitizeText(String value) {
        if (value == null) {
            return null;
        }
        String result = BEARER_PATTERN.matcher(value).replaceAll("Bearer " + REDACTED);
        result = SECRET_KEY_PATTERN.matcher(result).replaceAll(REDACTED);
        return ASSIGNMENT_PATTERN.matcher(result).replaceAll("$1$2" + REDACTED);
    }

    /**
     * 判断字段名是否直接承载敏感信息。
     *
     * @param fieldName 字段名
     * @return 是否敏感
     */
    private boolean isSensitiveField(String fieldName) {
        String normalized = fieldName.toLowerCase(Locale.ROOT);
        return SENSITIVE_FIELDS.contains(normalized)
                || normalized.endsWith("password")
                || normalized.endsWith("secret")
                || normalized.endsWith("token")
                || normalized.endsWith("credential")
                || normalized.endsWith("apikey")
                || normalized.endsWith("api_key");
    }
}
