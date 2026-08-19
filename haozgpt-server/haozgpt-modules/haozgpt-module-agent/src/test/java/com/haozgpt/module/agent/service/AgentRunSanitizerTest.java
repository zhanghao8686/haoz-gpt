package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class AgentRunSanitizerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AgentRunSanitizer sanitizer = new AgentRunSanitizer(objectMapper);

    /**
     * 验证敏感字段和嵌入普通文本的常见密钥都会被脱敏。
     */
    @Test
    void redactsSensitiveFieldsAndSecretPatterns() {
        var input = objectMapper.readTree(
                """
                {
                  "authorization":"Bearer visible-token",
                  "nested":{"apiKey":"sk-sensitive-value"},
                  "message":"请检查 api_key=sk-another-secret-value"
                }
                """);

        var sanitized = sanitizer.sanitize(input);

        assertThat(sanitized.toString())
                .contains("\"authorization\":\"***\"")
                .contains("\"apiKey\":\"***\"")
                .doesNotContain("visible-token")
                .doesNotContain("sk-sensitive-value")
                .doesNotContain("sk-another-secret-value");
    }
}
