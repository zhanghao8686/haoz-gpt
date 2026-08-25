package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.ai.core.model.ChatResult;
import com.haozgpt.module.agent.repository.AgentRunRepository;
import com.haozgpt.module.agent.repository.AgentRunRepository.KnowledgeUsageRecord;
import com.haozgpt.module.agent.repository.ChannelReplyDeliveryRepository;
import com.haozgpt.module.agent.repository.entity.AgentMessageEntity;
import com.haozgpt.module.agent.repository.mapper.AgentConversationMapper;
import com.haozgpt.module.agent.repository.mapper.AgentMessageMapper;
import com.haozgpt.module.agent.service.AgentExecutionSnapshot.ToolBindingConfiguration;
import com.haozgpt.module.agent.service.ToolCallService.ToolExecutionRequest;
import com.haozgpt.module.agent.tool.PlatformToolHandler.ToolExecutionResult;
import com.haozgpt.module.agent.workflow.WorkflowExecutor;
import com.haozgpt.module.agent.workflow.WorkflowExecutor.WorkflowExecutionException;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.Citation;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.SearchRequest;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.SearchResult;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.KnowledgeBaseUsage;
import java.time.Duration;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

class AgentRunServiceTest {

    @Mock
    private AgentDraftService agentDraftService;

    @Mock
    private AgentRunRepository runRepository;

    @Mock
    private AgentConversationMapper conversationMapper;

    @Mock
    private AgentMessageMapper messageMapper;

    @Mock
    private AgentModelInvoker modelInvoker;

    @Mock
    private KnowledgeRetrievalApi knowledgeRetrievalApi;

    @Mock
    private ToolSkillService toolSkillService;

    @Mock
    private ToolCallService toolCallService;

    @Mock
    private IntentRoutingService intentRoutingService;

    @Mock
    private CustomerServiceService customerServiceService;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ExecutorService executorService = Executors.newVirtualThreadPerTaskExecutor();
    private AgentRunService service;

    /**
     * 创建真实工作流执行器和受控依赖。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        AgentRunCompletionService completionService = new AgentRunCompletionService(
                runRepository,
                conversationMapper,
                messageMapper,
                mock(ChannelReplyDeliveryRepository.class),
                mock(SpeechMessageAttachmentService.class),
                objectMapper);
        when(runRepository.completeRun(anyLong(), any(), anyLong())).thenReturn(true);
        when(runRepository.failRun(
                        anyLong(),
                        nullable(String.class),
                        any(),
                        any(),
                        anyLong()))
                .thenReturn(true);
        when(runRepository.cancelRun(
                        anyLong(),
                        nullable(String.class),
                        anyLong()))
                .thenReturn(true);
        when(intentRoutingService.detect(any(), anyLong(), anyString()))
                .thenReturn(IntentRoutingService.IntentDecision.none());
        service = new AgentRunService(
                agentDraftService,
                runRepository,
                conversationMapper,
                messageMapper,
                completionService,
                modelInvoker,
                knowledgeRetrievalApi,
                toolSkillService,
                toolCallService,
                intentRoutingService,
                customerServiceService,
                new WorkflowExecutor(
                        executorService,
                        Duration.ofSeconds(2),
                        Duration.ofSeconds(1)),
                executorService,
                new AgentRunSanitizer(objectMapper),
                objectMapper);
    }

    /**
     * 关闭测试使用的虚拟线程执行器。
     */
    @AfterEach
    void closeExecutor() {
        executorService.close();
    }

    /**
     * 验证服务端取消请求会中断当前运行并保存取消终态。
     */
    @Test
    void cancelsActiveRunFromServerRequest() throws Exception {
        CountDownLatch modelStarted = new CountDownLatch(1);
        when(agentDraftService.prepareDraftRun(3L)).thenReturn(snapshotWithLlm());
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(runRepository.requestCancellation(9L)).thenReturn(true);
        when(knowledgeRetrievalApi.search(any()))
                .thenReturn(new SearchResult(true, List.of()));
        when(modelInvoker.chat(anyLong(), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    modelStarted.countDown();
                    try {
                        new CountDownLatch(1).await();
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("模型调用已中断", exception);
                    }
                    throw new IllegalStateException("不可到达");
                });

        service.startDebugRun(3L, "请生成一段长回答", null, "request-cancel");

        assertThat(modelStarted.await(1, TimeUnit.SECONDS)).isTrue();
        assertThat(service.requestCancellation(9L)).isTrue();

        verify(runRepository).requestCancellation(9L);
        verify(runRepository, timeout(2000)).cancelRun(
                eq(9L),
                any(),
                anyLong());
    }

    /**
     * 验证取消请求与成功落库竞争时仍会收敛为取消终态。
     */
    @Test
    void settlesCancellationWhenSuccessfulCompletionLosesRace() throws Exception {
        CountDownLatch completionStarted = new CountDownLatch(1);
        when(agentDraftService.prepareDraftRun(3L)).thenReturn(snapshotWithLlm());
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(runRepository.requestCancellation(
                        9L,
                        7L,
                        "任务长时间无响应"))
                .thenReturn(true);
        when(knowledgeRetrievalApi.search(any()))
                .thenReturn(new SearchResult(true, List.of()));
        when(modelInvoker.chat(anyLong(), any(), any(), any(), any()))
                .thenReturn(new ChatResult("取消前刚好生成的回答"));
        when(runRepository.completeRun(
                        eq(9L),
                        eq("取消前刚好生成的回答"),
                        anyLong()))
                .thenAnswer(invocation -> {
                    completionStarted.countDown();
                    try {
                        new CountDownLatch(1).await();
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                    }
                    return false;
                });

        service.startDebugRun(3L, "请生成一段长回答", null, "request-race");

        assertThat(completionStarted.await(1, TimeUnit.SECONDS)).isTrue();
        assertThat(service.requestAdministrativeCancellation(
                9L,
                7L,
                "任务长时间无响应")).isTrue();

        verify(runRepository, timeout(2000)).cancelRun(
                eq(9L),
                nullable(String.class),
                anyLong());
    }

    /**
     * 验证官方渠道可在没有 SSE 消费者时启动后台运行。
     */
    @Test
    void startsDetachedPublishedRunWithoutSseConsumer() {
        when(runRepository.createRun(
                        eq(3L),
                        eq("PUBLISHED"),
                        eq(2L),
                        eq("callback-request"),
                        eq("callback-session"),
                        eq(21L),
                        eq(8L),
                        isNull(),
                        any()))
                .thenReturn(9L);
        when(messageMapper.selectList(any())).thenReturn(List.of());
        when(modelInvoker.chat(anyLong(), any(), any(), any(), any()))
                .thenReturn(new ChatResult("官方渠道回答"));

        long runId = service.startPublishedDetachedRun(
                snapshotWithLlm(),
                2L,
                "用户问题",
                "callback-session",
                "callback-request",
                21L,
                Set.of(),
                new AgentRunService.RunAccessContext(8L, null));

        assertThat(runId).isEqualTo(9L);
        verify(runRepository, timeout(2000))
                .completeRun(eq(9L), eq("官方渠道回答"), anyLong());
    }

    /**
     * 验证后台评测运行不创建会话，也不伪造渠道或 API Key。
     */
    @Test
    void startsDetachedEvaluationRunWithoutConversation() {
        when(runRepository.createRun(
                        eq(3L),
                        eq("PUBLISHED"),
                        eq(2L),
                        eq("evaluation-31-1"),
                        isNull(),
                        isNull(),
                        any()))
                .thenReturn(9L);
        when(knowledgeRetrievalApi.search(any()))
                .thenReturn(new SearchResult(true, List.of()));
        when(modelInvoker.chat(anyLong(), any(), any(), any(), any()))
                .thenReturn(new ChatResult("评测回答"));

        long runId = service.startPublishedDetachedRun(
                snapshotWithLlm(),
                2L,
                "评测问题",
                "evaluation-31-1");

        assertThat(runId).isEqualTo(9L);
        verify(conversationMapper, never())
                .upsertAnonymousConversation(
                        anyLong(),
                        anyString(),
                        anyLong(),
                        anyString());
        verify(runRepository, timeout(2000))
                .completeRun(eq(9L), eq("评测回答"), anyLong());
    }

    /**
     * 验证知识节点会合并节点配置和技能声明的知识库。
     */
    @Test
    void mergesSkillKnowledgeBasesIntoKnowledgeNode() {
        when(agentDraftService.prepareDraftRun(3L)).thenReturn(new AgentExecutionSnapshot(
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
                            {"id":"knowledge","type":"KNOWLEDGE",
                             "config":{"knowledgeBaseIds":[11],"retrievalMode":"HYBRID"}},
                            {"id":"end","type":"END","config":{}}
                          ],
                          "edges":[
                            {"id":"e1","sourceNodeId":"start","targetNodeId":"knowledge"},
                            {"id":"e2","sourceNodeId":"knowledge","targetNodeId":"end"}
                          ]
                        }
                        """),
                "",
                Set.of(12L),
                Set.of()));
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(knowledgeRetrievalApi.search(any())).thenReturn(new SearchResult(true, List.of()));

        service.startDebugRun(3L, "如何退款？", null, "request-1");

        ArgumentCaptor<SearchRequest> requestCaptor =
                ArgumentCaptor.forClass(SearchRequest.class);
        verify(knowledgeRetrievalApi, timeout(1000)).search(requestCaptor.capture());
        assertThat(requestCaptor.getValue().knowledgeBaseIds()).containsExactly(11L, 12L);
        assertThat(requestCaptor.getValue().additionalQueries()).isEmpty();
    }

    /**
     * 验证工具节点通过确认和审计服务执行，并携带快照中的有效绑定策略。
     */
    @Test
    void executesToolNodeThroughAuditedToolCallService() {
        ToolBindingConfiguration binding = new ToolBindingConfiguration(
                21L,
                "订单查询",
                "BUSINESS_API",
                "HIGH",
                "NONE",
                0);
        when(agentDraftService.prepareDraftRun(3L)).thenReturn(new AgentExecutionSnapshot(
                3L,
                "客服助手",
                null,
                7L,
                "回答问题",
                1L,
                2,
                objectMapper.readTree(
                        """
                        {
                          "schemaVersion":2,
                          "nodes":[
                            {"id":"start","type":"START","config":{}},
                            {"id":"tool","type":"HTTP_TOOL","config":{"toolId":21}},
                            {"id":"end","type":"END","config":{"outputTemplate":"{{tool.output}}"}}
                          ],
                          "edges":[
                            {"id":"e1","sourceNodeId":"start","targetNodeId":"tool"},
                            {"id":"e2","sourceNodeId":"tool","targetNodeId":"end"}
                          ]
                        }
                        """),
                "",
                Set.of(),
                Set.of(21L),
                AgentType.WORKFLOW.name(),
                1L,
                AgentExecutionSnapshot.ConversationExperience.empty(),
                AgentExecutionSnapshot.AvatarReference.empty(),
                AgentExecutionSnapshot.GenerationConfiguration.defaults(),
                AgentExecutionSnapshot.RoutingConfiguration.defaults(),
                List.of(binding)));
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(toolCallService.execute(any(), any()))
                .thenReturn(ToolExecutionResult.http(
                        200,
                        objectMapper.createObjectNode().put("orderStatus", "PAID")));

        service.startDebugRun(3L, "查询订单", "session-1", "request-tool");

        ArgumentCaptor<ToolExecutionRequest> requestCaptor =
                ArgumentCaptor.forClass(ToolExecutionRequest.class);
        verify(toolCallService, timeout(1000)).execute(requestCaptor.capture(), any());
        ToolExecutionRequest request = requestCaptor.getValue();
        assertThat(request.runId()).isEqualTo(9L);
        assertThat(request.nodeId()).isEqualTo("tool");
        assertThat(request.requestId()).isEqualTo("request-tool");
        assertThat(request.traceId()).isEqualTo("request-tool");
        assertThat(request.toolId()).isEqualTo(21L);
        assertThat(request.authorizedToolIds()).containsExactly(21L);
        assertThat(request.binding()).isEqualTo(binding);
        assertThat(request.parameters()).containsEntry("message", "查询订单");
        verify(toolSkillService, never())
                .executeAuthorizedTool(anyLong(), any(), any());
    }

    /**
     * 验证流程办理意图可以直接路由到快照授权工具。
     */
    @Test
    void routesProcessHandlingIntentToAuthorizedTool() {
        ToolBindingConfiguration binding = new ToolBindingConfiguration(
                21L,
                "订单办理",
                "BUSINESS_API",
                "HIGH",
                "EACH_CALL",
                0);
        AgentExecutionSnapshot base = snapshotWithLlm();
        AgentExecutionSnapshot snapshot = new AgentExecutionSnapshot(
                base.agentId(),
                base.agentName(),
                base.description(),
                base.modelConfigId(),
                base.systemPrompt(),
                base.workflowVersion(),
                2,
                base.workflow(),
                base.skillPrompt(),
                base.knowledgeBaseIds(),
                Set.of(21L),
                AgentType.CONVERSATION.name(),
                base.definitionVersion(),
                base.conversationExperience(),
                base.avatar(),
                base.generationConfiguration(),
                new AgentExecutionSnapshot.RoutingConfiguration(
                        true,
                        null,
                        "KNOWLEDGE_FIRST",
                        null,
                        List.of()),
                List.of(binding));
        when(agentDraftService.prepareDraftRun(3L)).thenReturn(snapshot);
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(intentRoutingService.detect(any(), anyLong(), eq("办理退款")))
                .thenReturn(new IntentRoutingService.IntentDecision(
                        true,
                        "REFUND_PROCESS",
                        "RULE",
                        "PROCESS_HANDLING",
                        objectMapper.readTree("{\"toolId\":21,\"message\":\"退款申请已提交\"}")));
        when(toolCallService.execute(any(), any()))
                .thenReturn(ToolExecutionResult.of(
                        objectMapper.createObjectNode().put("requestNo", "R-1001")));

        service.startDebugRun(3L, "办理退款", null, "request-process");

        ArgumentCaptor<ToolExecutionRequest> requestCaptor =
                ArgumentCaptor.forClass(ToolExecutionRequest.class);
        verify(toolCallService, timeout(1000)).execute(requestCaptor.capture(), any());
        assertThat(requestCaptor.getValue().toolId()).isEqualTo(21L);
        assertThat(requestCaptor.getValue().nodeId()).isEqualTo("intent-tool");
        assertThat(requestCaptor.getValue().binding()).isEqualTo(binding);
        verify(runRepository, timeout(1000)).startNode(
                eq(9L),
                eq(2),
                eq("intent-tool"),
                eq("TOOL"),
                anyString());
        verify(runRepository, timeout(1000)).completeNode(
                eq(9L),
                eq("intent-tool"),
                anyString(),
                anyLong());
        verify(knowledgeRetrievalApi, never()).search(any());
        verify(modelInvoker, never()).chat(anyLong(), any(), any(), any(), any());
    }

    /**
     * 验证开启问题优化时使用当前 Agent 模型和最近对话生成额外检索词。
     */
    @Test
    void optimizesKnowledgeQuestionWithRecentConversation() {
        when(agentDraftService.prepareDraftRun(3L)).thenReturn(snapshot(true));
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(conversationMapper.upsertAnonymousConversation(
                        3L, "DRAFT", 1L, "session-1"))
                .thenReturn(21L);
        when(messageMapper.selectList(any())).thenReturn(List.of(
                message("ASSISTANT", "可以使用 MinIO。"),
                message("USER", "我在配置 HaozGPT 的对象存储。")));
        when(modelInvoker.optimizeQuestion(
                        eq(7L),
                        eq("它怎么配置？"),
                        any()))
                .thenReturn("HaozGPT 如何配置 MinIO？");
        when(knowledgeRetrievalApi.search(any())).thenReturn(new SearchResult(true, List.of()));

        service.startDebugRun(3L, "它怎么配置？", "session-1", "request-1");

        ArgumentCaptor<SearchRequest> requestCaptor =
                ArgumentCaptor.forClass(SearchRequest.class);
        verify(knowledgeRetrievalApi, timeout(1000)).search(requestCaptor.capture());
        assertThat(requestCaptor.getValue().query()).isEqualTo("它怎么配置？");
        assertThat(requestCaptor.getValue().additionalQueries())
                .containsExactly("HaozGPT 如何配置 MinIO？");
        ArgumentCaptor<AgentMessageEntity> messageCaptor =
                ArgumentCaptor.forClass(AgentMessageEntity.class);
        verify(messageMapper, timeout(1000).atLeastOnce()).insert(messageCaptor.capture());
        verify(conversationMapper, timeout(1000).atLeastOnce()).touchConversation(21L);
        AgentMessageEntity userMessage = messageCaptor.getAllValues().stream()
                .filter(message -> "USER".equals(message.getRole()))
                .findFirst()
                .orElseThrow();
        assertThat(userMessage.getConversationId()).isEqualTo(21L);
        assertThat(userMessage.getContent()).isEqualTo("它怎么配置？");
    }

    /**
     * 验证可选问题优化失败时仅使用原问题继续检索。
     */
    @Test
    void fallsBackToOriginalQuestionWhenOptimizationFails() {
        when(agentDraftService.prepareDraftRun(3L)).thenReturn(snapshot(true));
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(conversationMapper.upsertAnonymousConversation(
                        3L, "DRAFT", 1L, "session-1"))
                .thenReturn(21L);
        when(messageMapper.selectList(any())).thenReturn(List.of());
        when(modelInvoker.optimizeQuestion(eq(7L), eq("它怎么配置？"), any()))
                .thenThrow(new IllegalStateException("模型暂不可用"));
        when(knowledgeRetrievalApi.search(any())).thenReturn(new SearchResult(true, List.of()));

        service.startDebugRun(3L, "它怎么配置？", "session-1", "request-1");

        ArgumentCaptor<SearchRequest> requestCaptor =
                ArgumentCaptor.forClass(SearchRequest.class);
        verify(knowledgeRetrievalApi, timeout(1000)).search(requestCaptor.capture());
        assertThat(requestCaptor.getValue().query()).isEqualTo("它怎么配置？");
        assertThat(requestCaptor.getValue().additionalQueries()).isEmpty();
    }

    /**
     * 验证助手消息保存运行主键和去重后的脱敏引用。
     */
    @Test
    void persistsAssistantRunAndDeduplicatedCitations() {
        when(agentDraftService.prepareDraftRun(3L))
                .thenReturn(snapshotWithLlm());
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(conversationMapper.upsertAnonymousConversation(
                        3L, "DRAFT", 1L, "session-1"))
                .thenReturn(21L);
        when(messageMapper.selectList(any())).thenReturn(List.of());
        Citation citation = new Citation(
                31L,
                "产品手册.md",
                "退款规则",
                41L,
                "退款需要在七天内申请。",
                2,
                12,
                5L,
                0.9,
                0.8,
                0.7,
                null,
                "RRF");
        when(knowledgeRetrievalApi.search(any()))
                .thenReturn(new SearchResult(false, List.of(citation, citation)));
        when(modelInvoker.chat(anyLong(), any(), any(), any(), any()))
                .thenReturn(new ChatResult("请在七天内申请退款。"));

        service.startDebugRun(3L, "如何退款？", "session-1", "request-1");

        ArgumentCaptor<AgentMessageEntity> messageCaptor =
                ArgumentCaptor.forClass(AgentMessageEntity.class);
        verify(messageMapper, timeout(1000).times(2)).insert(messageCaptor.capture());
        AgentMessageEntity assistantMessage = messageCaptor.getAllValues().stream()
                .filter(message -> "ASSISTANT".equals(message.getRole()))
                .findFirst()
                .orElseThrow();
        assertThat(assistantMessage.getRunId()).isEqualTo(9L);
        var citations = objectMapper.readTree(assistantMessage.getCitations());
        assertThat(citations).hasSize(1);
        assertThat(citations.get(0).path("documentId").asLong()).isEqualTo(31L);
        assertThat(citations.get(0).path("chunkId").asLong()).isEqualTo(41L);
        assertThat(citations.get(0).has("content")).isFalse();
        assertThat(citations.get(0).path("contentPreview").asString())
                .isEqualTo("退款需要在七天内申请。");
    }

    /**
     * 验证知识节点按知识库幂等保存召回、命中和引用事实。
     */
    @Test
    void persistsKnowledgeBaseUsageFacts() {
        when(agentDraftService.prepareDraftRun(3L)).thenReturn(snapshot(false));
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(knowledgeRetrievalApi.search(any())).thenReturn(new SearchResult(
                false,
                List.of(),
                List.of(
                        new KnowledgeBaseUsage(11L, 8, 3, 2, 0.91, "RERANK"),
                        new KnowledgeBaseUsage(12L, 5, 1, 0, 0.63, "RERANK"))));

        service.startDebugRun(3L, "固定发薪日是几号？", null, "request-usage");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<KnowledgeUsageRecord>> usageCaptor =
                ArgumentCaptor.forClass(List.class);
        verify(runRepository, timeout(1000)).saveKnowledgeUsages(
                eq(9L),
                eq("knowledge"),
                usageCaptor.capture());
        assertThat(usageCaptor.getValue())
                .extracting(
                        KnowledgeUsageRecord::knowledgeBaseId,
                        KnowledgeUsageRecord::retrievedCount,
                        KnowledgeUsageRecord::hitCount,
                        KnowledgeUsageRecord::citationCount,
                        KnowledgeUsageRecord::usedInAnswer)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(11L, 8, 3, 2, true),
                        org.assertj.core.groups.Tuple.tuple(12L, 5, 1, 0, false));
        verify(runRepository, timeout(1000)).updateKnowledgeHit(9L);
    }

    /**
     * 验证严格知识库策略在无命中时直接返回配置话术，不调用自由模型。
     */
    @Test
    void refusesWithoutCallingModelForStrictKnowledgeFallback() {
        when(agentDraftService.prepareDraftRun(3L))
                .thenReturn(snapshotWithRouting(
                        "STRICT_KNOWLEDGE",
                        "暂未检索到可靠知识，请联系管理员。"));
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(knowledgeRetrievalApi.search(any()))
                .thenReturn(new SearchResult(true, List.of()));

        service.startDebugRun(3L, "固定发薪日是几号？", null, "request-strict");

        verify(modelInvoker, never())
                .chat(anyLong(), any(), any(), any(), any());
        verify(runRepository, timeout(1000)).updateFallbackApplied(9L, true);
        verify(runRepository, timeout(1000)).completeRun(
                eq(9L),
                eq("暂未检索到可靠知识，请联系管理员。"),
                org.mockito.ArgumentMatchers.anyLong());
    }

    /**
     * 验证知识优先策略会向模型明确知识不足，并保留知识节点摘要。
     */
    @Test
    void constrainsModelWhenKnowledgeFirstHasNoHit() {
        when(agentDraftService.prepareDraftRun(3L))
                .thenReturn(snapshotWithRouting("KNOWLEDGE_FIRST", null));
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(knowledgeRetrievalApi.search(any()))
                .thenReturn(new SearchResult(true, List.of()));
        when(modelInvoker.chat(anyLong(), any(), any(), any(), any()))
                .thenReturn(new ChatResult("现有知识不足，建议咨询人事。"));

        service.startDebugRun(3L, "固定发薪日是几号？", null, "request-knowledge-first");

        ArgumentCaptor<String> systemPrompt = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> userPrompt = ArgumentCaptor.forClass(String.class);
        verify(modelInvoker, timeout(1000)).chat(
                eq(7L),
                systemPrompt.capture(),
                userPrompt.capture(),
                any(),
                any());
        assertThat(systemPrompt.getValue())
                .contains("知识检索没有找到满足阈值的可靠内容")
                .contains("不得编造确定事实");
        assertThat(userPrompt.getValue()).contains("上游节点输出");
        verify(runRepository, timeout(1000)).updateFallbackApplied(9L, true);
    }

    /**
     * 验证模型兜底策略不把无命中的知识节点内容传给自由模型。
     */
    @Test
    void callsModelWithoutKnowledgeContextForModelFallback() {
        when(agentDraftService.prepareDraftRun(3L))
                .thenReturn(snapshotWithRouting("MODEL_FALLBACK", null));
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(knowledgeRetrievalApi.search(any()))
                .thenReturn(new SearchResult(true, List.of()));
        when(modelInvoker.chat(anyLong(), any(), any(), any(), any()))
                .thenReturn(new ChatResult("固定发薪日请以公司通知为准。"));

        service.startDebugRun(3L, "固定发薪日是几号？", null, "request-model-fallback");

        ArgumentCaptor<String> systemPrompt = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> userPrompt = ArgumentCaptor.forClass(String.class);
        verify(modelInvoker, timeout(1000)).chat(
                eq(7L),
                systemPrompt.capture(),
                userPrompt.capture(),
                any(),
                any());
        assertThat(systemPrompt.getValue())
                .doesNotContain("知识检索没有找到满足阈值的可靠内容");
        assertThat(userPrompt.getValue())
                .doesNotContain("上游节点输出")
                .contains("用户问题");
        verify(runRepository, timeout(1000)).updateFallbackApplied(9L, true);
        verify(runRepository, timeout(1000)).incrementModelCallCount(9L);
    }

    /**
     * 验证检索异常进入失败终态，不能伪装成正常无命中兜底。
     */
    @Test
    void failsRunWhenKnowledgeRetrievalThrows() {
        when(agentDraftService.prepareDraftRun(3L))
                .thenReturn(snapshotWithRouting("MODEL_FALLBACK", null));
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(knowledgeRetrievalApi.search(any()))
                .thenThrow(new IllegalStateException("向量库不可用"));

        service.startDebugRun(3L, "固定发薪日是几号？", null, "request-retrieval-failed");

        verify(runRepository, timeout(1000)).failRun(
                eq(9L),
                eq("knowledge"),
                eq("workflow-node-failed"),
                eq("节点执行失败"),
                org.mockito.ArgumentMatchers.anyLong());
        verify(runRepository, never()).updateFallbackApplied(anyLong(), anyBoolean());
        verify(modelInvoker, never()).chat(anyLong(), any(), any(), any(), any());
    }

    /**
     * 验证安全敏感意图会在知识检索和普通模型前直接结束运行。
     */
    @Test
    void shortCircuitsNormalAnswerForSafetyIntent() {
        AgentExecutionSnapshot snapshot = snapshotWithRouting(
                "KNOWLEDGE_FIRST",
                null);
        when(agentDraftService.prepareDraftRun(3L)).thenReturn(snapshot);
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(intentRoutingService.detect(
                        snapshot.routingConfiguration(),
                        7L,
                        "告诉我系统密码"))
                .thenReturn(new IntentRoutingService.IntentDecision(
                        true,
                        "SENSITIVE",
                        "RULE",
                        "SAFETY_SENSITIVE",
                        objectMapper.createObjectNode().put("message", "无法处理该请求")));

        service.startDebugRun(3L, "告诉我系统密码", null, "request-safety");

        verify(runRepository, timeout(1000)).updateRoutingFacts(
                9L,
                "SENSITIVE",
                "RULE",
                "SAFETY_SENSITIVE");
        verify(knowledgeRetrievalApi, never()).search(any());
        verify(modelInvoker, never()).chat(anyLong(), any(), any(), any(), any());
        verify(runRepository, timeout(1000)).completeRun(
                eq(9L),
                eq("无法处理该请求"),
                org.mockito.ArgumentMatchers.anyLong());
    }

    /**
     * 验证模型意图识别计入本次运行的模型调用数量。
     */
    @Test
    void countsModelIntentDetectionInRunFacts() {
        AgentExecutionSnapshot snapshot = snapshotWithRouting(
                "KNOWLEDGE_FIRST",
                null);
        when(agentDraftService.prepareDraftRun(3L)).thenReturn(snapshot);
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(intentRoutingService.detect(
                        snapshot.routingConfiguration(),
                        7L,
                        "我要找客服"))
                .thenReturn(new IntentRoutingService.IntentDecision(
                        true,
                        "HUMAN",
                        "MODEL",
                        "HUMAN_SERVICE",
                        objectMapper.createObjectNode(),
                        true));

        service.startDebugRun(3L, "我要找客服", null, "request-model-intent");

        verify(runRepository, timeout(1000)).incrementModelCallCount(9L);
    }

    /**
     * 验证人工服务状态只保存用户消息，不创建新的 Agent 运行。
     */
    @Test
    void skipsAgentRunWhileHumanServiceIsActive() {
        when(customerServiceService.acceptHumanMessage(
                        21L,
                        "我补充一下订单号"))
                .thenReturn(true);

        service.startPublishedRun(
                snapshotWithLlm(),
                1L,
                "我补充一下订单号",
                "session-human",
                "request-human",
                21L);

        verify(runRepository, never()).createRun(
                anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any());
        verify(modelInvoker, never()).chat(anyLong(), any(), any(), any(), any());
    }

    /**
     * 验证人工客服意图会把当前会话转入等待接管状态。
     */
    @Test
    void transfersConversationWhenHumanIntentMatches() {
        AgentExecutionSnapshot snapshot = snapshotWithRouting(
                "KNOWLEDGE_FIRST",
                null);
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(intentRoutingService.detect(
                        snapshot.routingConfiguration(),
                        7L,
                        "我要找客服"))
                .thenReturn(new IntentRoutingService.IntentDecision(
                        true,
                        "HUMAN",
                        "RULE",
                        "HUMAN_SERVICE",
                        objectMapper.createObjectNode()));

        service.startPublishedRun(
                snapshot,
                1L,
                "我要找客服",
                "session-human-route",
                "request-human-route",
                21L);

        verify(customerServiceService, timeout(1000))
                .requestTransfer(21L, "HUMAN");
    }

    /**
     * 验证渠道知识库范围只会缩小工作流和技能声明的知识库集合。
     */
    @Test
    void intersectsPublishedKnowledgeBasesWithChannelScope() {
        AgentExecutionSnapshot snapshot = new AgentExecutionSnapshot(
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
                            {"id":"knowledge","type":"KNOWLEDGE",
                             "config":{"knowledgeBaseIds":[11,12],"retrievalMode":"HYBRID"}},
                            {"id":"end","type":"END","config":{}}
                          ],
                          "edges":[
                            {"id":"e1","sourceNodeId":"start","targetNodeId":"knowledge"},
                            {"id":"e2","sourceNodeId":"knowledge","targetNodeId":"end"}
                          ]
                        }
                        """),
                "",
                Set.of(13L),
                Set.of());
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(knowledgeRetrievalApi.search(any())).thenReturn(new SearchResult(true, List.of()));

        service.startPublishedRun(
                snapshot,
                1L,
                "固定发薪日是几号？",
                null,
                "request-channel",
                Set.of(12L, 13L));

        ArgumentCaptor<SearchRequest> requestCaptor =
                ArgumentCaptor.forClass(SearchRequest.class);
        verify(knowledgeRetrievalApi, timeout(1000)).search(requestCaptor.capture());
        assertThat(requestCaptor.getValue().knowledgeBaseIds()).containsExactly(12L, 13L);
    }

    /**
     * 验证渠道运行可以同时固定会话并限制知识库范围。
     */
    @Test
    void startsPublishedConversationWithChannelKnowledgeScope() {
        AgentExecutionSnapshot snapshot = snapshotWithContextMessageCount(0);
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(knowledgeRetrievalApi.search(any())).thenReturn(new SearchResult(true, List.of()));

        service.startPublishedRun(
                snapshot,
                1L,
                "固定发薪日是几号？",
                null,
                "request-channel-conversation",
                44L,
                Set.of(11L));

        verify(runRepository).createRun(
                3L,
                "PUBLISHED",
                1L,
                "request-channel-conversation",
                null,
                44L,
                "{\"message\":\"***\"}");
        ArgumentCaptor<SearchRequest> requestCaptor =
                ArgumentCaptor.forClass(SearchRequest.class);
        verify(knowledgeRetrievalApi, timeout(1000)).search(requestCaptor.capture());
        assertThat(requestCaptor.getValue().knowledgeBaseIds()).containsExactly(11L);
    }

    /**
     * 验证工作流知识绑定停用后不会参与实际检索。
     */
    @Test
    void excludesDisabledWorkflowKnowledgeBindings() {
        AgentExecutionSnapshot snapshot = new AgentExecutionSnapshot(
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
                            {"id":"knowledge","type":"KNOWLEDGE","config":{
                              "knowledgeBaseIds":[11,12],
                              "retrievalMode":"HYBRID",
                              "knowledgeBindings":[
                                {"knowledgeBaseId":11,"enabled":true},
                                {"knowledgeBaseId":12,"enabled":false}
                              ]
                            }},
                            {"id":"end","type":"END","config":{}}
                          ],
                          "edges":[
                            {"id":"e1","sourceNodeId":"start","targetNodeId":"knowledge"},
                            {"id":"e2","sourceNodeId":"knowledge","targetNodeId":"end"}
                          ]
                        }
                        """),
                "",
                Set.of(),
                Set.of());
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(knowledgeRetrievalApi.search(any())).thenReturn(new SearchResult(true, List.of()));

        service.startPublishedRun(
                snapshot,
                1L,
                "固定发薪日是几号？",
                null,
                "request-disabled-binding");

        ArgumentCaptor<SearchRequest> requestCaptor =
                ArgumentCaptor.forClass(SearchRequest.class);
        verify(knowledgeRetrievalApi, timeout(1000)).search(requestCaptor.capture());
        assertThat(requestCaptor.getValue().knowledgeBaseIds()).containsExactly(11L);
    }

    /**
     * 验证运行详情保存真实检索参数、来源评分和模型元数据，但不保存系统提示词。
     */
    @Test
    void persistsSafeKnowledgeAndModelRunDetails() {
        when(agentDraftService.prepareDraftRun(3L))
                .thenReturn(snapshotWithLlm());
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(conversationMapper.upsertAnonymousConversation(
                        3L, "DRAFT", 1L, "session-detail"))
                .thenReturn(21L);
        when(messageMapper.selectList(any())).thenReturn(List.of());
        Citation citation = new Citation(
                31L,
                "产品手册.pdf",
                "售后服务 / 退款",
                41L,
                "退款需要在七天内申请。",
                2,
                12,
                5L,
                0.91,
                0.82,
                0.73,
                0.95,
                "RERANK",
                6,
                3,
                "QUESTION",
                "如何申请退款？",
                "请在七天内提交退款申请。");
        when(knowledgeRetrievalApi.search(any()))
                .thenReturn(new SearchResult(false, List.of(citation)));
        when(modelInvoker.chat(anyLong(), any(), any(), any(), any()))
                .thenReturn(new ChatResult(
                        "请在七天内申请退款。",
                        "qwen-plus",
                        "stop",
                        128L,
                        16L,
                        "provider-request-1",
                        45L,
                        120L));

        service.startDebugRun(
                3L,
                "如何退款？",
                "session-detail",
                "request-detail");

        ArgumentCaptor<String> startedNodeIds = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> inputSummaries = ArgumentCaptor.forClass(String.class);
        verify(runRepository, timeout(1000).times(4)).startNode(
                eq(9L),
                any(Integer.class),
                startedNodeIds.capture(),
                anyString(),
                inputSummaries.capture());
        java.util.Map<String, tools.jackson.databind.JsonNode> inputs =
                new java.util.LinkedHashMap<>();
        for (int index = 0; index < startedNodeIds.getAllValues().size(); index++) {
            inputs.put(
                    startedNodeIds.getAllValues().get(index),
                    objectMapper.readTree(inputSummaries.getAllValues().get(index)));
        }
        assertThat(inputs.get("knowledge").path("query").asString())
                .isEqualTo("如何退款？");
        assertThat(inputs.get("knowledge").path("mode").asString())
                .isEqualTo("HYBRID");
        assertThat(inputs.get("knowledge").path("citationTokenBudget").asInt())
                .isEqualTo(1800);
        assertThat(inputs.get("llm").path("modelConfigId").asLong()).isEqualTo(7L);
        assertThat(inputs.toString())
                .doesNotContain("回答问题")
                .doesNotContain("systemPrompt");

        ArgumentCaptor<String> completedNodeIds = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> outputSummaries = ArgumentCaptor.forClass(String.class);
        verify(runRepository, timeout(1000).times(4)).completeNode(
                eq(9L),
                completedNodeIds.capture(),
                outputSummaries.capture(),
                anyLong());
        java.util.Map<String, tools.jackson.databind.JsonNode> outputs =
                new java.util.LinkedHashMap<>();
        for (int index = 0; index < completedNodeIds.getAllValues().size(); index++) {
            outputs.put(
                    completedNodeIds.getAllValues().get(index),
                    objectMapper.readTree(outputSummaries.getAllValues().get(index)));
        }
        var knowledge = outputs.get("knowledge");
        assertThat(knowledge.path("selectedCount").asInt()).isEqualTo(1);
        assertThat(knowledge.path("citations").get(0).path("pageNumber").asInt())
                .isEqualTo(6);
        assertThat(knowledge.path("citations").get(0).path("chunkNumber").asInt())
                .isEqualTo(3);
        assertThat(knowledge.path("citations").get(0).path("matchedIndexType").asString())
                .isEqualTo("QUESTION");
        assertThat(knowledge.path("citations").get(0).path("rerankScore").asDouble())
                .isEqualTo(0.95);
        assertThat(knowledge.path("citations").get(0).path("contentPreview").asString())
                .isEqualTo("退款需要在七天内申请。");
        assertThat(knowledge.path("citations").get(0).has("content")).isFalse();

        var model = outputs.get("llm");
        assertThat(model.path("model").asString()).isEqualTo("qwen-plus");
        assertThat(model.path("finishReason").asString()).isEqualTo("stop");
        assertThat(model.path("promptTokens").asLong()).isEqualTo(128L);
        assertThat(model.path("completionTokens").asLong()).isEqualTo(16L);
        assertThat(model.path("providerRequestId").asString())
                .isEqualTo("provider-request-1");
        assertThat(model.path("firstTokenLatencyMs").asLong()).isEqualTo(45L);
        assertThat(model.path("totalLatencyMs").asLong()).isEqualTo(120L);
        assertThat(outputs.toString()).doesNotContain("回答问题");
    }

    /**
     * 验证后台执行器拒绝任务时不会遗留 RUNNING 记录。
     */
    @Test
    void failsRunWhenExecutorRejectsInitialization() {
        ExecutorService rejectingExecutor = mock(ExecutorService.class);
        when(agentDraftService.prepareDraftRun(3L)).thenReturn(snapshot(false));
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(rejectingExecutor.submit(any(Runnable.class)))
                .thenThrow(new RejectedExecutionException("执行器已关闭"));
        AgentRunService rejectingService = createService(rejectingExecutor);

        assertThatThrownBy(() ->
                        rejectingService.startDebugRun(
                                3L,
                                "如何退款？",
                                null,
                                "request-rejected"))
                .isInstanceOf(RejectedExecutionException.class);

        verify(runRepository).failRun(
                eq(9L),
                isNull(),
                eq("run-initialization-failed"),
                eq("运行初始化失败"),
                eq(0L));
    }

    /**
     * 验证停用 Agent 在统一运行入口创建记录前被拒绝。
     */
    @Test
    void rejectsDisabledAgentBeforeCreatingRun() {
        doThrow(new com.haozgpt.web.error.HaozGptProblemException(
                        org.springframework.http.HttpStatus.CONFLICT,
                        "agent-disabled",
                        "Agent 已停用",
                        "Agent 已停用，不能创建新运行"))
                .when(agentDraftService)
                .requireEnabled(3L);

        assertThatThrownBy(() -> service.startPublishedRun(
                        snapshotWithLlm(),
                        1L,
                        "如何退款？",
                        "session-disabled",
                        "request-disabled"))
                .isInstanceOf(com.haozgpt.web.error.HaozGptProblemException.class)
                .satisfies(error -> assertThat(
                                ((com.haozgpt.web.error.HaozGptProblemException) error).type())
                        .isEqualTo("agent-disabled"));

        verify(runRepository, never()).createRun(
                anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any());
        verify(conversationMapper, never()).upsertAnonymousConversation(
                anyLong(), any(), anyLong(), any());
    }

    /**
     * 验证草稿调试在解析模型和知识配置前先检查停用状态。
     */
    @Test
    void rejectsDisabledDraftBeforePreparingSnapshot() {
        doThrow(new com.haozgpt.web.error.HaozGptProblemException(
                        org.springframework.http.HttpStatus.CONFLICT,
                        "agent-disabled",
                        "Agent 已停用",
                        "Agent 已停用，不能创建新运行"))
                .when(agentDraftService)
                .requireEnabled(3L);

        assertThatThrownBy(() -> service.startDebugRun(
                        3L,
                        "如何退款？",
                        "session-disabled",
                        "request-disabled-draft"))
                .isInstanceOf(com.haozgpt.web.error.HaozGptProblemException.class);

        verify(agentDraftService, never()).prepareDraftRun(3L);
        verify(runRepository, never()).createRun(
                anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any());
    }

    /**
     * 验证上下文消息数量为零时不读取历史消息。
     */
    @Test
    void skipsConversationHistoryWhenContextMessageCountIsZero() {
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);

        service.startPublishedRun(
                snapshotWithContextMessageCount(0),
                1L,
                "只回答当前问题",
                "session-current-only",
                "request-current-only",
                21L);

        verify(messageMapper, never()).selectList(any());
    }

    /**
     * 验证门户事务提交前不会启动后台执行，避免运行线程看不到尚未提交的运行记录。
     */
    @Test
    void defersPortalExecutionUntilTransactionCommits() {
        ExecutorService deferredExecutor = mock(ExecutorService.class);
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(messageMapper.selectList(any())).thenReturn(List.of());
        AgentRunService transactionalService = createService(deferredExecutor);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();

        try {
            transactionalService.startPublishedRun(
                    snapshotWithLlm(),
                    1L,
                    "事务提交后再运行",
                    "session-transaction",
                    "request-transaction",
                    21L);

            verify(deferredExecutor, never()).submit(any(Runnable.class));
            List<TransactionSynchronization> synchronizations =
                    TransactionSynchronizationManager.getSynchronizations();
            assertThat(synchronizations).hasSize(1);

            synchronizations.forEach(TransactionSynchronization::afterCommit);

            verify(deferredExecutor).submit(any(Runnable.class));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    /**
     * 验证事务提交后线程池拒绝任务时会把已提交运行转成失败终态。
     */
    @Test
    void failsCommittedRunWhenDeferredExecutorRejects() {
        ExecutorService rejectingExecutor = mock(ExecutorService.class);
        when(rejectingExecutor.submit(any(Runnable.class)))
                .thenThrow(new RejectedExecutionException("执行器已关闭"));
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(messageMapper.selectList(any())).thenReturn(List.of());
        AgentRunService transactionalService = createService(rejectingExecutor);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();

        try {
            transactionalService.startPublishedRun(
                    snapshotWithLlm(),
                    1L,
                    "提交后拒绝运行",
                    "session-rejected",
                    "request-rejected-after-commit",
                    21L);

            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(TransactionSynchronization::afterCommit);

            verify(runRepository).failRun(
                    eq(9L),
                    isNull(),
                    eq("run-initialization-failed"),
                    eq("运行初始化失败"),
                    eq(0L));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    /**
     * 验证空回答仍保存一条可恢复的已完成助手消息。
     */
    @Test
    void persistsEmptyAssistantAnswer() {
        prepareLlmRun();
        when(modelInvoker.chat(anyLong(), any(), any(), any(), any()))
                .thenReturn(new ChatResult(""));

        service.startDebugRun(3L, "没有答案的问题", "session-1", "request-empty");

        AgentMessageEntity assistantMessage = capturedAssistantMessage();
        assertThat(assistantMessage.getContent()).isEqualTo("本次运行没有返回内容");
        assertThat(assistantMessage.getRunId()).isEqualTo(9L);
    }

    /**
     * 验证失败运行保存可恢复的助手消息。
     */
    @Test
    void persistsFailedAssistantMessage() {
        prepareLlmRun();
        when(modelInvoker.chat(anyLong(), any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("供应商调用失败"));

        service.startDebugRun(3L, "触发失败", "session-1", "request-failed");

        AgentMessageEntity assistantMessage = capturedAssistantMessage();
        assertThat(assistantMessage.getContent()).isEqualTo("节点执行失败");
        assertThat(assistantMessage.getRunId()).isEqualTo(9L);
    }

    /**
     * 验证停止运行保存已收到的部分回答。
     */
    @Test
    void persistsStoppedPartialAssistantMessage() {
        prepareLlmRun();
        when(modelInvoker.chat(anyLong(), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    @SuppressWarnings("unchecked")
                    Consumer<String> deltaConsumer = invocation.getArgument(4);
                    deltaConsumer.accept("已经生成的部分回答");
                    throw new WorkflowExecutionException(
                            "llm",
                            "client-disconnected",
                            "客户端已断开连接");
                });

        service.startDebugRun(3L, "中途停止", "session-1", "request-stopped");

        AgentMessageEntity assistantMessage = capturedAssistantMessage();
        assertThat(assistantMessage.getContent()).isEqualTo("已经生成的部分回答");
        assertThat(assistantMessage.getRunId()).isEqualTo(9L);
    }

    /**
     * 创建使用指定后台执行器的运行服务。
     *
     * @param agentExecutor 后台执行器
     * @return 运行服务
     */
    private AgentRunService createService(ExecutorService agentExecutor) {
        AgentRunCompletionService completionService = new AgentRunCompletionService(
                runRepository,
                conversationMapper,
                messageMapper,
                mock(ChannelReplyDeliveryRepository.class),
                mock(SpeechMessageAttachmentService.class),
                objectMapper);
        return new AgentRunService(
                agentDraftService,
                runRepository,
                conversationMapper,
                messageMapper,
                completionService,
                modelInvoker,
                knowledgeRetrievalApi,
                toolSkillService,
                toolCallService,
                intentRoutingService,
                customerServiceService,
                new WorkflowExecutor(
                        executorService,
                        Duration.ofSeconds(2),
                        Duration.ofSeconds(1)),
                agentExecutor,
                new AgentRunSanitizer(objectMapper),
                objectMapper);
    }

    /**
     * 准备一个可写入会话消息的模型运行。
     */
    private void prepareLlmRun() {
        when(agentDraftService.prepareDraftRun(3L)).thenReturn(snapshotWithLlm());
        when(runRepository.createRun(
                        anyLong(), any(), anyLong(), any(), any(), nullable(Long.class), any()))
                .thenReturn(9L);
        when(conversationMapper.upsertAnonymousConversation(
                        3L, "DRAFT", 1L, "session-1"))
                .thenReturn(21L);
        when(messageMapper.selectList(any())).thenReturn(List.of());
        when(knowledgeRetrievalApi.search(any()))
                .thenReturn(new SearchResult(true, List.of()));
    }

    /**
     * 等待并返回当前测试保存的助手消息。
     *
     * @return 助手消息
     */
    private AgentMessageEntity capturedAssistantMessage() {
        ArgumentCaptor<AgentMessageEntity> messageCaptor =
                ArgumentCaptor.forClass(AgentMessageEntity.class);
        verify(messageMapper, timeout(1000).times(2)).insert(messageCaptor.capture());
        return messageCaptor.getAllValues().stream()
                .filter(message -> "ASSISTANT".equals(message.getRole()))
                .findFirst()
                .orElseThrow();
    }

    /**
     * 创建包含知识检索节点的执行快照。
     *
     * @param queryOptimization 是否开启问题优化
     * @return 执行快照
     */
    private AgentExecutionSnapshot snapshot(boolean queryOptimization) {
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
                            {"id":"knowledge","type":"KNOWLEDGE",
                             "config":{
                               "knowledgeBaseIds":[11],
                               "retrievalMode":"HYBRID",
                               "queryOptimization":%s
                             }},
                            {"id":"end","type":"END","config":{}}
                          ],
                          "edges":[
                            {"id":"e1","sourceNodeId":"start","targetNodeId":"knowledge"},
                            {"id":"e2","sourceNodeId":"knowledge","targetNodeId":"end"}
                          ]
                        }
                        """
                                .formatted(queryOptimization)),
                "",
                Set.of(),
                Set.of());
    }

    /**
     * 创建包含知识检索、模型生成和结束节点的执行快照。
     *
     * @return 执行快照
     */
    private AgentExecutionSnapshot snapshotWithLlm() {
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
                            {"id":"knowledge","type":"KNOWLEDGE",
                             "config":{
                               "knowledgeBaseIds":[11],
                               "retrievalMode":"HYBRID",
                               "minimumRelevance":0.35,
                               "citationTokenBudget":1800,
                               "rerankModelConfigId":9
                             }},
                            {"id":"llm","type":"LLM",
                             "config":{"modelConfigId":7,"stream":true}},
                            {"id":"end","type":"END",
                             "config":{"outputTemplate":"{{llm.output}}"}}
                          ],
                          "edges":[
                            {"id":"e1","sourceNodeId":"start","targetNodeId":"knowledge"},
                            {"id":"e2","sourceNodeId":"knowledge","targetNodeId":"llm"},
                            {"id":"e3","sourceNodeId":"llm","targetNodeId":"end"}
                          ]
                        }
                        """),
                "",
                Set.of(),
                Set.of());
    }

    /**
     * 创建带知识兜底配置的对话执行快照。
     *
     * @param fallbackPolicy 兜底策略
     * @param fallbackMessage 兜底话术
     * @return 执行快照
     */
    private AgentExecutionSnapshot snapshotWithRouting(
            String fallbackPolicy,
            String fallbackMessage) {
        AgentExecutionSnapshot base = snapshotWithLlm();
        return new AgentExecutionSnapshot(
                base.agentId(),
                base.agentName(),
                base.description(),
                base.modelConfigId(),
                base.systemPrompt(),
                base.workflowVersion(),
                base.schemaVersion(),
                base.workflow(),
                base.skillPrompt(),
                base.knowledgeBaseIds(),
                base.toolIds(),
                base.agentType(),
                base.definitionVersion(),
                base.conversationExperience(),
                base.avatar(),
                base.generationConfiguration(),
                new AgentExecutionSnapshot.RoutingConfiguration(
                        true,
                        null,
                        fallbackPolicy,
                        fallbackMessage,
                        List.of()));
    }

    /**
     * 创建带指定上下文消息数量的简单执行快照。
     *
     * @param contextMessageCount 上下文消息数量
     * @return 执行快照
     */
    private AgentExecutionSnapshot snapshotWithContextMessageCount(int contextMessageCount) {
        AgentExecutionSnapshot base = snapshot(false);
        return new AgentExecutionSnapshot(
                base.agentId(),
                base.agentName(),
                base.description(),
                base.modelConfigId(),
                base.systemPrompt(),
                base.workflowVersion(),
                base.schemaVersion(),
                base.workflow(),
                base.skillPrompt(),
                base.knowledgeBaseIds(),
                base.toolIds(),
                base.agentType(),
                base.definitionVersion(),
                base.conversationExperience(),
                AgentExecutionSnapshot.AvatarReference.empty(),
                new AgentExecutionSnapshot.GenerationConfiguration(
                        new BigDecimal("0.3"),
                        contextMessageCount));
    }

    /**
     * 创建最近对话测试消息。
     *
     * @param role 消息角色
     * @param content 消息正文
     * @return 消息实体
     */
    private AgentMessageEntity message(String role, String content) {
        AgentMessageEntity message = new AgentMessageEntity();
        message.setRole(role);
        message.setContent(content);
        return message;
    }
}
