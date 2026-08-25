package com.haozgpt.module.system.service;

import com.haozgpt.module.system.repository.WebhookRepository;
import com.haozgpt.module.system.repository.WebhookRepository.WebhookDeliveryTask;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import com.haozgpt.security.core.PublicHttpTargetPolicy;
import com.haozgpt.security.core.PublicHttpTargetPolicy.TargetRejectedException;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(
        name = "haozgpt.webhook.worker-enabled",
        havingValue = "true")
public class WebhookDeliveryWorker {

    private static final Duration LEASE_DURATION =
            Duration.ofMinutes(1);
    private static final Duration RETRY_DELAY =
            Duration.ofSeconds(5);
    private static final Duration REQUEST_TIMEOUT =
            Duration.ofSeconds(10);
    private static final TypeReference<Set<String>> STRING_SET_TYPE =
            new TypeReference<>() {
            };

    private final WebhookRepository repository;
    private final AesGcmCredentialCipher credentialCipher;
    private final PublicHttpTargetPolicy targetPolicy;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Clock clock;
    private final String workerId;

    /**
     * 创建使用 JDK HTTP 客户端的 Webhook Worker。
     *
     * @param repository Webhook 仓储
     * @param credentialCipher 凭证加密器
     * @param targetPolicy 公网目标策略
     * @param objectMapper JSON 编解码器
     */
    @Autowired
    public WebhookDeliveryWorker(
            WebhookRepository repository,
            AesGcmCredentialCipher credentialCipher,
            PublicHttpTargetPolicy targetPolicy,
            ObjectMapper objectMapper) {
        this(
                repository,
                credentialCipher,
                targetPolicy,
                objectMapper,
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(5))
                        .followRedirects(
                                HttpClient.Redirect.NEVER)
                        .build(),
                Clock.systemUTC(),
                ManagementFactory.getRuntimeMXBean().getName());
    }

    /**
     * 创建可注入时钟和 HTTP 客户端的 Webhook Worker。
     *
     * @param repository Webhook 仓储
     * @param credentialCipher 凭证加密器
     * @param targetPolicy 公网目标策略
     * @param objectMapper JSON 编解码器
     * @param httpClient HTTP 客户端
     * @param clock 时钟
     * @param workerId 工作线程标识
     */
    WebhookDeliveryWorker(
            WebhookRepository repository,
            AesGcmCredentialCipher credentialCipher,
            PublicHttpTargetPolicy targetPolicy,
            ObjectMapper objectMapper,
            HttpClient httpClient,
            Clock clock,
            String workerId) {
        this.repository = repository;
        this.credentialCipher = credentialCipher;
        this.targetPolicy = targetPolicy;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.clock = clock;
        this.workerId = workerId;
    }

    /**
     * 定时领取并投递一条 Webhook 任务。
     */
    @Scheduled(
            fixedDelayString =
                    "${haozgpt.webhook.poll-interval:1000}",
            initialDelayString =
                    "${haozgpt.webhook.initial-delay:5000}")
    public void processNext() {
        Instant now = clock.instant();
        repository.claimNext(workerId, now, LEASE_DURATION)
                .ifPresent(task -> deliver(task, now));
    }

    /**
     * 校验目标、签名并发送已领取任务。
     *
     * @param task 已领取任务
     * @param now 当前时间
     */
    private void deliver(
            WebhookDeliveryTask task,
            Instant now) {
        try {
            if (!"ENABLED".equals(task.subscriptionStatus())) {
                fail(
                        task,
                        null,
                        "webhook-subscription-disabled",
                        now,
                        false);
                return;
            }
            URI callbackUri = URI.create(task.callbackUrl());
            Set<String> allowedHosts = readAllowedHosts(
                    task.allowedHostsJson());
            targetPolicy.validate(callbackUri, allowedHosts);
            String signingSecret = credentialCipher.decrypt(
                    task.encryptedSigningSecret());
            String timestamp = Long.toString(now.getEpochSecond());
            HttpRequest request = HttpRequest.newBuilder(callbackUri)
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .header(
                            "X-HaozGPT-Delivery",
                            Long.toString(task.id()))
                    .header(
                            "X-HaozGPT-Event",
                            task.eventType())
                    .header("X-HaozGPT-Timestamp", timestamp)
                    .header(
                            "X-HaozGPT-Signature",
                            "v1=" + signature(
                                    signingSecret,
                                    timestamp,
                                    task.payloadSummaryJson()))
                    .POST(HttpRequest.BodyPublishers.ofString(
                            task.payloadSummaryJson(),
                            StandardCharsets.UTF_8))
                    .build();
            HttpResponse<Void> response = httpClient.send(
                    request,
                    HttpResponse.BodyHandlers.discarding());
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                repository.succeed(task, status, now);
                return;
            }
            fail(
                    task,
                    status,
                    "webhook-http-status-" + status,
                    now,
                    status == 408
                            || status == 429
                            || status >= 500);
        } catch (TargetRejectedException exception) {
            fail(
                    task,
                    null,
                    "webhook-target-rejected",
                    now,
                    false);
        } catch (JacksonException
                | IllegalArgumentException
                | IllegalStateException exception) {
            fail(
                    task,
                    null,
                    "webhook-config-invalid",
                    now,
                    false);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            fail(
                    task,
                    null,
                    "webhook-delivery-interrupted",
                    now,
                    true);
        } catch (IOException exception) {
            fail(
                    task,
                    null,
                    "webhook-delivery-failed",
                    now,
                    true);
        }
    }

    /**
     * 读取订阅允许主机列表。
     *
     * @param allowedHostsJson 主机 JSON
     * @return 允许主机
     * @throws JacksonException JSON 无法读取
     */
    private Set<String> readAllowedHosts(String allowedHostsJson)
            throws JacksonException {
        return Set.copyOf(objectMapper.readValue(
                allowedHostsJson,
                STRING_SET_TYPE));
    }

    /**
     * 计算 Webhook 请求的 HMAC-SHA256 签名。
     *
     * @param signingSecret 签名密钥
     * @param timestamp 秒级时间戳
     * @param payload JSON 负载
     * @return 十六进制签名
     */
    private String signature(
            String signingSecret,
            String timestamp,
            String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(
                    signingSecret.getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(
                    (timestamp + "." + payload)
                            .getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException(
                    "Webhook 签名初始化失败",
                    exception);
        }
    }

    /**
     * 保存脱敏失败结果和重试计划。
     *
     * @param task 已领取任务
     * @param httpStatus 可选 HTTP 状态
     * @param errorSummary 稳定错误摘要
     * @param failedAt 失败时间
     * @param retryable 是否允许重试
     */
    private void fail(
            WebhookDeliveryTask task,
            Integer httpStatus,
            String errorSummary,
            Instant failedAt,
            boolean retryable) {
        repository.fail(
                task,
                httpStatus,
                errorSummary,
                failedAt,
                RETRY_DELAY,
                retryable);
    }
}
