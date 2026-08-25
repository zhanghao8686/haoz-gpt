package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doThrow;

import com.haozgpt.module.agent.repository.AgentRunRepository;
import com.haozgpt.module.agent.repository.ChannelReplyDeliveryRepository;
import com.haozgpt.module.agent.repository.entity.AgentMessageEntity;
import com.haozgpt.module.agent.repository.mapper.AgentConversationMapper;
import com.haozgpt.module.agent.repository.mapper.AgentMessageMapper;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import tools.jackson.databind.ObjectMapper;

class AgentRunCompletionServiceTest {

    @Mock
    private AgentRunRepository runRepository;

    @Mock
    private AgentConversationMapper conversationMapper;

    @Mock
    private AgentMessageMapper messageMapper;

    @Mock
    private ChannelReplyDeliveryRepository deliveryRepository;

    @Mock
    private SpeechMessageAttachmentService speechMessageAttachmentService;

    private AgentRunCompletionService service;

    /**
     * 创建运行终结服务和受控依赖。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new AgentRunCompletionService(
                runRepository,
                conversationMapper,
                messageMapper,
                deliveryRepository,
                speechMessageAttachmentService,
                new ObjectMapper());
    }

    /**
     * 验证助手消息落库后在同一终结流程激活官方回复任务。
     */
    @Test
    void activatesChannelReplyAfterAssistantMessageIsPersisted() {
        when(runRepository.completeRun(9L, "回答", 320L)).thenReturn(true);
        doAnswer(invocation -> {
            AgentMessageEntity message = invocation.getArgument(0);
            message.setId(81L);
            return 1;
        }).when(messageMapper).insert(any(AgentMessageEntity.class));

        assertThat(service.completeRun(
                        9L,
                        44L,
                        "回答",
                        320L,
                        List.of()))
                .isTrue();

        verify(deliveryRepository).activate(9L, 81L);
    }

    /**
     * 验证 TTS 失败不会回滚已经保存的文本回答。
     */
    @Test
    void keepsTextAnswerWhenSpeechSynthesisFails() {
        when(runRepository.completeRun(9L, "回答", 320L)).thenReturn(true);
        when(conversationMapper.selectById(44L))
                .thenReturn(conversation("PORTAL"));
        doAnswer(invocation -> {
            AgentMessageEntity message = invocation.getArgument(0);
            message.setId(81L);
            return 1;
        }).when(messageMapper).insert(any(AgentMessageEntity.class));
        doThrow(new IllegalStateException("语音合成失败"))
                .when(speechMessageAttachmentService)
                .createAssistantAudio(81L, "回答");

        assertThat(service.completeRun(
                        9L,
                        44L,
                        "回答",
                        320L,
                        List.of()))
                .isTrue();

        verify(messageMapper).insert(any(AgentMessageEntity.class));
        verify(deliveryRepository).activate(9L, 81L);
    }

    /**
     * 验证非门户会话完成回答时不触发语音合成和附件写入。
     */
    @Test
    void skipsSpeechSynthesisForNonPortalConversation() {
        when(runRepository.completeRun(9L, "回答", 320L)).thenReturn(true);
        when(conversationMapper.selectById(44L))
                .thenReturn(conversation("DEBUG"));
        doAnswer(invocation -> {
            AgentMessageEntity message = invocation.getArgument(0);
            message.setId(81L);
            return 1;
        }).when(messageMapper).insert(any(AgentMessageEntity.class));

        assertThat(service.completeRun(
                        9L,
                        44L,
                        "回答",
                        320L,
                        List.of()))
                .isTrue();

        verify(speechMessageAttachmentService, never())
                .createAssistantAudio(any(Long.class), any());
    }

    /**
     * 创建指定场景的会话实体。
     *
     * @param conversationScope 会话场景
     * @return 会话实体
     */
    private com.haozgpt.module.agent.repository.entity.AgentConversationEntity conversation(
            String conversationScope) {
        var conversation =
                new com.haozgpt.module.agent.repository.entity.AgentConversationEntity();
        conversation.setConversationScope(conversationScope);
        return conversation;
    }
}
