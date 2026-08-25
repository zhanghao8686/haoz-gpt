package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.repository.ToolCallRepository;
import com.haozgpt.module.agent.repository.ToolCallRepository.ConfirmationResolution;
import com.haozgpt.module.agent.repository.ToolCallRepository.ToolCallAuditPage;
import com.haozgpt.module.agent.repository.ToolCallRepository.ToolCallAuditQuery;
import com.haozgpt.module.agent.repository.ToolCallRepository.ToolCallCreateCommand;
import com.haozgpt.module.agent.service.AgentExecutionSnapshot.ToolBindingConfiguration;
import com.haozgpt.module.agent.service.ToolSkillService.ToolExecutionDefinition;
import com.haozgpt.module.agent.tool.HttpToolResponseException;
import com.haozgpt.module.agent.tool.PlatformToolHandler.ToolExecutionResult;
import com.haozgpt.web.error.HaozGptProblemException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
public class ToolCallService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final ToolCallRepository repository;
    private final ToolSkillService toolSkillService;
    private final AgentRunSanitizer sanitizer;
    private final ObjectMapper objectMapper;
    private final Duration confirmationTimeout;
    private final Map<Long, CompletableFuture<String>> confirmationWaiters =
            new ConcurrentHashMap<>();

    /**
     * 使用默认确认期限创建工具调用服务。
     *
     * @param repository 工具调用仓储
     * @param toolSkillService 工具技能服务
     * @param sanitizer 运行脱敏器
     * @param objectMapper JSON 编解码器
     */
    @Autowired
    public ToolCallService(
            ToolCallRepository repository,
            ToolSkillService toolSkillService,
            AgentRunSanitizer sanitizer,
            ObjectMapper objectMapper) {
        this(
                repository,
                toolSkillService,
                sanitizer,
                objectMapper,
                Duration.ofMinutes(5));
    }

    /**
     * 使用明确确认期限创建可测试服务。
     *
     * @param repository 工具调用仓储
     * @param toolSkillService 工具技能服务
     * @param sanitizer 运行脱敏器
     * @param objectMapper JSON 编解码器
     * @param confirmationTimeout 确认期限
     */
    ToolCallService(
            ToolCallRepository repository,
            ToolSkillService toolSkillService,
            AgentRunSanitizer sanitizer,
            ObjectMapper objectMapper,
            Duration confirmationTimeout) {
        this.repository = repository;
        this.toolSkillService = toolSkillService;
        this.sanitizer = sanitizer;
        this.objectMapper = objectMapper;
        this.confirmationTimeout = confirmationTimeout;
    }

    /**
     * 创建审计事实，必要时等待确认，再执行一次已授权工具。
     *
     * @param request 工具执行请求
     * @param eventConsumer 工具确认事件接收器
     * @return 工具结果
     */
    public ToolExecutionResult execute(
            ToolExecutionRequest request,
            Consumer<ToolCallEvent> eventConsumer) {
        ToolExecutionDefinition definition = toolSkillService.prepareAuthorizedTool(
                request.toolId(),
                request.authorizedToolIds());
        boolean confirmationRequired =
                "EACH_CALL".equals(request.binding().confirmationPolicy());
        String token = confirmationRequired ? generateToken() : null;
        OffsetDateTime expiresAt = confirmationRequired
                ? OffsetDateTime.now(ZoneOffset.UTC).plus(confirmationTimeout)
                : null;
        long toolCallId = repository.create(new ToolCallCreateCommand(
                request.runId(),
                request.nodeId(),
                request.conversationId(),
                request.toolId(),
                request.requestId(),
                request.traceId(),
                confirmationRequired ? "WAITING_CONFIRMATION" : "PENDING",
                confirmationRequired ? "PENDING" : "NOT_REQUIRED",
                request.binding().riskLevel(),
                requestSummary(definition, request.parameters()),
                confirmationRequired ? digest(token) : null,
                expiresAt));
        if (confirmationRequired) {
            awaitConfirmation(
                    toolCallId,
                    definition,
                    request.binding(),
                    token,
                    expiresAt,
                    eventConsumer);
        }
        if (!repository.markRunning(toolCallId)) {
            throw stateConflict("工具调用已经处理，不能重复执行");
        }
        Instant startedAt = Instant.now();
        try {
            ToolExecutionResult result = toolSkillService.executePreparedTool(
                    definition,
                    request.parameters());
            repository.markSucceeded(
                    toolCallId,
                    result.httpStatus(),
                    responseSummary(result.output()),
                    elapsedMillis(startedAt));
            return result;
        } catch (RuntimeException exception) {
            RuntimeException stableException =
                    exception instanceof HttpToolResponseException responseException
                            ? responseException.problem()
                            : exception;
            String errorType = errorType(stableException);
            repository.markFailed(
                    toolCallId,
                    "http-tool-target-rejected".equals(errorType)
                            ? "BLOCKED"
                            : "ALLOWED",
                    exception instanceof HttpToolResponseException responseException
                            ? responseException.httpStatus()
                            : null,
                    errorType,
                    boundedError(stableException.getMessage()),
                    elapsedMillis(startedAt));
            throw stableException;
        }
    }

    /**
     * 使用一次性确认凭证提交同意或拒绝决定。
     *
     * @param toolCallId 工具调用主键
     * @param token 一次性确认凭证
     * @param decision 同意或拒绝
     * @return 确认结果
     */
    public ConfirmationResolution confirm(
            long toolCallId,
            String token,
            String decision) {
        if (token == null || token.isBlank()) {
            throw confirmationInvalid("确认凭证不能为空");
        }
        String normalizedDecision = decision == null
                ? ""
                : decision.trim().toUpperCase();
        if (!Set.of("APPROVE", "REJECT").contains(normalizedDecision)) {
            throw confirmationInvalid("确认决定只允许 APPROVE 或 REJECT");
        }
        ConfirmationResolution resolution;
        try {
            resolution = repository.resolveConfirmation(
                    toolCallId,
                    digest(token),
                    normalizedDecision,
                    OffsetDateTime.now(ZoneOffset.UTC));
        } catch (IllegalArgumentException exception) {
            throw confirmationInvalid("确认凭证无效或已经过期");
        }
        if (resolution.accepted()) {
            CompletableFuture<String> waiter = confirmationWaiters.get(toolCallId);
            if (waiter != null) {
                waiter.complete(resolution.confirmationStatus());
            }
        }
        return resolution;
    }

    /**
     * 按管理端筛选条件查询工具调用审计分页。
     *
     * @param query 审计筛选和分页参数
     * @return 工具调用审计分页
     */
    public ToolCallAuditPage listAudit(ToolCallAuditQuery query) {
        return repository.findAuditPage(query);
    }

    /**
     * 等待客户端处理一次性工具确认。
     *
     * @param toolCallId 工具调用主键
     * @param definition 工具定义
     * @param binding 工具绑定
     * @param token 一次性凭证
     * @param expiresAt 到期时间
     * @param eventConsumer 事件接收器
     */
    private void awaitConfirmation(
            long toolCallId,
            ToolExecutionDefinition definition,
            ToolBindingConfiguration binding,
            String token,
            OffsetDateTime expiresAt,
            Consumer<ToolCallEvent> eventConsumer) {
        CompletableFuture<String> waiter = new CompletableFuture<>();
        confirmationWaiters.put(toolCallId, waiter);
        String status;
        try {
            eventConsumer.accept(new ToolCallEvent(
                    "tool_confirmation_required",
                    toolCallId,
                    definition.toolName(),
                    binding.riskLevel(),
                    "工具需要人工确认后才能执行",
                    expiresAt,
                    token,
                    null,
                    "PENDING"));
            status = waiter.get(
                    confirmationTimeout.toMillis(),
                    TimeUnit.MILLISECONDS);
        } catch (TimeoutException exception) {
            repository.markExpired(toolCallId);
            eventConsumer.accept(resolvedEvent(toolCallId, "EXPIRED"));
            throw confirmationInvalid("工具确认已过期");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            repository.markCancelled(toolCallId);
            eventConsumer.accept(resolvedEvent(toolCallId, "CANCELLED"));
            throw confirmationInvalid("工具确认已取消");
        } catch (java.util.concurrent.ExecutionException exception) {
            throw new IllegalStateException("工具确认等待失败", exception);
        } finally {
            confirmationWaiters.remove(toolCallId);
        }
        eventConsumer.accept(resolvedEvent(toolCallId, status));
        if (!"APPROVED".equals(status)) {
            throw confirmationInvalid(
                    "REJECTED".equals(status)
                            ? "用户已拒绝工具调用"
                            : "工具确认未通过");
        }
    }

    /**
     * 创建不包含确认凭证的处理结果事件。
     *
     * @param toolCallId 工具调用主键
     * @param status 确认状态
     * @return 确认结果事件
     */
    private ToolCallEvent resolvedEvent(long toolCallId, String status) {
        return new ToolCallEvent(
                "tool_confirmation_resolved",
                toolCallId,
                null,
                null,
                null,
                null,
                null,
                "APPROVED".equals(status) ? "APPROVE" : status,
                status);
    }

    /**
     * 创建脱敏工具请求摘要。
     *
     * @param definition 工具定义
     * @param parameters 调用参数
     * @return JSON 摘要
     */
    private String requestSummary(
            ToolExecutionDefinition definition,
            Map<String, Object> parameters) {
        ObjectNode summary = objectMapper.createObjectNode()
                .put("toolName", definition.toolName())
                .put("toolType", definition.toolType());
        summary.set(
                "parameters",
                sanitizer.sanitize(objectMapper.valueToTree(parameters)));
        return writeJson(summary);
    }

    /**
     * 创建脱敏工具响应摘要对象。
     *
     * @param output 工具输出
     * @return JSON 摘要
     */
    private String responseSummary(JsonNode output) {
        ObjectNode summary = objectMapper.createObjectNode();
        summary.set("output", sanitizer.sanitize(output));
        return writeJson(summary);
    }

    /**
     * 序列化审计摘要。
     *
     * @param value JSON 值
     * @return JSON 文本
     */
    private String writeJson(JsonNode value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("工具审计摘要无法保存", exception);
        }
    }

    /**
     * 生成一次性确认凭证。
     *
     * @return 凭证明文
     */
    private String generateToken() {
        byte[] randomBytes = new byte[32];
        SECURE_RANDOM.nextBytes(randomBytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
    }

    /**
     * 计算确认凭证 SHA-256 摘要。
     *
     * @param token 凭证明文
     * @return 十六进制摘要
     */
    private String digest(String token) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256")
                            .digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", exception);
        }
    }

    /**
     * 返回稳定工具错误类型。
     *
     * @param exception 原始异常
     * @return 错误类型
     */
    private String errorType(RuntimeException exception) {
        return exception instanceof HaozGptProblemException problem
                ? problem.type()
                : "platform-tool-execution-failed";
    }

    /**
     * 脱敏并限制工具错误摘要长度。
     *
     * @param message 原始错误
     * @return 安全错误摘要
     */
    private String boundedError(String message) {
        String sanitized = sanitizer.sanitizeText(
                message == null ? "工具执行失败" : message);
        return sanitized.length() <= 512 ? sanitized : sanitized.substring(0, 512);
    }

    /**
     * 计算工具执行耗时。
     *
     * @param startedAt 开始时间
     * @return 毫秒耗时
     */
    private long elapsedMillis(Instant startedAt) {
        return Math.max(0L, Duration.between(startedAt, Instant.now()).toMillis());
    }

    /**
     * 创建确认输入错误。
     *
     * @param detail 错误说明
     * @return 确认错误
     */
    private HaozGptProblemException confirmationInvalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "tool-confirmation-invalid",
                "工具确认无效",
                detail);
    }

    /**
     * 创建工具状态冲突错误。
     *
     * @param detail 错误说明
     * @return 状态冲突
     */
    private HaozGptProblemException stateConflict(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "tool-call-state-conflict",
                "工具调用状态冲突",
                detail);
    }

    public record ToolExecutionRequest(
            long runId,
            String nodeId,
            Long conversationId,
            String requestId,
            String traceId,
            long toolId,
            Set<Long> authorizedToolIds,
            ToolBindingConfiguration binding,
            Map<String, Object> parameters) {

        /**
         * 固化调用集合和参数。
         */
        public ToolExecutionRequest {
            authorizedToolIds = Set.copyOf(authorizedToolIds);
            parameters = parameters == null ? Map.of() : Map.copyOf(parameters);
        }
    }

    public record ToolCallEvent(
            String eventType,
            long toolCallId,
            String toolName,
            String riskLevel,
            String summary,
            OffsetDateTime expiresAt,
            String confirmationToken,
            String decision,
            String status) {
    }
}
