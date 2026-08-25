package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.agent.repository.ChannelRepository;
import com.haozgpt.module.agent.repository.ChannelRepository.ChannelRecord;
import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter;
import com.haozgpt.module.agent.protocol.ChannelProtocolAdapter.ChannelProtocolContext;
import com.haozgpt.module.agent.protocol.ChannelProtocolRegistry;
import com.haozgpt.module.agent.service.ChannelService.ChannelCommand;
import com.haozgpt.module.agent.service.PublicationService.PublishedExecution;
import com.haozgpt.operatelog.core.OperateLogRecorder;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

class ChannelServiceTest {

    private static final String MASTER_KEY =
            "MDEyMzQ1Njc4OUFCQ0RFRjAxMjM0NTY3ODlBQkNERUY=";

    @Mock
    private ChannelRepository repository;

    @Mock
    private AgentDraftService agentDraftService;

    @Mock
    private PublicationService publicationService;

    @Mock
    private OperateLogRecorder operateLogRecorder;

    @Mock
    private ChannelProtocolRegistry protocolRegistry;

    @Mock
    private ChannelProtocolAdapter protocolAdapter;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ChannelService service;

    /**
     * 创建渠道服务和受控依赖。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new ChannelService(
                repository,
                agentDraftService,
                publicationService,
                AesGcmCredentialCipher.fromBase64(MASTER_KEY),
                protocolRegistry,
                operateLogRecorder,
                objectMapper);
    }

    /**
     * 验证固定发布版本和知识库子集均受发布快照约束。
     */
    @Test
    void validatesPinnedPublicationAndKnowledgeSubset() {
        AgentExecutionSnapshot snapshot = snapshot(Set.of(11L, 12L));
        when(publicationService.resolvePublishedRun(3L, 2L))
                .thenReturn(new PublishedExecution(2L, snapshot));
        when(repository.findPublicationVersion(19L, 3L))
                .thenReturn(java.util.Optional.of(
                        new ChannelRepository.PublicationReference(
                                19L, 3L, 2L, "SUPERSEDED")));
        when(repository.create(any())).thenAnswer(invocation -> {
            ChannelRecord command = invocation.getArgument(0);
            return channel(
                    7L,
                    command.channelKey(),
                    command.publicationId(),
                    command.publicationVersion(),
                    command.knowledgeBaseIds());
        });

        var created = service.create(command(
                "PINNED",
                19L,
                Set.of(12L),
                null));

        assertThat(created.publicationVersion()).isEqualTo(2L);
        assertThat(created.knowledgeBaseIds()).containsExactly(12L);
        verify(repository).replaceKnowledgeBaseIds(7L, Set.of(12L));

        assertThatThrownBy(() -> service.create(command(
                        "PINNED",
                        19L,
                        Set.of(13L),
                        null)))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("channel-knowledge-scope-invalid"));
    }

    /**
     * 验证渠道密钥只以密文交给仓储，响应只返回是否已配置。
     */
    @Test
    void encryptsChannelSecretWithoutReturningPlaintext() {
        when(publicationService.resolvePublishedRun(3L))
                .thenReturn(new PublishedExecution(1L, snapshot(Set.of())));
        when(repository.create(any())).thenAnswer(invocation -> {
            ChannelRecord command = invocation.getArgument(0);
            assertThat(command.encryptedSecret())
                    .isNotBlank()
                    .doesNotContain("callback-secret");
            return channel(
                    7L,
                    command.channelKey(),
                    null,
                    1L,
                    Set.of());
        });

        var created = service.create(command(
                "CURRENT",
                null,
                Set.of(),
                "callback-secret"));

        assertThat(created.secretConfigured()).isTrue();
        assertThat(created.toString()).doesNotContain("callback-secret");
    }

    /**
     * 验证当前发布模式不存在在线版本时不会写入渠道。
     */
    @Test
    void rejectsCurrentModeWithoutPublication() {
        when(publicationService.resolvePublishedRun(3L))
                .thenThrow(new HaozGptProblemException(
                        org.springframework.http.HttpStatus.NOT_FOUND,
                        "publication-not-found",
                        "Agent 尚未发布",
                        "该 Agent 当前没有可用的发布版本"));

        assertThatThrownBy(() -> service.create(command(
                        "CURRENT",
                        null,
                        Set.of(),
                        null)))
                .isInstanceOf(HaozGptProblemException.class);

        verify(repository, never()).create(any());
    }

    /**
     * 验证官方渠道保存前使用运行时协议适配器校验解密配置。
     */
    @Test
    void validatesOfficialProtocolConfigurationBeforeSaving() {
        when(publicationService.resolvePublishedRun(3L))
                .thenReturn(new PublishedExecution(1L, snapshot(Set.of())));
        when(protocolRegistry.require("DINGTALK")).thenReturn(protocolAdapter);
        when(repository.create(any())).thenAnswer(invocation -> {
            ChannelRecord command = invocation.getArgument(0);
            return channel(
                    7L,
                    command.channelKey(),
                    null,
                    1L,
                    Set.of());
        });
        var config = objectMapper.createObjectNode();
        config.putArray("allowedHosts").add("oapi.dingtalk.com");

        service.create(new ChannelCommand(
                "钉钉咨询",
                "DINGTALK",
                3L,
                "CURRENT",
                null,
                true,
                "SIGNED_CALLBACK",
                "你好",
                "暂时无法回答",
                60,
                1000,
                List.of(),
                List.of(),
                1,
                config,
                "{\"signingSecret\":\"callback-secret\"}",
                Set.of()));

        ArgumentCaptor<ChannelProtocolContext> context =
                ArgumentCaptor.forClass(ChannelProtocolContext.class);
        verify(protocolAdapter).validateConfiguration(context.capture());
        assertThat(context.getValue().secret()).contains("callback-secret");
    }

    /**
     * 创建渠道命令。
     *
     * @param publicationMode 发布模式
     * @param publicationId 固定发布主键
     * @param knowledgeBaseIds 知识库子集
     * @param secret 渠道密钥
     * @return 渠道命令
     */
    private ChannelCommand command(
            String publicationMode,
            Long publicationId,
            Set<Long> knowledgeBaseIds,
            String secret) {
        return new ChannelCommand(
                "官网咨询",
                "WEB",
                3L,
                publicationMode,
                publicationId,
                true,
                "ANONYMOUS",
                "你好",
                "暂时无法回答",
                60,
                1000,
                List.of("127.0.0.1/32"),
                List.of("example.com"),
                1,
                objectMapper.createObjectNode(),
                secret,
                knowledgeBaseIds);
    }

    /**
     * 创建渠道仓储记录。
     *
     * @param id 渠道主键
     * @param channelKey 渠道标识
     * @param publicationId 固定发布主键
     * @param publicationVersion 发布版本
     * @param knowledgeBaseIds 知识库子集
     * @return 渠道记录
     */
    private ChannelRecord channel(
            long id,
            String channelKey,
            Long publicationId,
            Long publicationVersion,
            Set<Long> knowledgeBaseIds) {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-20T08:00:00Z");
        return new ChannelRecord(
                id,
                channelKey,
                "官网咨询",
                "WEB",
                3L,
                "CURRENT",
                publicationId,
                publicationVersion,
                publicationId == null ? null : "SUPERSEDED",
                "ENABLED",
                "ANONYMOUS",
                "你好",
                "暂时无法回答",
                60,
                1000,
                "[\"127.0.0.1/32\"]",
                "[\"example.com\"]",
                1,
                "{}",
                "v1:encrypted",
                "UNTESTED",
                null,
                null,
                knowledgeBaseIds,
                now,
                now);
    }

    /**
     * 创建只包含授权知识库的发布快照。
     *
     * @param knowledgeBaseIds 授权知识库
     * @return 发布快照
     */
    private AgentExecutionSnapshot snapshot(Set<Long> knowledgeBaseIds) {
        return new AgentExecutionSnapshot(
                3L,
                "客服助手",
                null,
                7L,
                "回答问题",
                1L,
                1,
                objectMapper.readTree(
                        """
                        {
                          "schemaVersion":1,
                          "nodes":[
                            {"id":"start","type":"START","config":{}},
                            {"id":"end","type":"END","config":{}}
                          ],
                          "edges":[
                            {"id":"e1","sourceNodeId":"start","targetNodeId":"end"}
                          ]
                        }
                        """),
                "",
                knowledgeBaseIds,
                Set.of());
    }
}
