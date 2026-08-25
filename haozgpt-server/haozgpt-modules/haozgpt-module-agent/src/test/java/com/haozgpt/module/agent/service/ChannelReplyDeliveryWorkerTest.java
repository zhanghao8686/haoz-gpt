package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter;
import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter.ChannelDeliveryResult;
import com.haozgpt.module.agent.protocol.ChannelProtocolException;
import com.haozgpt.module.agent.protocol.ChannelProtocolRegistry;
import com.haozgpt.module.agent.repository.ChannelReplyDeliveryRepository;
import com.haozgpt.module.agent.repository.ChannelReplyDeliveryRepository.DeliveryTask;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import tools.jackson.databind.ObjectMapper;

class ChannelReplyDeliveryWorkerTest {

    private static final String MASTER_KEY =
            "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";

    @Mock
    private ChannelReplyDeliveryRepository repository;

    @Mock
    private ChannelProtocolRegistry protocolRegistry;

    @Mock
    private ChannelProtocolAdapter protocolAdapter;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private AesGcmCredentialCipher credentialCipher;
    private ChannelReplyDeliveryWorker worker;

    /**
     * 创建回复投递 Worker 和受控依赖。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        credentialCipher = AesGcmCredentialCipher.fromBase64(MASTER_KEY);
        worker = new ChannelReplyDeliveryWorker(
                repository,
                protocolRegistry,
                credentialCipher,
                new AgentRunSanitizer(objectMapper),
                objectMapper);
        when(protocolRegistry.require("DINGTALK")).thenReturn(protocolAdapter);
    }

    /**
     * 验证成功投递后使用当前租约进入成功终态。
     */
    @Test
    void marksClaimedReplyAsSucceeded() {
        DeliveryTask task = task();
        when(repository.claimNext(any(), any(), any()))
                .thenReturn(Optional.of(task));
        when(protocolAdapter.sendReply(any(), any(), eq("最终回答")))
                .thenReturn(new ChannelDeliveryResult(200));

        worker.processNext();

        verify(repository).succeed(eq(task), eq(200), any());
    }

    /**
     * 验证供应商失败只保存脱敏且有长度上限的错误摘要。
     */
    @Test
    void retriesWithSanitizedBoundedErrorSummary() {
        DeliveryTask task = task();
        when(repository.claimNext(any(), any(), any()))
                .thenReturn(Optional.of(task));
        when(protocolAdapter.sendReply(any(), any(), eq("最终回答")))
                .thenThrow(new ChannelProtocolException(
                        "channel-reply-unavailable",
                        "Authorization=Bearer secret-token " + "x".repeat(800),
                        null,
                        true));

        worker.processNext();

        ArgumentCaptor<String> summary = ArgumentCaptor.forClass(String.class);
        verify(repository).fail(
                eq(task),
                isNull(),
                summary.capture(),
                any(),
                any(),
                eq(true));
        assertThat(summary.getValue())
                .doesNotContain("secret-token")
                .hasSizeLessThanOrEqualTo(512);
    }

    /**
     * 创建已领取的钉钉回复任务。
     *
     * @return 回复任务
     */
    private DeliveryTask task() {
        return new DeliveryTask(
                5L,
                7L,
                44L,
                91L,
                81L,
                credentialCipher.encrypt(
                        "{\"sessionWebhook\":\"https://oapi.dingtalk.com/robot/send\"}"),
                1,
                "worker-a",
                "DINGTALK",
                1,
                "{\"allowedHosts\":[\"oapi.dingtalk.com\"]}",
                credentialCipher.encrypt(
                        "{\"signingSecret\":\"callback-secret\"}"),
                "ENABLED",
                "最终回答");
    }
}
