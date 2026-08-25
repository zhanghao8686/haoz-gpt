package com.haozgpt.module.system.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.system.repository.ExternalServiceConfigurationRepository;
import com.haozgpt.module.system.repository.ExternalServiceConfigurationRepository.ExternalServiceRecord;
import com.haozgpt.module.system.repository.ExternalServiceConfigurationRepository.UsageImpact;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import com.haozgpt.security.core.PublicHttpTargetPolicy;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

class ExternalServiceConfigurationServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-21T08:00:00Z");
    private static final String MASTER_KEY = Base64.getEncoder()
            .encodeToString("0123456789abcdef0123456789abcdef".getBytes());

    @Mock
    private ExternalServiceConfigurationRepository repository;

    @Mock
    private GenericHttpExternalServiceTester serviceTester;

    @Mock
    private PublicHttpTargetPolicy targetPolicy;

    private AesGcmCredentialCipher credentialCipher;
    private ExternalServiceConfigurationService service;

    /**
     * 创建外部服务配置测试依赖。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        credentialCipher = AesGcmCredentialCipher.fromBase64(MASTER_KEY);
        service = new ExternalServiceConfigurationService(
                repository,
                credentialCipher,
                targetPolicy,
                serviceTester,
                JsonMapper.builder().build());
    }

    /**
     * 验证创建配置时加密凭证，管理视图只返回固定掩码。
     */
    @Test
    void encryptsCredentialAndReturnsMaskedView() {
        when(repository.create(any())).thenAnswer(invocation -> {
            ExternalServiceRecord draft = invocation.getArgument(0);
            return new ExternalServiceRecord(
                    41L,
                    draft.name(),
                    draft.serviceType(),
                    draft.providerCode(),
                    draft.baseUrl(),
                    draft.encryptedCredential(),
                    draft.configSchemaVersion(),
                    draft.configJson(),
                    "DISABLED",
                    "UNTESTED",
                    null,
                    null,
                    draft.createdByUserId(),
                    NOW,
                    NOW);
        });

        var created = service.create(
                7L,
                new ExternalServiceConfigurationService.ExternalServiceCommand(
                        "文档解析",
                        "MINERU",
                        "GENERIC_HTTP",
                        "https://parser.example.com",
                        "secret-token",
                        1,
                        Map.of(
                                "testPath", "/health",
                                "parsePath", "/parse"),
                        "DISABLED"));

        ArgumentCaptor<ExternalServiceRecord> recordCaptor =
                ArgumentCaptor.forClass(ExternalServiceRecord.class);
        verify(repository).create(recordCaptor.capture());
        assertThat(recordCaptor.getValue().encryptedCredential())
                .startsWith("v1:")
                .doesNotContain("secret-token");
        assertThat(credentialCipher.decrypt(recordCaptor.getValue().encryptedCredential()))
                .isEqualTo("secret-token");
        assertThat(created.credentialMasked()).isEqualTo("********");
        assertThat(created.toString()).doesNotContain("secret-token");
    }

    /**
     * 验证未通过自检的配置不能直接启用。
     */
    @Test
    void rejectsEnablingUntestedConfiguration() {
        when(repository.findById(41L)).thenReturn(java.util.Optional.of(record(
                "DISABLED",
                "UNTESTED")));

        assertThatThrownBy(() -> service.updateStatus(41L, "ENABLED"))
                .isInstanceOfSatisfying(HaozGptProblemException.class, exception ->
                        assertThat(exception.type())
                                .isEqualTo("external-service-test-required"));
    }

    /**
     * 验证已启用配置的运行字段变化后立即停用，不能继续解析运行凭证。
     */
    @Test
    void disablesEnabledConfigurationAfterRuntimeFieldsChange() {
        AtomicReference<ExternalServiceRecord> stored =
                new AtomicReference<>(record("ENABLED", "SUCCEEDED"));
        when(repository.findById(41L))
                .thenAnswer(invocation -> java.util.Optional.of(stored.get()));
        when(repository.update(any(), eq(true))).thenAnswer(invocation -> {
            ExternalServiceRecord updated = invocation.getArgument(0);
            stored.set(updated);
            return updated;
        });

        var updated = service.update(
                41L,
                new ExternalServiceConfigurationService.ExternalServiceCommand(
                        "文档解析",
                        "MINERU",
                        "GENERIC_HTTP",
                        "https://parser-v2.example.com",
                        null,
                        1,
                        Map.of(
                                "testPath", "/health",
                                "parsePath", "/parse"),
                        "ENABLED"));

        assertThat(updated.status()).isEqualTo("DISABLED");
        assertThat(updated.testStatus()).isEqualTo("UNTESTED");
        assertThatThrownBy(() -> service.resolveRuntime(41L, "MINERU"))
                .isInstanceOfSatisfying(HaozGptProblemException.class, exception ->
                        assertThat(exception.type())
                                .isEqualTo("external-service-unavailable"));
    }

    /**
     * 验证同类型已有启用配置时拒绝启用第二条。
     */
    @Test
    void rejectsEnablingSecondConfigurationOfSameType() {
        ExternalServiceRecord target = record(
                42L,
                "DISABLED",
                "SUCCEEDED");
        when(repository.findById(42L))
                .thenReturn(java.util.Optional.of(target));
        when(repository.findEnabled("MINERU"))
                .thenReturn(List.of(record(41L, "ENABLED", "SUCCEEDED")));
        when(repository.updateStatus(42L, "ENABLED"))
                .thenReturn(record(42L, "ENABLED", "SUCCEEDED"));

        assertThatThrownBy(() -> service.updateStatus(42L, "ENABLED"))
                .isInstanceOfSatisfying(HaozGptProblemException.class, exception ->
                        assertThat(exception.type())
                                .isEqualTo("external-service-conflict"));
        verify(repository).lockServiceType("MINERU");
    }

    /**
     * 验证历史脏数据出现多条同类型启用配置时运行时稳定报冲突。
     */
    @Test
    void rejectsRuntimeResolutionWhenMultipleConfigurationsAreEnabled() {
        when(repository.findById(41L)).thenReturn(java.util.Optional.of(record(
                41L,
                "ENABLED",
                "SUCCEEDED")));
        when(repository.findEnabled("MINERU")).thenReturn(List.of(
                record(41L, "ENABLED", "SUCCEEDED"),
                record(42L, "ENABLED", "SUCCEEDED")));

        assertThatThrownBy(() -> service.resolveRuntime(41L, "MINERU"))
                .isInstanceOfSatisfying(HaozGptProblemException.class, exception ->
                        assertThat(exception.type())
                                .isEqualTo("external-service-conflict"));
    }

    /**
     * 验证停用配置时返回知识和语音附件的影响数量。
     */
    @Test
    void returnsUsageImpactWhenDisablingConfiguration() {
        when(repository.findById(41L)).thenReturn(java.util.Optional.of(record(
                "ENABLED",
                "SUCCEEDED")));
        when(repository.updateStatus(41L, "DISABLED")).thenReturn(record(
                "DISABLED",
                "SUCCEEDED"));
        when(repository.findUsageImpact(41L)).thenReturn(new UsageImpact(2L, 3L, 4L));

        var result = service.updateStatus(41L, "DISABLED");

        assertThat(result.impact()).isEqualTo(new UsageImpact(2L, 3L, 4L));
        assertThat(result.configuration().status()).isEqualTo("DISABLED");
    }

    /**
     * 验证自检期间配置变化时丢弃旧结果并返回稳定冲突。
     */
    @Test
    void rejectsStaleTestResultWhenConfigurationChanges() {
        when(repository.findById(41L))
                .thenReturn(java.util.Optional.of(record(
                        "DISABLED",
                        "UNTESTED")));
        when(serviceTester.test(any()))
                .thenReturn(new GenericHttpExternalServiceTester.TestResult(
                        List.of("health"),
                        "1.0"));
        when(repository.updateTestResult(
                eq(41L),
                eq(NOW),
                eq("SUCCEEDED"),
                any(Instant.class),
                isNull())).thenReturn(java.util.Optional.empty());

        assertThatThrownBy(() -> service.test(41L))
                .isInstanceOfSatisfying(
                        HaozGptProblemException.class,
                        exception -> assertThat(exception.type())
                                .isEqualTo("external-service-conflict"));
    }

    /**
     * 验证外部 HTTP 自检不在数据库事务中执行。
     */
    @Test
    void doesNotHoldTransactionDuringExternalServiceTest()
            throws NoSuchMethodException {
        assertThat(ExternalServiceConfigurationService.class
                .getMethod("test", long.class)
                .isAnnotationPresent(Transactional.class))
                .isFalse();
    }

    /**
     * 创建固定外部服务记录。
     *
     * @param status 启停状态
     * @param testStatus 自检状态
     * @return 外部服务记录
     */
    private ExternalServiceRecord record(String status, String testStatus) {
        return record(41L, status, testStatus);
    }

    /**
     * 创建指定主键的固定外部服务记录。
     *
     * @param id 配置主键
     * @param status 启停状态
     * @param testStatus 自检状态
     * @return 外部服务记录
     */
    private ExternalServiceRecord record(
            long id,
            String status,
            String testStatus) {
        return new ExternalServiceRecord(
                id,
                "文档解析",
                "MINERU",
                "GENERIC_HTTP",
                "https://parser.example.com",
                credentialCipher.encrypt("secret-token"),
                1,
                """
                {"testPath":"/health","parsePath":"/parse"}
                """,
                status,
                testStatus,
                NOW,
                null,
                7L,
                NOW,
                NOW);
    }
}
