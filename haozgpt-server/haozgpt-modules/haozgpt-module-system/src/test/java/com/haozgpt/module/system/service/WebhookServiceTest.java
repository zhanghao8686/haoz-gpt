package com.haozgpt.module.system.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.system.api.ArchiveReferenceGuardApi;
import com.haozgpt.module.system.repository.WebhookRepository;
import com.haozgpt.module.system.repository.WebhookRepository.WebhookDeliveryPageRecord;
import com.haozgpt.module.system.repository.WebhookRepository.WebhookDeliveryQuery;
import com.haozgpt.module.system.repository.WebhookRepository.WebhookDeliveryRecord;
import com.haozgpt.module.system.repository.WebhookRepository.WebhookSubscriptionPageRecord;
import com.haozgpt.module.system.repository.WebhookRepository.WebhookSubscriptionQuery;
import com.haozgpt.module.system.repository.WebhookRepository.WebhookSubscriptionRecord;
import com.haozgpt.module.system.service.WebhookService.WebhookCommand;
import com.haozgpt.operatelog.core.OperateLogRecorder;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import com.haozgpt.security.core.PublicHttpTargetPolicy;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

@ExtendWith(MockitoExtension.class)
class WebhookServiceTest {

    @Mock
    private WebhookRepository repository;

    @Mock
    private AesGcmCredentialCipher credentialCipher;

    @Mock
    private PublicHttpTargetPolicy targetPolicy;

    @Mock
    private OperateLogRecorder operateLogRecorder;

    @Mock
    private ArchiveReferenceGuardApi archiveReferenceGuardApi;

    private WebhookService service;

    /**
     * 创建 Webhook 服务测试对象。
     */
    @BeforeEach
    void setUp() {
        service = new WebhookService(
                repository,
                credentialCipher,
                targetPolicy,
                new ObjectMapper(),
                operateLogRecorder,
                archiveReferenceGuardApi);
    }

    /**
     * 验证订阅仍被冷存储投递引用时拒绝物理删除。
     */
    @Test
    void rejectsDeletingSubscriptionReferencedByArchive() {
        OffsetDateTime now =
                OffsetDateTime.of(2026, 8, 20, 8, 0, 0, 0, ZoneOffset.UTC);
        when(repository.findById(11L))
                .thenReturn(java.util.Optional.of(subscription(
                        11L,
                        "DISABLED",
                        now)));
        when(archiveReferenceGuardApi.hasExternalReferences(
                "WEBHOOK_SUBSCRIPTION",
                "11")).thenReturn(true);

        assertThatThrownBy(() -> service.delete(11L))
                .isInstanceOfSatisfying(
                        HaozGptProblemException.class,
                        exception -> assertThat(exception.type())
                                .isEqualTo("webhook-conflict"));

        verify(repository, never()).delete(11L);
    }

    /**
     * 验证创建订阅只返回一次签名密钥，数据库仅保存密文。
     */
    @Test
    void createsSubscriptionWithEncryptedSigningSecret() {
        OffsetDateTime now =
                OffsetDateTime.of(2026, 8, 20, 8, 0, 0, 0, ZoneOffset.UTC);
        when(repository.apiKeyIsActive(7L)).thenReturn(true);
        when(credentialCipher.encrypt(any())).thenReturn("encrypted-secret");
        when(repository.create(any())).thenAnswer(invocation -> {
            WebhookSubscriptionRecord source = invocation.getArgument(0);
            return source.withIdentity(11L, now, now);
        });

        var created = service.create(new WebhookCommand(
                7L,
                "订单通知",
                "https://hooks.example.com/haozgpt",
                Set.of("agent.run.completed"),
                Set.of("hooks.example.com"),
                "ENABLED"));

        assertThat(created.signingSecret()).startsWith("whsec_");
        assertThat(created.callbackUrl())
                .isEqualTo("https://hooks.example.com/haozgpt");
        ArgumentCaptor<WebhookSubscriptionRecord> captor =
                ArgumentCaptor.forClass(WebhookSubscriptionRecord.class);
        verify(repository).create(captor.capture());
        assertThat(captor.getValue().encryptedSigningSecret())
                .isEqualTo("encrypted-secret")
                .doesNotContain(created.signingSecret());
        verify(credentialCipher).encrypt(created.signingSecret());
        verify(targetPolicy).validate(
                java.net.URI.create("https://hooks.example.com/haozgpt"),
                Set.of("hooks.example.com"));
    }

    /**
     * 验证更新保留原签名密钥，只有启用订阅才能排入测试投递。
     */
    @Test
    void updatesSubscriptionAndQueuesTestDeliveryWhenEnabled() {
        OffsetDateTime now =
                OffsetDateTime.of(2026, 8, 20, 8, 0, 0, 0, ZoneOffset.UTC);
        WebhookSubscriptionRecord disabled = subscription(
                11L,
                "DISABLED",
                now);
        WebhookSubscriptionRecord enabled = subscription(
                11L,
                "ENABLED",
                now);
        when(repository.findById(11L)).thenReturn(
                java.util.Optional.of(disabled),
                java.util.Optional.of(disabled),
                java.util.Optional.of(enabled));
        when(repository.apiKeyIsActive(7L)).thenReturn(true);
        when(repository.update(any())).thenReturn(true);
        when(repository.createDelivery(
                        anyLong(),
                        any(),
                        any(),
                        any()))
                .thenAnswer(invocation -> new WebhookDeliveryRecord(
                        21L,
                        invocation.getArgument(0),
                        invocation.getArgument(1),
                        invocation.getArgument(2),
                        invocation.getArgument(3),
                        "PENDING",
                        0,
                        now,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        now,
                        now));

        assertThatThrownBy(() -> service.enqueueTest(11L))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessageContaining("启用");

        var updated = service.update(11L, new WebhookCommand(
                7L,
                "订单通知",
                "https://hooks.example.com/haozgpt",
                Set.of("agent.run.completed"),
                Set.of("hooks.example.com"),
                "ENABLED"));
        var delivery = service.enqueueTest(11L);

        assertThat(updated.status()).isEqualTo("ENABLED");
        assertThat(delivery.status()).isEqualTo("PENDING");
        ArgumentCaptor<WebhookSubscriptionRecord> captor =
                ArgumentCaptor.forClass(WebhookSubscriptionRecord.class);
        verify(repository).update(captor.capture());
        assertThat(captor.getValue().encryptedSigningSecret())
                .isEqualTo("encrypted-secret");
    }

    /**
     * 验证订阅和投递分页可筛选，失败任务可手工重试。
     */
    @Test
    void listsSubscriptionsAndRetriesFailedDeliveries() {
        OffsetDateTime now =
                OffsetDateTime.of(2026, 8, 20, 8, 0, 0, 0, ZoneOffset.UTC);
        WebhookSubscriptionRecord subscription = subscription(
                11L,
                "ENABLED",
                now);
        WebhookDeliveryRecord failed = delivery(
                21L,
                "FAILED",
                3,
                now);
        WebhookDeliveryRecord retried = delivery(
                21L,
                "PENDING",
                0,
                now);
        when(repository.findSubscriptionPage(
                        new WebhookSubscriptionQuery(
                                1,
                                20,
                                7L,
                                "ENABLED")))
                .thenReturn(new WebhookSubscriptionPageRecord(
                        java.util.List.of(subscription),
                        1L));
        when(repository.findDeliveryPage(
                        new WebhookDeliveryQuery(
                                1,
                                20,
                                7L,
                                11L,
                                "FAILED")))
                .thenReturn(new WebhookDeliveryPageRecord(
                        java.util.List.of(failed),
                        1L));
        when(repository.retryDelivery(21L))
                .thenReturn(java.util.Optional.of(retried));

        var subscriptionPage = service.list(
                1,
                20,
                7L,
                "ENABLED");
        var deliveryPage = service.listDeliveries(
                1,
                20,
                7L,
                11L,
                "FAILED");
        var retryResult = service.retryDelivery(21L);

        assertThat(subscriptionPage.items())
                .singleElement()
                .satisfies(item -> assertThat(item.id())
                        .isEqualTo(11L));
        assertThat(deliveryPage.items())
                .singleElement()
                .satisfies(item -> assertThat(item.status())
                        .isEqualTo("FAILED"));
        assertThat(retryResult.status()).isEqualTo("PENDING");
        assertThat(retryResult.attemptCount()).isZero();
    }

    /**
     * 创建服务测试使用的 Webhook 订阅。
     *
     * @param id 订阅主键
     * @param status 订阅状态
     * @param now 时间
     * @return Webhook 订阅
     */
    private WebhookSubscriptionRecord subscription(
            long id,
            String status,
            OffsetDateTime now) {
        return new WebhookSubscriptionRecord(
                id,
                7L,
                "订单通知",
                "https://hooks.example.com/haozgpt",
                "[\"agent.run.completed\"]",
                "encrypted-secret",
                "[\"hooks.example.com\"]",
                status,
                now,
                now);
    }

    /**
     * 创建服务测试使用的 Webhook 投递。
     *
     * @param id 投递主键
     * @param status 投递状态
     * @param attemptCount 尝试次数
     * @param now 时间
     * @return Webhook 投递
     */
    private WebhookDeliveryRecord delivery(
            long id,
            String status,
            int attemptCount,
            OffsetDateTime now) {
        return new WebhookDeliveryRecord(
                id,
                11L,
                "event-1",
                "agent.run.completed",
                "{\"runId\":31}",
                status,
                attemptCount,
                now,
                null,
                null,
                null,
                500,
                "webhook-http-status-500",
                null,
                now,
                now);
    }
}
