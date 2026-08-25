package com.haozgpt.module.system.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.system.repository.WebhookRepository;
import com.haozgpt.module.system.repository.WebhookRepository.WebhookDeliveryTask;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import com.haozgpt.security.core.PublicHttpTargetPolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

class WebhookDeliveryWorkerTest {

    /**
     * 验证 Worker 使用租约任务、SSRF 校验和 HMAC 签名完成投递。
     */
    @Test
    @SuppressWarnings("unchecked")
    void signsAndDeliversClaimedWebhook() throws Exception {
        Instant now = Instant.parse("2026-08-20T08:00:00Z");
        WebhookRepository repository = mock(WebhookRepository.class);
        AesGcmCredentialCipher credentialCipher =
                mock(AesGcmCredentialCipher.class);
        PublicHttpTargetPolicy targetPolicy =
                mock(PublicHttpTargetPolicy.class);
        HttpClient httpClient = mock(HttpClient.class);
        WebhookDeliveryTask task = new WebhookDeliveryTask(
                21L,
                11L,
                "event-1",
                "agent.run.completed",
                "{\"runId\":31,\"authorization\":\"***\"}",
                1,
                "worker-1",
                "https://hooks.example.com/haozgpt",
                "encrypted-secret",
                "[\"hooks.example.com\"]",
                "ENABLED");
        when(repository.claimNext(
                        anyString(),
                        eq(now),
                        eq(Duration.ofMinutes(1))))
                .thenReturn(Optional.of(task));
        when(credentialCipher.decrypt("encrypted-secret"))
                .thenReturn("whsec_test-secret");
        HttpResponse<Void> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(204);
        when(httpClient.send(
                        any(HttpRequest.class),
                        any(HttpResponse.BodyHandler.class)))
                .thenReturn(response);
        WebhookDeliveryWorker worker = new WebhookDeliveryWorker(
                repository,
                credentialCipher,
                targetPolicy,
                new ObjectMapper(),
                httpClient,
                Clock.fixed(now, ZoneOffset.UTC),
                "worker-1");

        worker.processNext();

        ArgumentCaptor<HttpRequest> requestCaptor =
                ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(
                requestCaptor.capture(),
                any(HttpResponse.BodyHandler.class));
        HttpRequest request = requestCaptor.getValue();
        assertThat(request.uri())
                .isEqualTo(URI.create(
                        "https://hooks.example.com/haozgpt"));
        assertThat(request.headers().firstValue("X-HaozGPT-Event"))
                .contains("agent.run.completed");
        assertThat(request.headers().firstValue(
                        "X-HaozGPT-Signature"))
                .contains(
                        "v1=b2061d0d44d76549cecf68fbedf3fd64"
                                + "a5cdfd1654e7eb1118de835526e17f83");
        assertThat(request.headers().map())
                .doesNotContainKeys("Authorization", "Cookie");
        verify(targetPolicy).validate(
                URI.create("https://hooks.example.com/haozgpt"),
                Set.of("hooks.example.com"));
        verify(repository).succeed(task, 204, now);
    }
}
