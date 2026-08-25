package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.ai.core.model.ChatResult;
import com.haozgpt.module.agent.repository.AgentRunRepository;
import com.haozgpt.module.agent.repository.AgentRunRepository.AgentRunRecord;
import com.haozgpt.module.agent.repository.EvaluationRepository;
import com.haozgpt.module.agent.repository.EvaluationRepository.EvaluationLease;
import com.haozgpt.module.agent.repository.EvaluationRepository.EvaluationResultRecord;
import com.haozgpt.module.agent.service.PublicationService.PublishedExecution;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class EvaluationWorkerTest {

    @Mock
    private EvaluationRepository repository;

    @Mock
    private PublicationService publicationService;

    @Mock
    private AgentRunService agentRunService;

    @Mock
    private AgentRunRepository agentRunRepository;

    @Mock
    private AgentModelInvoker modelInvoker;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private EvaluationWorker worker;

    /**
     * 创建评测 Worker 和受控依赖。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        worker = new EvaluationWorker(
                repository,
                publicationService,
                agentRunService,
                agentRunRepository,
                modelInvoker,
                new AgentRunSanitizer(objectMapper),
                objectMapper);
    }

    /**
     * 验证规则评测隔离单样本失败并继续完成其余样本。
     */
    @Test
    void isolatesFailedRuleSampleAndFinishesBatch() {
        EvaluationLease lease = lease(
                "RULE",
                null,
                objectMapper.createObjectNode());
        EvaluationResultRecord failed = result(
                41L,
                "问题一",
                "答案一");
        EvaluationResultRecord succeeded = result(
                42L,
                "问题二",
                "答案二");
        AgentExecutionSnapshot snapshot = mock(AgentExecutionSnapshot.class);
        when(repository.claimNext(any(), any(), any()))
                .thenReturn(Optional.of(lease));
        when(repository.renewLease(eq(lease), any(), any()))
                .thenReturn(true);
        when(repository.findPendingResults(lease))
                .thenReturn(List.of(failed, succeeded));
        when(repository.attachAgentRun(eq(lease), eq(42L), eq(102L)))
                .thenReturn(true);
        when(publicationService.resolvePublishedRun(3L, 5L))
                .thenReturn(new PublishedExecution(5L, snapshot));
        when(agentRunService.startPublishedDetachedRun(
                        eq(snapshot),
                        eq(5L),
                        eq("问题一"),
                        any()))
                .thenThrow(new IllegalStateException("样本执行失败"));
        when(agentRunService.startPublishedDetachedRun(
                        eq(snapshot),
                        eq(5L),
                        eq("问题二"),
                        any()))
                .thenReturn(102L);
        when(agentRunRepository.findRun(102L))
                .thenReturn(Optional.of(agentRun(102L, "答案二")));
        when(repository.failResult(eq(lease), eq(41L), any()))
                .thenReturn(true);
        when(repository.completeResult(
                        eq(lease),
                        eq(42L),
                        eq("答案二"),
                        eq(102L),
                        eq(BigDecimal.ONE),
                        isNull(),
                        any()))
                .thenReturn(true);
        when(repository.finishRun(lease)).thenReturn(true);

        worker.processNext();

        verify(repository).failResult(eq(lease), eq(41L), any());
        verify(repository).completeResult(
                eq(lease),
                eq(42L),
                eq("答案二"),
                eq(102L),
                eq(BigDecimal.ONE),
                isNull(),
                any());
        verify(repository).finishRun(lease);
    }

    /**
     * 验证 LLM 评测复用模型调用器并保存独立分数和脱敏证据。
     */
    @Test
    void storesLlmScoreAndSanitizedEvidence() {
        EvaluationLease lease = lease(
                "LLM",
                88L,
                objectMapper.createObjectNode().put("prompt", "严格评分"));
        EvaluationResultRecord result = result(
                41L,
                "如何退款？",
                "在订单页退款");
        AgentExecutionSnapshot snapshot = mock(AgentExecutionSnapshot.class);
        when(repository.claimNext(any(), any(), any()))
                .thenReturn(Optional.of(lease));
        when(repository.renewLease(eq(lease), any(), any()))
                .thenReturn(true);
        when(repository.findPendingResults(lease))
                .thenReturn(List.of(result));
        when(repository.attachAgentRun(eq(lease), eq(41L), eq(101L)))
                .thenReturn(true);
        when(publicationService.resolvePublishedRun(3L, 5L))
                .thenReturn(new PublishedExecution(5L, snapshot));
        when(agentRunService.startPublishedDetachedRun(
                        eq(snapshot),
                        eq(5L),
                        eq("如何退款？"),
                        any()))
                .thenReturn(101L);
        when(agentRunRepository.findRun(101L))
                .thenReturn(Optional.of(agentRun(
                        101L,
                        "在订单页申请退款")));
        when(modelInvoker.chat(eq(88L), any(), any(), any(), any()))
                .thenReturn(new ChatResult(
                        """
                        {"score":0.75,"reason":"Authorization=Bearer secret-token"}
                        """));
        when(repository.completeResult(
                        eq(lease),
                        eq(41L),
                        eq("在订单页申请退款"),
                        eq(101L),
                        isNull(),
                        eq(new BigDecimal("0.75")),
                        any()))
                .thenReturn(true);
        when(repository.finishRun(lease)).thenReturn(true);

        worker.processNext();

        ArgumentCaptor<JsonNode> evidence =
                ArgumentCaptor.forClass(JsonNode.class);
        verify(repository).completeResult(
                eq(lease),
                eq(41L),
                eq("在订单页申请退款"),
                eq(101L),
                isNull(),
                eq(new BigDecimal("0.75")),
                evidence.capture());
        assertThat(evidence.getValue().toString())
                .doesNotContain("secret-token")
                .contains("***");
    }

    /**
     * 创建评测租约。
     *
     * @param type 评测方式
     * @param evaluatorModelId 评测模型
     * @param config 评测配置
     * @return 评测租约
     */
    private EvaluationLease lease(
            String type,
            Long evaluatorModelId,
            JsonNode config) {
        return new EvaluationLease(
                31L,
                3L,
                91L,
                5L,
                type,
                evaluatorModelId,
                config,
                1,
                "worker-a",
                OffsetDateTime.parse("2026-08-21T09:00:00Z"));
    }

    /**
     * 创建待评测结果。
     *
     * @param resultId 结果主键
     * @param question 问题
     * @param expectedAnswer 期望答案
     * @return 评测结果
     */
    private EvaluationResultRecord result(
            long resultId,
            String question,
            String expectedAnswer) {
        var snapshot = objectMapper.createObjectNode()
                .put("question", question)
                .put("expectedAnswer", expectedAnswer);
        snapshot.set(
                "knowledgeScope",
                objectMapper.createObjectNode());
        snapshot.set("tags", objectMapper.createArrayNode());
        OffsetDateTime now = OffsetDateTime.parse("2026-08-21T08:00:00Z");
        return new EvaluationResultRecord(
                resultId,
                31L,
                resultId + 100,
                snapshot,
                "PENDING",
                null,
                null,
                null,
                null,
                null,
                null,
                objectMapper.createObjectNode(),
                null,
                null,
                null,
                now,
                now);
    }

    /**
     * 创建成功 Agent 运行。
     *
     * @param runId Agent 运行主键
     * @param answer 最终回答
     * @return Agent 运行
     */
    private AgentRunRecord agentRun(long runId, String answer) {
        return new AgentRunRecord(
                runId,
                3L,
                "PUBLISHED",
                5L,
                "request-" + runId,
                null,
                "{}",
                "SUCCEEDED",
                null,
                answer,
                null,
                null,
                100L);
    }
}
