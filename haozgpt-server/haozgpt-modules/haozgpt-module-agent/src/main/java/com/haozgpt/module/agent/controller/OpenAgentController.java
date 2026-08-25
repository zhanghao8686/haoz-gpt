package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.repository.ToolCallRepository.ConfirmationResolution;
import com.haozgpt.module.agent.service.OpenAgentService;
import com.haozgpt.module.agent.service.OpenAgentService.CancellationView;
import com.haozgpt.module.agent.service.OpenAgentService.MessageView;
import com.haozgpt.module.agent.service.OpenAgentService.RunAnswerView;
import com.haozgpt.module.agent.service.FeedbackService.FeedbackCommand;
import com.haozgpt.module.agent.service.ToolCallService;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiRequestContext;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiResourceType;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiScope;
import com.haozgpt.module.system.api.OpenApiIdempotencyApi;
import com.haozgpt.module.system.api.OpenApiIdempotencyApi.IdempotencyDecision;
import com.haozgpt.web.error.HaozGptProblemException;
import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Tag(name = "Agent 开放 API")
@RestController
public class OpenAgentController {

    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";
    private static final String IDEMPOTENCY_RESPONSE_BODY = "responseBody";

    private final OpenAgentService service;
    private final ToolCallService toolCallService;
    private final OpenApiAuthorizationApi authorizationApi;
    private final OpenApiIdempotencyApi idempotencyApi;

    /**
     * 创建 Agent 开放接口。
     *
     * @param service 开放 Agent 服务
     * @param toolCallService 工具调用服务
     * @param authorizationApi 开放认证接口
     * @param idempotencyApi 开放幂等接口
     */
    public OpenAgentController(
            OpenAgentService service,
            ToolCallService toolCallService,
            OpenApiAuthorizationApi authorizationApi,
            OpenApiIdempotencyApi idempotencyApi) {
        this.service = service;
        this.toolCallService = toolCallService;
        this.authorizationApi = authorizationApi;
        this.idempotencyApi = idempotencyApi;
    }

    /**
     * 创建由当前 API Key 独占的 Agent 会话。
     *
     * @param agentId Agent 主键
     * @param command 会话参数
     * @param idempotencyKey 幂等键
     * @param request HTTP 请求
     * @return 会话结果
     */
    @Operation(summary = "创建 Agent 会话")
    @PostMapping("/api/open/v1/agents/{agentId}/conversations")
    public ResponseEntity<?> createConversation(
            @PathVariable("agentId") long agentId,
            @Valid @RequestBody ConversationRequest command,
            @RequestHeader(IDEMPOTENCY_HEADER) String idempotencyKey,
            HttpServletRequest request) {
        OpenApiRequestContext context = authorizationApi.authorize(
                request,
                OpenApiScope.AGENT_CHAT,
                OpenApiResourceType.AGENT,
                agentId);
        IdempotencyDecision decision = idempotencyApi.begin(
                context,
                "agent-conversation-create",
                idempotencyKey,
                command,
                OffsetDateTime.now(ZoneOffset.UTC).plusHours(24));
        if (decision.replay()) {
            return replay(decision);
        }
        return executeIdempotently(
                decision,
                HttpStatus.CREATED,
                "AGENT_CONVERSATION",
                () -> service.createConversation(
                        agentId,
                        context.apiKeyId(),
                        command.externalConversationId(),
                        command.title()),
                conversation -> String.valueOf(conversation.id()));
    }

    /**
     * 查询当前 API Key 拥有的会话消息。
     *
     * @param conversationId 会话主键
     * @param request HTTP 请求
     * @return 消息列表
     */
    @Operation(summary = "查询 Agent 会话消息")
    @GetMapping("/api/open/v1/conversations/{conversationId}/messages")
    public List<MessageView> listMessages(
            @PathVariable("conversationId") long conversationId,
            HttpServletRequest request) {
        OpenApiRequestContext context = authorizationApi.authorize(
                request,
                OpenApiScope.CONVERSATION_READ,
                OpenApiResourceType.NONE,
                null);
        return service.listMessages(conversationId, context.apiKeyId());
    }

    /**
     * 启动 Agent 会话并返回完整 JSON 回答。
     *
     * @param agentId Agent 主键
     * @param conversationId 会话主键
     * @param command 问答参数
     * @param requestId 请求标识
     * @param request HTTP 请求
     * @return 完整回答
     */
    @Operation(summary = "以 JSON 运行 Agent 会话")
    @PostMapping(
            path = "/api/open/v1/agents/{agentId}/conversations/{conversationId}/runs",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public RunAnswerView startJsonRun(
            @PathVariable("agentId") long agentId,
            @PathVariable("conversationId") long conversationId,
            @Valid @RequestBody RunRequest command,
            @RequestHeader(
                    name = HaozGptRequestIdFilter.REQUEST_ID_HEADER,
                    required = false) String requestId,
            HttpServletRequest request) {
        OpenApiRequestContext context = authorizationApi.authorize(
                request,
                OpenApiScope.AGENT_CHAT,
                OpenApiResourceType.AGENT,
                agentId);
        return service.startJsonRun(
                agentId,
                conversationId,
                context.apiKeyId(),
                command.message(),
                HaozGptRequestIdFilter.currentRequestId(requestId));
    }

    /**
     * 启动 Agent 会话并返回统一 SSE 事件流。
     *
     * @param agentId Agent 主键
     * @param conversationId 会话主键
     * @param command 问答参数
     * @param requestId 请求标识
     * @param request HTTP 请求
     * @return SSE 事件流
     */
    @Operation(summary = "以 SSE 运行 Agent 会话")
    @PostMapping(
            path = "/api/open/v1/agents/{agentId}/conversations/{conversationId}/runs",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter startSseRun(
            @PathVariable("agentId") long agentId,
            @PathVariable("conversationId") long conversationId,
            @Valid @RequestBody RunRequest command,
            @RequestHeader(
                    name = HaozGptRequestIdFilter.REQUEST_ID_HEADER,
                    required = false) String requestId,
            HttpServletRequest request) {
        OpenApiRequestContext context = authorizationApi.authorize(
                request,
                OpenApiScope.AGENT_CHAT,
                OpenApiResourceType.AGENT,
                agentId);
        return service.startSseRun(
                agentId,
                conversationId,
                context.apiKeyId(),
                command.message(),
                HaozGptRequestIdFilter.currentRequestId(requestId));
    }

    /**
     * 停止当前 API Key 创建的运行。
     *
     * @param agentId Agent 主键
     * @param conversationId 会话主键
     * @param runId 运行主键
     * @param request HTTP 请求
     * @return 取消状态
     */
    @Operation(summary = "停止 Agent 运行")
    @PostMapping(
            "/api/open/v1/agents/{agentId}/conversations/{conversationId}"
                    + "/runs/{runId}/stop")
    public CancellationView stopRun(
            @PathVariable("agentId") long agentId,
            @PathVariable("conversationId") long conversationId,
            @PathVariable("runId") long runId,
            HttpServletRequest request) {
        OpenApiRequestContext context = authorizationApi.authorize(
                request,
                OpenApiScope.AGENT_CHAT,
                OpenApiResourceType.AGENT,
                agentId);
        return service.stopRun(
                agentId,
                conversationId,
                runId,
                context.apiKeyId());
    }

    /**
     * 提交当前 API Key 运行产生的工具确认。
     *
     * @param toolCallId 工具调用主键
     * @param command 确认参数
     * @param request HTTP 请求
     * @return 确认结果
     */
    @Operation(summary = "确认开放工具调用")
    @PostMapping("/api/open/v1/tool-calls/{toolCallId}/confirmation")
    public ConfirmationResolution confirmToolCall(
            @PathVariable("toolCallId") long toolCallId,
            @Valid @RequestBody ToolConfirmationRequest command,
            HttpServletRequest request) {
        OpenApiRequestContext context = authorizationApi.authorize(
                request,
                OpenApiScope.TOOL_CONFIRM,
                OpenApiResourceType.NONE,
                null);
        if (!service.requireToolCallOwnership(
                toolCallId, context.apiKeyId())) {
            throw new HaozGptProblemException(
                    HttpStatus.NOT_FOUND,
                    "open-agent-resource-not-found",
                    "开放 Agent 资源不存在",
                    "工具调用不存在或不属于当前 API Key");
        }
        return toolCallService.confirm(
                toolCallId,
                command.token(),
                command.decision());
    }

    /**
     * 幂等提交当前 API Key 拥有的助手消息反馈。
     *
     * @param messageId 助手消息主键
     * @param command 反馈内容
     * @param idempotencyKey 幂等键
     * @param request HTTP 请求
     * @return 当前反馈或重放摘要
     */
    @Operation(summary = "提交开放消息反馈")
    @PutMapping("/api/open/v1/messages/{messageId}/feedback")
    public ResponseEntity<?> submitFeedback(
            @PathVariable("messageId") long messageId,
            @Valid @RequestBody FeedbackCommand command,
            @RequestHeader(IDEMPOTENCY_HEADER) String idempotencyKey,
            HttpServletRequest request) {
        OpenApiRequestContext context = authorizationApi.authorize(
                request,
                OpenApiScope.FEEDBACK_WRITE,
                OpenApiResourceType.NONE,
                null);
        IdempotencyDecision decision = idempotencyApi.begin(
                context,
                "message-feedback-upsert",
                idempotencyKey,
                Map.of(
                        "messageId", messageId,
                        "feedback", command),
                OffsetDateTime.now(ZoneOffset.UTC).plusHours(24));
        if (decision.replay()) {
            return replay(decision);
        }
        return executeIdempotently(
                decision,
                HttpStatus.OK,
                "MESSAGE_FEEDBACK",
                () -> service.submitFeedback(
                        messageId,
                        context.apiKeyId(),
                        context.agentIds(),
                        command),
                feedback -> String.valueOf(feedback.id()));
    }

    /**
     * 返回已经保存的完整幂等响应体。
     *
     * @param decision 幂等决定
     * @return 重放响应
     */
    private ResponseEntity<?> replay(IdempotencyDecision decision) {
        Object responseBody = decision.responseSummary()
                .get(IDEMPOTENCY_RESPONSE_BODY);
        return ResponseEntity.status(
                        decision.responseStatus() == null
                                ? HttpStatus.OK.value()
                                : decision.responseStatus())
                .body(responseBody == null
                        ? decision.responseSummary()
                        : responseBody);
    }

    /**
     * 执行并终结一个返回响应体的幂等写请求。
     *
     * @param decision 已领取的幂等决定
     * @param responseStatus 成功状态
     * @param resourceType 结果资源类型
     * @param operation 业务写入
     * @param resourceId 结果资源标识
     * @return 首次业务响应
     */
    private <T> ResponseEntity<?> executeIdempotently(
            IdempotencyDecision decision,
            HttpStatus responseStatus,
            String resourceType,
            Supplier<T> operation,
            Function<T, String> resourceId) {
        try {
            T responseBody = operation.get();
            idempotencyApi.complete(
                    decision.recordId(),
                    resourceType,
                    resourceId.apply(responseBody),
                    responseStatus.value(),
                    Map.of(IDEMPOTENCY_RESPONSE_BODY, responseBody));
            return ResponseEntity.status(responseStatus).body(responseBody);
        } catch (RuntimeException exception) {
            failIdempotency(decision, exception);
            throw exception;
        }
    }

    /**
     * 使用原异常信息终结失败的幂等请求。
     *
     * @param decision 已领取的幂等决定
     * @param exception 业务异常
     */
    private void failIdempotency(
            IdempotencyDecision decision,
            RuntimeException exception) {
        if (exception instanceof HaozGptProblemException problem) {
            idempotencyApi.fail(
                    decision.recordId(),
                    problem.status().value(),
                    Map.of(
                            "type", problem.type(),
                            "title", problem.title(),
                            "detail", problem.getMessage()));
            return;
        }
        idempotencyApi.fail(
                decision.recordId(),
                HttpStatus.INTERNAL_SERVER_ERROR.value(),
                Map.of(
                        "type", "open-agent-write-failed",
                        "title", "开放 Agent 写入失败",
                        "detail", "开放 Agent 写入未完成"));
    }

    public record ConversationRequest(
            @Size(max = 128) String externalConversationId,
            @Size(max = 100) String title) {
    }

    public record RunRequest(
            @NotBlank @Size(max = 20000) String message) {
    }

    public record ToolConfirmationRequest(
            @NotBlank @Size(max = 512) String token,
            @NotBlank @Size(max = 16) String decision) {
    }
}
