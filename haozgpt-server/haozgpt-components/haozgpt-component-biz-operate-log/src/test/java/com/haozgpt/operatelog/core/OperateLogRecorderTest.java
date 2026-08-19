package com.haozgpt.operatelog.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class OperateLogRecorderTest {

    /**
     * 验证审计详情会递归移除凭证和 Token 等敏感字段。
     */
    @Test
    void removesSensitiveFieldsFromAuditDetail() {
        Map<String, Object> sanitized = OperateLogRecorder.sanitizeDetail(Map.of(
                "name", "默认供应商",
                "apiKey", "sk-secret",
                "nested", Map.of(
                        "status", "ENABLED",
                        "authorization", "Bearer secret",
                        "tokenDigest", "digest-value")));

        assertThat(sanitized)
                .containsEntry("name", "默认供应商")
                .doesNotContainKeys("apiKey");
        Map<?, ?> nested = (Map<?, ?>) sanitized.get("nested");
        assertThat(nested.get("status")).isEqualTo("ENABLED");
        assertThat(nested.containsKey("authorization")).isFalse();
        assertThat(nested.containsKey("tokenDigest")).isFalse();
        assertThat(sanitized.toString())
                .doesNotContain("sk-secret", "Bearer secret", "digest-value");
    }

    /**
     * 验证常见敏感字段命名都不会进入审计详情。
     */
    @Test
    void recognizesCredentialFieldNameVariants() {
        Map<String, Object> sanitized = OperateLogRecorder.sanitizeDetail(Map.of(
                "api_key", "secret-1",
                "encryptedApiKey", "secret-2",
                "credentialHeader", "Authorization",
                "accessToken", "secret-3",
                "safeStatus", "ENABLED"));

        assertThat(sanitized)
                .hasSize(1)
                .containsEntry("safeStatus", "ENABLED");
    }
}
