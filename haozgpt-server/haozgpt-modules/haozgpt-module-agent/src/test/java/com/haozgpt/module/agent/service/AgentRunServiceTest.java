package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.ai.core.model.ChatResult;
import com.haozgpt.module.agent.repository.AgentRunRepository;
import com.haozgpt.module.agent.repository.entity.AgentMessageEntity;
import com.haozgpt.module.agent.repository.mapper.AgentConversationMapper;
import com.haozgpt.module.agent.repository.mapper.AgentMessageMapper;
import com.haozgpt.module.agent.workflow.WorkflowExecutor;
import com.haozgpt.module.agent.workflow.WorkflowExecutor.WorkflowExecutionException;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.Citation;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.SearchRequest;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.SearchResult;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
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
        service = new AgentRunService(
                agentDraftService,
                runRepository,
                conversationMapper,
                messageMapper,
                completionService,
                modelInvoker,
                knowledgeRetrievalApi,
                toolSkillService,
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
