package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.haozgpt.module.agent.repository.AgentRunRepository;
import com.haozgpt.module.agent.repository.AgentRunRepository.AgentRunNodeRecord;
import com.haozgpt.module.agent.repository.AgentRunRepository.AgentRunRecord;
import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import tools.jackson.databind.ObjectMapper;

class AgentRunDetailServiceTest {

    @Mock
    private CurrentAdministratorApi currentAdministratorApi;

    @Mock
    private AgentRunRepository runRepository;

    private AgentRunDetailService service;

    /**
     * 创建运行详情服务和受控依赖。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new AgentRunDetailService(
                currentAdministratorApi,
                runRepository,
                new ObjectMapper());
    }

    /**
     * 验证运行详情只映射仓储提供的安全摘要和真实执行数据。
     */
    @Test
    void returnsOwnedRunWithSafeStepSummaries() {
        OffsetDateTime startedAt = OffsetDateTime.parse("2026-08-19T08:00:00Z");
        OffsetDateTime completedAt = OffsetDateTime.parse("2026-08-19T08:00:01Z");
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(7L);
        when(runRepository.findOwnedDebugRun(9L, 7L)).thenReturn(Optional.of(
                new AgentRunRecord(
                        9L,
                        3L,
                        "DRAFT",
                        6L,
                        "CONVERSATION",
                        17L,
                        "request-1",
                        "debug-session",
                        "{\"message\":\"***\"}",
                        startedAt,
                        completedAt,
                        "SUCCEEDED",
                        null,
                        "请在七天内申请退款。",
                        null,
                        null,
                        1000L)));
        when(runRepository.findNodes(9L)).thenReturn(List.of(
                new AgentRunNodeRecord(
                        9L,
                        1,
                        "conversation-knowledge",
                        "KNOWLEDGE",
                        "SUCCEEDED",
                        "{\"query\":\"如何退款？\",\"citationTokenBudget\":1800}",
                        """
                        {
                          "selectedCount":1,
                          "citations":[
                            {
                              "fileName":"产品手册.pdf",
                              "pageNumber":6,
                              "chunkNumber":3,
                              "contentPreview":"退款需要在七天内申请。"
                            }
                          ]
                        }
                        """,
                        null,
                        null,
                        startedAt,
                        completedAt,
                        120L)));

        var result = service.get(9L);

        assertThat(result.agentType()).isEqualTo("CONVERSATION");
        assertThat(result.definitionVersion()).isEqualTo(6L);
        assertThat(result.durationMs()).isEqualTo(1000L);
        assertThat(result.steps()).singleElement().satisfies(step -> {
            assertThat(step.inputSummary().path("query").asString())
                    .isEqualTo("如何退款？");
            assertThat(step.outputSummary().path("citations").get(0)
                            .path("pageNumber").asInt())
                    .isEqualTo(6);
            assertThat(step.outputSummary().toString())
                    .doesNotContain("systemPrompt")
                    .doesNotContain("apiKey");
        });
    }

    /**
     * 验证其他管理员或非调试运行统一返回不存在。
     */
    @Test
    void hidesRunWithoutOwnership() {
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(8L);
        when(runRepository.findOwnedDebugRun(9L, 8L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(9L))
                .isInstanceOf(HaozGptProblemException.class)
                .satisfies(error -> assertThat(((HaozGptProblemException) error).type())
                        .isEqualTo("agent-run-not-found"));
    }

    /**
     * 验证历史异常 JSON 不会破坏整个运行详情响应。
     */
    @Test
    void replacesMalformedHistoricalSummaryWithEmptyObject() {
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(7L);
        when(runRepository.findOwnedDebugRun(9L, 7L)).thenReturn(Optional.of(
                new AgentRunRecord(
                        9L,
                        3L,
                        "DRAFT",
                        6L,
                        "request-1",
                        "debug-session",
                        "{\"message\":\"***\"}",
                        "FAILED",
                        "knowledge",
                        null,
                        "knowledge-unavailable",
                        "知识检索失败",
                        30L)));
        when(runRepository.findNodes(9L)).thenReturn(List.of(
                new AgentRunNodeRecord(
                        9L,
                        1,
                        "knowledge",
                        "KNOWLEDGE",
                        "FAILED",
                        "{broken",
                        null,
                        "knowledge-unavailable",
                        "知识检索失败",
                        20L)));

        var result = service.get(9L);

        assertThat(result.steps()).singleElement().satisfies(step -> {
            assertThat(step.inputSummary().isObject()).isTrue();
            assertThat(step.inputSummary()).isEmpty();
            assertThat(step.outputSummary()).isEmpty();
        });
    }
}
