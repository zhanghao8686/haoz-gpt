package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.agent.repository.ToolCallRepository;
import com.haozgpt.module.agent.repository.ToolCallRepository.ConfirmationResolution;
import com.haozgpt.module.agent.service.AgentExecutionSnapshot.ToolBindingConfiguration;
import com.haozgpt.module.agent.service.ToolCallService.ToolCallEvent;
import com.haozgpt.module.agent.service.ToolCallService.ToolExecutionRequest;
import com.haozgpt.module.agent.service.ToolSkillService.ToolExecutionDefinition;
import com.haozgpt.module.agent.tool.HttpToolResponseException;
import com.haozgpt.module.agent.tool.PlatformToolHandler.ToolExecutionResult;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;

class ToolCallServiceTest {

    @Mock
    private ToolCallRepository repository;

    @Mock
    private ToolSkillService toolSkillService;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ToolCallService service;

    /**
     * 创建工具确认服务测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new ToolCallService(
                repository,
                toolSkillService,
                new AgentRunSanitizer(objectMapper),
                objectMapper,
                Duration.ofSeconds(1));
        when(toolSkillService.prepareAuthorizedTool(21L, Set.of(21L)))
                .thenReturn(toolDefinition());
        when(repository.create(any())).thenReturn(9L);
        when(repository.markRunning(9L)).thenReturn(true);
        when(toolSkillService.executePreparedTool(any(), any()))
                .thenReturn(ToolExecutionResult.http(
                        200,
                        objectMapper.createObjectNode().put("ok", true)));
    }

    /**
     * 验证需要确认的工具在同意前不会执行，同意后只执行一次。
     */
    @Test
    void waitsForApprovalAndExecutesOnlyOnce() throws Exception {
        List<ToolCallEvent> events = new CopyOnWriteArrayList<>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<ToolExecutionResult> execution = executor.submit(
                    () -> service.execute(request("EACH_CALL"), events::add));

            verify(repository, timeout(1000)).create(any());
            assertThat(events).singleElement()
                    .extracting(ToolCallEvent::eventType)
                    .isEqualTo("tool_confirmation_required");
            verify(toolSkillService, never()).executePreparedTool(any(), any());

            String token = events.getFirst().confirmationToken();
            when(repository.resolveConfirmation(
                            eq(9L),
                            any(),
                            eq("APPROVE"),
                            any()))
                    .thenReturn(new ConfirmationResolution(
                            9L,
                            "APPROVED",
                            "PENDING",
                            true));

            service.confirm(9L, token, "APPROVE");
            service.confirm(9L, token, "APPROVE");

            assertThat(execution.get()).isEqualTo(
                    ToolExecutionResult.http(
                            200,
                            objectMapper.createObjectNode().put("ok", true)));
            verify(toolSkillService).executePreparedTool(
                    any(),
                    eq(Map.of("message", "查询订单")));
            verify(repository).markSucceeded(
                    eq(9L),
                    eq(200),
                    any(),
                    anyLong());
            assertThat(events).extracting(ToolCallEvent::eventType)
                    .containsExactly(
                            "tool_confirmation_required",
                            "tool_confirmation_resolved");
        }
    }

    /**
     * 验证拒绝确认后工具不会执行并保存拒绝终态。
     */
    @Test
    void rejectsConfirmationWithoutExecutingTool() throws Exception {
        List<ToolCallEvent> events = new CopyOnWriteArrayList<>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<ToolExecutionResult> execution = executor.submit(
                    () -> service.execute(request("EACH_CALL"), events::add));
            verify(repository, timeout(1000)).create(any());
            String token = events.getFirst().confirmationToken();
            when(repository.resolveConfirmation(
                            eq(9L),
                            any(),
                            eq("REJECT"),
                            any()))
                    .thenReturn(new ConfirmationResolution(
                            9L,
                            "REJECTED",
                            "REJECTED",
                            true));

            service.confirm(9L, token, "REJECT");

            assertThatThrownBy(execution::get)
                    .hasRootCauseInstanceOf(HaozGptProblemException.class)
                    .hasRootCauseMessage("用户已拒绝工具调用");
            verify(toolSkillService, never()).executePreparedTool(any(), any());
        }
    }

    /**
     * 验证 SSRF 安全策略拒绝也会保存 BLOCKED 审计。
     */
    @Test
    void auditsSsrfRejectionAsBlocked() {
        when(toolSkillService.executePreparedTool(any(), any()))
                .thenThrow(new HaozGptProblemException(
                        HttpStatus.UNPROCESSABLE_CONTENT,
                        "http-tool-target-rejected",
                        "HTTP 工具目标被拒绝",
                        "目标地址不允许访问"));

        assertThatThrownBy(() -> service.execute(request("NONE"), event -> {
        }))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessageContaining("目标地址不允许访问");

        verify(repository).markFailed(
                eq(9L),
                eq("BLOCKED"),
                eq(null),
                eq("http-tool-target-rejected"),
                any(),
                anyLong());
    }

    /**
     * 验证 HTTP 非成功响应会保存真实状态并继续返回稳定业务错误。
     */
    @Test
    void auditsNonSuccessHttpStatus() {
        HaozGptProblemException problem = new HaozGptProblemException(
                HttpStatus.BAD_GATEWAY,
                "http-tool-execution-failed",
                "HTTP 工具执行失败",
                "HTTP 工具返回非成功状态");
        HttpToolResponseException responseException = mock(HttpToolResponseException.class);
        when(responseException.httpStatus()).thenReturn(422);
        when(responseException.problem()).thenReturn(problem);
        when(toolSkillService.executePreparedTool(any(), any()))
                .thenThrow(responseException);

        assertThatThrownBy(() -> service.execute(request("NONE"), event -> {
        }))
                .isSameAs(problem);

        verify(repository).markFailed(
                eq(9L),
                eq("ALLOWED"),
                eq(422),
                eq("http-tool-execution-failed"),
                any(),
                anyLong());
    }

    /**
     * 验证确认超时后工具不执行并保存过期终态。
     */
    @Test
    void expiresConfirmationWithoutExecutingTool() {
        ToolCallService expiringService = new ToolCallService(
                repository,
                toolSkillService,
                new AgentRunSanitizer(objectMapper),
                objectMapper,
                Duration.ofMillis(20));
        List<ToolCallEvent> events = new CopyOnWriteArrayList<>();

        assertThatThrownBy(() -> expiringService.execute(
                        request("EACH_CALL"),
                        events::add))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessage("工具确认已过期");

        verify(repository).markExpired(9L);
        verify(toolSkillService, never()).executePreparedTool(any(), any());
        assertThat(events).extracting(ToolCallEvent::eventType)
                .containsExactly(
                        "tool_confirmation_required",
                        "tool_confirmation_resolved");
        assertThat(events.getLast().status()).isEqualTo("EXPIRED");
    }

    /**
     * 验证等待确认的运行被中断后保存取消终态且不执行工具。
     */
    @Test
    void cancelsInterruptedConfirmationWithoutExecutingTool() throws Exception {
        List<ToolCallEvent> events = new CopyOnWriteArrayList<>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<ToolExecutionResult> execution = executor.submit(
                    () -> service.execute(request("EACH_CALL"), events::add));
            verify(repository, timeout(1000)).create(any());

            execution.cancel(true);

            verify(repository, timeout(1000)).markCancelled(9L);
            verify(toolSkillService, never()).executePreparedTool(any(), any());
            assertThat(events).extracting(ToolCallEvent::eventType)
                    .containsExactly(
                            "tool_confirmation_required",
                            "tool_confirmation_resolved");
            assertThat(events.getLast().status()).isEqualTo("CANCELLED");
        }
    }

    /**
     * 创建最小工具执行请求。
     *
     * @param confirmationPolicy 有效确认策略
     * @return 工具执行请求
     */
    private ToolExecutionRequest request(String confirmationPolicy) {
        return new ToolExecutionRequest(
                3L,
                "tool-node",
                5L,
                "request-1",
                "trace-1",
                21L,
                Set.of(21L),
                new ToolBindingConfiguration(
                        21L,
                        "订单查询",
                        "BUSINESS_API",
                        "HIGH",
                        confirmationPolicy,
                        0),
                Map.of("message", "查询订单"));
    }

    /**
     * 创建测试工具执行定义。
     *
     * @return 工具执行定义
     */
    private ToolExecutionDefinition toolDefinition() {
        return new ToolExecutionDefinition(
                21L,
                "订单查询",
                "BUSINESS_API",
                "order_query",
                "HIGH");
    }
}
