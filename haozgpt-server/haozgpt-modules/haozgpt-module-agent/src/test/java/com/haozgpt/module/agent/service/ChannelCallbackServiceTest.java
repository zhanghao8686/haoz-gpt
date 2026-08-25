package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter;
import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter.ChannelInboundMessage;
import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter.ChannelProtocolRequest;
import com.haozgpt.module.agent.protocol.ChannelProtocolRegistry;
import com.haozgpt.module.agent.repository.ChannelReplyDeliveryRepository;
import com.haozgpt.module.agent.repository.ChannelRepository;
import com.haozgpt.module.agent.repository.ChannelRepository.CallbackReservation;
import com.haozgpt.module.agent.repository.ChannelRepository.ChannelRecord;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import tools.jackson.databind.ObjectMapper;

class ChannelCallbackServiceTest {

    private static final String MASTER_KEY =
            "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";

    @Mock
    private ChannelRepository channelRepository;

    @Mock
    private ChannelAccessGateway channelAccessGateway;

    @Mock
    private ChannelReplyDeliveryRepository deliveryRepository;

    @Mock
    private ChannelProtocolRegistry protocolRegistry;

    @Mock
    private ChannelProtocolAdapter protocolAdapter;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private AesGcmCredentialCipher credentialCipher;
    private ChannelCallbackService service;

    /**
     * 创建官方回调服务和受控依赖。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        credentialCipher = AesGcmCredentialCipher.fromBase64(MASTER_KEY);
        service = new ChannelCallbackService(
                channelRepository,
                channelAccessGateway,
                deliveryRepository,
                protocolRegistry,
                credentialCipher,
                objectMapper);
        when(channelRepository.findByKey("ding-key"))
                .thenReturn(java.util.Optional.of(channel()));
        when(protocolRegistry.require("DINGTALK")).thenReturn(protocolAdapter);
    }

    /**
     * 验证合法消息先占用唯一事件，再启动后台运行并创建回复任务。
     */
    @Test
    void reservesCallbackBeforeStartingDetachedRun() {
        ChannelInboundMessage inbound = new ChannelInboundMessage(
                "event-1",
                "user-1",
                "conversation-1",
                "张三",
                "固定发薪日是几号？",
                "success",
                objectMapper.createObjectNode()
                        .put("sessionWebhook", "https://oapi.dingtalk.com/robot/send"));
        when(protocolAdapter.receive(any(), any())).thenReturn(inbound);
        when(channelRepository.reserveCallbackEvent(
                        eq(7L),
                        eq(3L),
                        eq("event-1"),
                        eq("request-1"),
                        any(),
                        any(),
                        eq(60),
                        eq(1000),
                        any()))
                .thenReturn(new CallbackReservation(true, false, null, null));
        when(channelAccessGateway.startOfficialCallbackRun(
                        eq("ding-key"),
                        eq("固定发薪日是几号？"),
                        eq("user-1"),
                        eq("张三"),
                        eq("conversation-1"),
                        eq("request-1"),
                        eq("127.0.0.1")))
                .thenReturn(new ChannelAccessGateway.OfficialCallbackRun(44L, 91L));

        var result = service.handleMessage(
                "ding-key",
                request(),
                "request-1",
                "127.0.0.1");

        assertThat(result.acknowledgment()).isEqualTo("success");
        assertThat(result.runId()).isEqualTo(91L);
        assertThat(result.duplicate()).isFalse();
        ArgumentCaptor<String> encryptedContext =
                ArgumentCaptor.forClass(String.class);
        verify(deliveryRepository).createWaiting(
                eq(7L),
                eq(44L),
                eq(91L),
                encryptedContext.capture());
        assertThat(credentialCipher.decrypt(encryptedContext.getValue()))
                .contains("sessionWebhook")
                .doesNotContain("event-1");
        verify(channelRepository).attachCallbackRun(
                "request-1",
                44L,
                91L,
                200);
    }

    /**
     * 验证重复外部事件直接返回既有运行且不重复启动 Agent。
     */
    @Test
    void returnsExistingRunForDuplicateCallback() {
        when(protocolAdapter.receive(any(), any())).thenReturn(
                new ChannelInboundMessage(
                        "event-1",
                        "user-1",
                        "conversation-1",
                        null,
                        "重复消息",
                        "success",
                        objectMapper.createObjectNode()));
        when(channelRepository.reserveCallbackEvent(
                        eq(7L),
                        eq(3L),
                        eq("event-1"),
                        eq("request-2"),
                        any(),
                        any(),
                        eq(60),
                        eq(1000),
                        any()))
                .thenReturn(new CallbackReservation(false, false, 91L, 200));

        var result = service.handleMessage(
                "ding-key",
                request(),
                "request-2",
                "127.0.0.1");

        assertThat(result.duplicate()).isTrue();
        assertThat(result.runId()).isEqualTo(91L);
        verify(channelAccessGateway, never()).startOfficialCallbackRun(
                any(), any(), any(), any(), any(), any(), any());
        verify(deliveryRepository, never()).createWaiting(
                anyLong(),
                anyLong(),
                anyLong(),
                any());
    }

    /**
     * 验证 GET 挑战交给渠道协议适配器处理。
     */
    @Test
    void delegatesChallengeVerificationToProtocolAdapter() {
        when(protocolAdapter.verifyChallenge(any(), any()))
                .thenReturn("challenge-ok");

        assertThat(service.verifyChallenge("ding-key", request()))
                .isEqualTo("challenge-ok");

        verify(protocolAdapter).verifyChallenge(any(), any());
    }

    /**
     * 创建协议请求。
     *
     * @return 协议请求
     */
    private ChannelProtocolRequest request() {
        return new ChannelProtocolRequest(
                Map.of("timestamp", String.valueOf(Instant.now().getEpochSecond())),
                Map.of("content-type", "application/json"),
                "{\"text\":{\"content\":\"固定发薪日是几号？\"}}",
                Instant.now());
    }

    /**
     * 创建启用的钉钉渠道。
     *
     * @return 渠道记录
     */
    private ChannelRecord channel() {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-20T08:00:00Z");
        return new ChannelRecord(
                7L,
                "ding-key",
                "钉钉咨询",
                "DINGTALK",
                3L,
                "CURRENT",
                null,
                2L,
                null,
                "ENABLED",
                "SIGNED_CALLBACK",
                "你好",
                "暂时无法回答",
                60,
                1000,
                "[]",
                "[]",
                1,
                "{\"allowedHosts\":[\"oapi.dingtalk.com\"]}",
                credentialCipher.encrypt("{\"signingSecret\":\"callback-secret\"}"),
                "UNTESTED",
                null,
                null,
                Set.of(),
                now,
                now);
    }
}
