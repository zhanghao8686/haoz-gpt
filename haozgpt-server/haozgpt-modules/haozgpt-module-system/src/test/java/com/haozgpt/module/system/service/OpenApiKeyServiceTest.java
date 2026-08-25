package com.haozgpt.module.system.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiScope;
import com.haozgpt.module.system.repository.OpenApiKeyRepository;
import com.haozgpt.module.system.repository.OpenApiKeyRepository.ApiKeyPageRecord;
import com.haozgpt.module.system.repository.OpenApiKeyRepository.ApiKeyRecord;
import com.haozgpt.module.system.service.OpenApiKeyService.ApiKeyCommand;
import com.haozgpt.operatelog.core.OperateLogRecorder;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

@ExtendWith(MockitoExtension.class)
class OpenApiKeyServiceTest {

    @Mock
    private OpenApiKeyRepository repository;

    @Mock
    private CurrentAdministratorApi currentAdministratorApi;

    @Mock
    private OperateLogRecorder operateLogRecorder;

    private OpenApiKeyService service;

    /**
     * 创建平台 Key 服务测试对象。
     */
    @BeforeEach
    void setUp() {
        service = new OpenApiKeyService(
                repository,
                currentAdministratorApi,
                new ObjectMapper(),
                operateLogRecorder);
        lenient().when(currentAdministratorApi.currentAdministratorId())
                .thenReturn(9L);
    }

    /**
     * 验证创建只在本次结果返回明文，持久化记录只包含摘要。
     */
    @Test
    void returnsPlaintextOnlyWhenCreatingKey() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        when(repository.create(any())).thenAnswer(invocation -> {
            ApiKeyRecord source = invocation.getArgument(0);
            return source.withIdentity(7L, now, now);
        });

        var created = service.create(command("ACTIVE"));

        assertThat(created.apiKey()).startsWith("hzg_");
        assertThat(created.prefix()).isEqualTo(created.apiKey().substring(0, 12));
        ArgumentCaptor<ApiKeyRecord> captor = ArgumentCaptor.forClass(ApiKeyRecord.class);
        verify(repository).create(captor.capture());
        assertThat(captor.getValue().keyDigest()).hasSize(64);
        assertThat(captor.getValue().keyDigest()).doesNotContain(created.apiKey());

        when(repository.findPage(any())).thenReturn(
                new ApiKeyPageRecord(List.of(captor.getValue().withIdentity(7L, now, now)), 1L));
        var page = service.list(1, 20, null, null);

        assertThat(page.items()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(7L);
            assertThat(item.prefix()).isEqualTo(created.prefix());
        });
    }

    /**
     * 验证停用、重置和撤销均通过稳定状态迁移完成。
     */
    @Test
    void managesDisableResetAndRevocation() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        ApiKeyRecord active = record(7L, "ACTIVE", now);
        ApiKeyRecord disabled = record(7L, "DISABLED", now);
        when(repository.findById(7L)).thenReturn(
                java.util.Optional.of(active),
                java.util.Optional.of(disabled),
                java.util.Optional.of(disabled));
        when(repository.update(any())).thenReturn(true);
        when(repository.replaceDigest(any(Long.class), any(), any())).thenReturn(true);
        when(repository.revoke(7L)).thenReturn(true);

        assertThat(service.update(7L, command("DISABLED")).status()).isEqualTo("DISABLED");
        assertThat(service.reset(7L).apiKey()).startsWith("hzg_");
        service.revoke(7L);

        verify(repository).revoke(7L);
    }

    /**
     * 验证固定 Scope、资源主键和白名单在写库前完成校验。
     */
    @Test
    void rejectsInvalidAuthorizationConfigurationBeforePersistence() {
        ApiKeyCommand invalid = new ApiKeyCommand(
                "外部系统",
                Set.of(),
                Set.of(0L),
                Set.of(),
                0,
                null,
                List.of("example.com"),
                null,
                "ACTIVE");

        assertThatThrownBy(() -> service.create(invalid))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(exception -> assertThat(
                                ((HaozGptProblemException) exception).status().value())
                        .isEqualTo(400));
    }

    /**
     * 创建有效平台 Key 命令。
     *
     * @param status Key 状态
     * @return Key 命令
     */
    private ApiKeyCommand command(String status) {
        return new ApiKeyCommand(
                "外部系统",
                Set.of(OpenApiScope.AGENT_CHAT, OpenApiScope.KNOWLEDGE_READ),
                Set.of(3L),
                Set.of(5L),
                60,
                1000,
                List.of("127.0.0.1/32"),
                OffsetDateTime.now(ZoneOffset.UTC).plusDays(30),
                status);
    }

    /**
     * 创建服务测试使用的平台 Key 记录。
     *
     * @param id Key 主键
     * @param status Key 状态
     * @param now 当前时间
     * @return Key 记录
     */
    private ApiKeyRecord record(long id, String status, OffsetDateTime now) {
        return new ApiKeyRecord(
                id,
                "外部系统",
                "hzg_12345678",
                "0".repeat(64),
                "[\"AGENT_CHAT\"]",
                "{\"agentIds\":[3]}",
                60,
                1000,
                "[\"127.0.0.1/32\"]",
                status,
                now.plusDays(30),
                null,
                null,
                9L,
                now,
                now,
                null);
    }
}
