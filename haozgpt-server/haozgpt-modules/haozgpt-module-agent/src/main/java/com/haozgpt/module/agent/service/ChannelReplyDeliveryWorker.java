package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter.ChannelDeliveryResult;
import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter.ChannelProtocolContext;
import com.haozgpt.module.agent.protocol.ChannelProtocolException;
import com.haozgpt.module.agent.protocol.ChannelProtocolRegistry;
import com.haozgpt.module.agent.repository.ChannelReplyDeliveryRepository;
import com.haozgpt.module.agent.repository.ChannelReplyDeliveryRepository.DeliveryTask;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.time.Instant;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class ChannelReplyDeliveryWorker {

    private static final Duration LEASE_DURATION = Duration.ofMinutes(1);
    private static final Duration RETRY_DELAY = Duration.ofSeconds(5);
    private static final int MAX_ERROR_CHARACTERS = 512;

    private final ChannelReplyDeliveryRepository repository;
    private final ChannelProtocolRegistry protocolRegistry;
    private final AesGcmCredentialCipher credentialCipher;
    private final AgentRunSanitizer sanitizer;
    private final ObjectMapper objectMapper;
    private final String workerId =
            ManagementFactory.getRuntimeMXBean().getName();

    /**
     * 创建官方回复投递 Worker。
     *
     * @param repository 回复任务仓储
     * @param protocolRegistry 协议适配器注册表
     * @param credentialCipher 凭证加密器
     * @param sanitizer 错误脱敏器
     * @param objectMapper JSON 编解码器
     */
    public ChannelReplyDeliveryWorker(
            ChannelReplyDeliveryRepository repository,
            ChannelProtocolRegistry protocolRegistry,
            AesGcmCredentialCipher credentialCipher,
            AgentRunSanitizer sanitizer,
            ObjectMapper objectMapper) {
        this.repository = repository;
        this.protocolRegistry = protocolRegistry;
        this.credentialCipher = credentialCipher;
        this.sanitizer = sanitizer;
        this.objectMapper = objectMapper;
    }

    /**
     * 定时领取并投递一条官方渠道回复。
     */
    @Scheduled(
            fixedDelayString = "${haozgpt.channel-reply.poll-interval:1000}",
            initialDelayString = "${haozgpt.channel-reply.initial-delay:5000}")
    public void processNext() {
        repository.claimNext(workerId, Instant.now(), LEASE_DURATION)
                .ifPresent(this::deliver);
    }

    /**
     * 使用任务快照中的渠道配置投递最终回答。
     *
     * @param task 已领取任务
     */
    private void deliver(DeliveryTask task) {
        try {
            if (!"ENABLED".equals(task.channelStatus())) {
                throw new ChannelProtocolException(
                        "channel-unavailable",
                        "官方渠道已停用",
                        null,
                        false);
            }
            ChannelDeliveryResult result = protocolRegistry
                    .require(task.channelType())
                    .sendReply(
                            protocolContext(task),
                            readEncryptedJson(
                                    task.encryptedDeliveryContext(),
                                    "官方渠道回复路由无法读取"),
                            task.content());
            repository.succeed(task, result.httpStatus(), Instant.now());
        } catch (ChannelProtocolException exception) {
            repository.fail(
                    task,
                    exception.httpStatus(),
                    errorSummary(
                            exception.errorType(),
                            exception.getMessage()),
                    Instant.now(),
                    RETRY_DELAY,
                    exception.retryable());
        } catch (RuntimeException exception) {
            repository.fail(
                    task,
                    null,
                    "channel-reply-processing-failed: 官方渠道回复处理失败",
                    Instant.now(),
                    RETRY_DELAY,
                    false);
        }
    }

    /**
     * 解密渠道密钥并组装协议上下文。
     *
     * @param task 已领取任务
     * @return 协议上下文
     */
    private ChannelProtocolContext protocolContext(DeliveryTask task) {
        try {
            JsonNode config = objectMapper.readTree(task.configJson());
            return new ChannelProtocolContext(
                    task.configSchemaVersion(),
                    config,
                    credentialCipher.decrypt(task.encryptedSecret()));
        } catch (JacksonException | IllegalStateException exception) {
            throw new ChannelProtocolException(
                    "channel-protocol-config-invalid",
                    "官方渠道配置或密钥无法读取",
                    null,
                    false);
        }
    }

    /**
     * 解密并读取一份 JSON。
     *
     * @param encryptedValue 加密文本
     * @param errorMessage 失败说明
     * @return JSON 值
     */
    private JsonNode readEncryptedJson(
            String encryptedValue,
            String errorMessage) {
        try {
            return objectMapper.readTree(
                    credentialCipher.decrypt(encryptedValue));
        } catch (JacksonException | IllegalStateException exception) {
            throw new ChannelProtocolException(
                    "channel-delivery-context-invalid",
                    errorMessage,
                    null,
                    false);
        }
    }

    /**
     * 创建脱敏且有长度上限的错误摘要。
     *
     * @param errorType 稳定错误类型
     * @param message 错误说明
     * @return 安全错误摘要
     */
    private String errorSummary(String errorType, String message) {
        String sanitized = sanitizer.sanitizeText(
                errorType + ": " + (message == null ? "回复失败" : message));
        return sanitized.length() <= MAX_ERROR_CHARACTERS
                ? sanitized
                : sanitized.substring(0, MAX_ERROR_CHARACTERS);
    }
}
