package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.ai.core.model.ChatResult;
import com.haozgpt.module.agent.repository.CustomerServiceRepository;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.ConversationState;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.CustomerMessage;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.RecommendationContext;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.ServiceRecordCommand;
import com.haozgpt.module.system.api.CurrentAdministratorApi;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import tools.jackson.databind.ObjectMapper;

class CustomerServiceServiceTest {

    @Mock
    private CustomerServiceRepository repository;

    @Mock
    private CurrentAdministratorApi currentAdministratorApi;

    @Mock
    private AgentModelInvoker modelInvoker;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private CustomerServiceService service;

    /**
     * 创建人工客服服务和受控依赖。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new CustomerServiceService(
                repository,
                currentAdministratorApi,
                modelInvoker,
                new AgentRunSanitizer(objectMapper),
                objectMapper);
    }

    /**
     * 验证人工客服意图把机器人会话转为等待状态并追加转接记录。
     */
    @Test
    void transfersBotConversationToWaitingHuman() {
        when(repository.lockConversation(31L))
                .thenReturn(Optional.of(state("BOT", null)));

        service.requestTransfer(31L, "HUMAN");

        verify(repository).updateState(31L, "WAITING_HUMAN", null);
        ArgumentCaptor<ServiceRecordCommand> recordCaptor =
                ArgumentCaptor.forClass(ServiceRecordCommand.class);
        verify(repository).appendRecord(recordCaptor.capture());
        assertThat(recordCaptor.getValue()).satisfies(record -> {
            assertThat(record.actionType()).isEqualTo("TRANSFER_REQUESTED");
            assertThat(record.operatorUserId()).isNull();
            assertThat(record.fromStatus()).isEqualTo("BOT");
            assertThat(record.toStatus()).isEqualTo("WAITING_HUMAN");
            assertThat(record.metadata().path("reason").asString()).isEqualTo("HUMAN");
        });
    }

    /**
     * 验证人工接管期间只保存用户消息，不继续创建机器人运行。
     */
    @Test
    void storesUserMessageOnlyWhileHumanControlsConversation() {
        when(repository.lockConversation(31L))
                .thenReturn(Optional.of(state("HUMAN", 7L)))
                .thenReturn(Optional.of(state("BOT", null)));

        assertThat(service.acceptHumanMessage(31L, "我补充一下订单号")).isTrue();
        assertThat(service.acceptHumanMessage(31L, "释放后继续咨询")).isFalse();

        verify(repository).appendMessage(
                31L,
                "USER",
                "我补充一下订单号",
                null);
    }

    /**
     * 验证人工消息、备注和推荐回答都追加记录，推荐回答不会自动发送。
     */
    @Test
    void appendsHumanActionsAndKeepsRecommendationAsDraft() {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-21T08:00:00Z");
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(7L);
        when(repository.lockConversation(31L))
                .thenReturn(Optional.of(state("HUMAN", 7L)))
                .thenReturn(Optional.of(state("HUMAN", 7L)));
        when(repository.appendMessage(31L, "HUMAN", "已为你核实", 7L))
                .thenReturn(new CustomerMessage(
                        91L,
                        "HUMAN",
                        "已为你核实",
                        7L,
                        now));
        when(repository.findConversation(31L))
                .thenReturn(Optional.of(state("HUMAN", 7L)));
        when(repository.findRecommendationContext(31L))
                .thenReturn(Optional.of(new RecommendationContext(
                        5L,
                        List.of(
                                new CustomerMessage(
                                        90L,
                                        "USER",
                                        "什么时候退款？",
                                        null,
                                        now)))));
        when(modelInvoker.chat(anyLong(), any(), any(), any(), any()))
                .thenReturn(new ChatResult("预计三个工作日到账。"));

        service.sendMessage(31L, "已为你核实");
        service.addNote(31L, "用户希望短信通知");
        var recommendation = service.recommend(31L);

        assertThat(recommendation.draft()).isEqualTo("预计三个工作日到账。");
        verify(repository).appendMessage(
                31L,
                "HUMAN",
                "已为你核实",
                7L);
        verify(repository, never()).appendMessage(
                31L,
                "HUMAN",
                "预计三个工作日到账。",
                7L);
        ArgumentCaptor<ServiceRecordCommand> recordCaptor =
                ArgumentCaptor.forClass(ServiceRecordCommand.class);
        verify(repository, org.mockito.Mockito.times(3))
                .appendRecord(recordCaptor.capture());
        assertThat(recordCaptor.getAllValues())
                .extracting(ServiceRecordCommand::actionType)
                .containsExactly(
                        "MESSAGE_SENT",
                        "NOTE_ADDED",
                        "RECOMMENDATION_GENERATED");
    }

    /**
     * 创建测试使用的会话状态。
     *
     * @param status 客服状态
     * @param assignedUserId 当前处理人
     * @return 会话状态
     */
    private ConversationState state(String status, Long assignedUserId) {
        return new ConversationState(
                31L,
                3L,
                "客服 Agent",
                null,
                "测试会话",
                "访客",
                status,
                assignedUserId,
                OffsetDateTime.parse("2026-08-21T08:00:00Z"));
    }
}
