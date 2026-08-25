package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.repository.AgentRunRepository;
import com.haozgpt.module.agent.repository.AgentRunRepository.AgentRunRecord;
import com.haozgpt.module.agent.repository.ChannelRepository;
import com.haozgpt.module.agent.repository.ChannelRepository.ChannelMessageRecord;
import com.haozgpt.module.agent.repository.ChannelRepository.OpenApiConversationRecord;
import com.haozgpt.module.agent.repository.ToolCallRepository;
import com.haozgpt.module.agent.service.FeedbackService.FeedbackCommand;
import com.haozgpt.module.agent.service.FeedbackService.FeedbackView;
import com.haozgpt.module.agent.service.PublicationService.PublishedExecution;
import com.haozgpt.web.error.HaozGptProblemException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class OpenAgentService {

    private static final String DEFAULT_TITLE = "新对话";
    private static final long JSON_RUN_TIMEOUT_MILLIS = 300_000L;
    private static final long JSON_RUN_POLL_INTERVAL_MILLIS = 50L;
    private static final Set<String> TERMINAL_STATUSES =
            Set.of("SUCCEEDED", "FAILED", "CANCELLED");

    private final PublicationService publicationService;
    private final AgentRunService agentRunService;
    private final AgentRunRepository runRepository;
    private final ChannelRepository channelRepository;
    private final ToolCallRepository toolCallRepository;
    private final FeedbackService feedbackService;
    private final ObjectMapper objectMapper;

    /**
     * 创建开放 Agent 业务服务。
     *
     * @param publicationService 发布服务
     * @param agentRunService Agent 运行服务
     * @param runRepository 运行仓储
     * @param channelRepository 渠道与会话仓储
     * @param toolCallRepository 工具调用仓储
     * @param feedbackService 反馈服务
     * @param objectMapper JSON 编解码器
     */
    public OpenAgentService(
            PublicationService publicationService,
            AgentRunService agentRunService,
            AgentRunRepository runRepository,
            ChannelRepository channelRepository,
            ToolCallRepository toolCallRepository,
            FeedbackService feedbackService,
            ObjectMapper objectMapper) {
        this.publicationService = publicationService;
        this.agentRunService = agentRunService;
        this.runRepository = runRepository;
        this.channelRepository = channelRepository;
        this.toolCallRepository = toolCallRepository;
        this.feedbackService = feedbackService;
        this.objectMapper = objectMapper;
    }

    /**
     * 按 Agent 当前发布版本创建 API Key 独占会话。
     *
     * @param agentId Agent 主键
     * @param apiKeyId API Key 主键
     * @param externalConversationId 调用方会话标识
     * @param title 会话标题
     * @return 开放会话
     */
    public ConversationView createConversation(
            long agentId,
            long apiKeyId,
            String externalConversationId,
            String title) {
        PublishedExecution publication =
                publicationService.resolvePublishedRun(agentId);
        OpenApiConversationRecord conversation =
                channelRepository.createOpenApiConversation(
                        agentId,
                        publication.versionNo(),
                        UUID.randomUUID().toString(),
                        subjectKeyHash(apiKeyId),
                        blankToNull(externalConversationId),
                        blankToDefault(title, DEFAULT_TITLE));
        return toView(conversation);
    }

    /**
     * 查询当前 API Key 拥有的开放会话消息。
     *
     * @param conversationId 会话主键
     * @param apiKeyId API Key 主键
     * @return 消息列表
     */
    public List<MessageView> listMessages(long conversationId, long apiKeyId) {
        requireConversation(conversationId, apiKeyId);
        return channelRepository.findConversationMessages(conversationId).stream()
                .map(this::toView)
                .toList();
    }

    /**
     * 启动开放会话并返回完整 JSON 回答。
     *
     * @param agentId Agent 主键
     * @param conversationId 会话主键
     * @param apiKeyId API Key 主键
     * @param message 用户消息
     * @param requestId 请求标识
     * @return 完整运行回答
     */
    public RunAnswerView startJsonRun(
            long agentId,
            long conversationId,
            long apiKeyId,
            String message,
            String requestId) {
        OpenApiConversationRecord conversation =
                requireConversation(agentId, conversationId, apiKeyId);
        rejectRunningConversation(conversationId);
        PublishedExecution publication = publicationService.resolvePublishedRun(
                agentId,
                conversation.publicationVersion());
        long runId = agentRunService.startPublishedDetachedRun(
                publication.snapshot(),
                publication.versionNo(),
                message,
                conversation.sessionId(),
                requestId,
                conversationId,
                null,
                new AgentRunService.RunAccessContext(null, apiKeyId));
        AgentRunRecord run = awaitTerminalRun(runId);
        if ("FAILED".equals(run.status())) {
            throw new HaozGptProblemException(
                    HttpStatus.UNPROCESSABLE_CONTENT,
                    run.errorType() == null
                            ? "agent-run-failed"
                            : run.errorType(),
                    "Agent 运行失败",
                    run.errorSummary() == null
                            ? "Agent 未能完成本次回答"
                            : run.errorSummary());
        }
        ChannelMessageRecord messageRecord =
                channelRepository.findConversationMessages(conversationId).stream()
                        .filter(item -> item.runId() != null
                                && item.runId() == runId
                                && "ASSISTANT".equals(item.role()))
                        .findFirst()
                        .orElse(null);
        String answer = messageRecord == null
                ? run.finalOutput()
                : messageRecord.content();
        List<JsonNode> citations = messageRecord == null
                ? List.of()
                : readCitations(messageRecord.citationsJson());
        return new RunAnswerView(
                runId,
                conversationId,
                run.status(),
                answer == null ? "" : answer,
                citations,
                run.durationMs(),
                requestId,
                requestId);
    }

    /**
     * 启动开放会话并直接返回统一 SSE 事件流。
     *
     * @param agentId Agent 主键
     * @param conversationId 会话主键
     * @param apiKeyId API Key 主键
     * @param message 用户消息
     * @param requestId 请求标识
     * @return SSE 事件流
     */
    public SseEmitter startSseRun(
            long agentId,
            long conversationId,
            long apiKeyId,
            String message,
            String requestId) {
        OpenApiConversationRecord conversation =
                requireConversation(agentId, conversationId, apiKeyId);
        rejectRunningConversation(conversationId);
        PublishedExecution publication = publicationService.resolvePublishedRun(
                agentId,
                conversation.publicationVersion());
        return agentRunService.startPublishedRun(
                publication.snapshot(),
                publication.versionNo(),
                message,
                conversation.sessionId(),
                requestId,
                conversationId,
                null,
                new AgentRunService.RunAccessContext(null, apiKeyId));
    }

    /**
     * 请求停止当前 API Key 创建的运行。
     *
     * @param agentId Agent 主键
     * @param conversationId 会话主键
     * @param runId 运行主键
     * @param apiKeyId API Key 主键
     * @return 取消状态
     */
    public CancellationView stopRun(
            long agentId,
            long conversationId,
            long runId,
            long apiKeyId) {
        requireConversation(agentId, conversationId, apiKeyId);
        if (!runRepository.isOwnedOpenApiRun(
                runId, conversationId, agentId, apiKeyId)) {
            throw resourceNotFound("开放运行不存在或不属于当前 API Key");
        }
        if (!agentRunService.requestCancellation(runId)) {
            throw new HaozGptProblemException(
                    HttpStatus.CONFLICT,
                    "open-agent-run-not-running",
                    "回答已经结束",
                    "当前回答已经结束，不能再次停止");
        }
        return new CancellationView(runId, "CANCELLING");
    }

    /**
     * 判断工具调用是否属于当前 API Key。
     *
     * @param toolCallId 工具调用主键
     * @param apiKeyId API Key 主键
     * @return 是否属于当前 API Key
     */
    public boolean requireToolCallOwnership(long toolCallId, long apiKeyId) {
        return toolCallRepository.isOwnedByApiKey(toolCallId, apiKeyId);
    }

    /**
     * 提交当前 API Key 资源范围内的助手消息反馈。
     *
     * @param messageId 助手消息主键
     * @param apiKeyId API Key 主键
     * @param allowedAgentIds 当前 Key 允许访问的 Agent
     * @param command 反馈内容
     * @return 当前反馈
     */
    public FeedbackView submitFeedback(
            long messageId,
            long apiKeyId,
            Set<Long> allowedAgentIds,
            FeedbackCommand command) {
        return feedbackService.submitOpen(
                messageId,
                subjectKeyHash(apiKeyId),
                allowedAgentIds,
                command);
    }

    /**
     * 等待同一执行器创建的运行进入终态。
     *
     * @param runId 运行主键
     * @return 终态运行
     */
    private AgentRunRecord awaitTerminalRun(long runId) {
        long deadline = System.nanoTime()
                + JSON_RUN_TIMEOUT_MILLIS * 1_000_000L;
        while (System.nanoTime() < deadline) {
            AgentRunRecord run = runRepository.findRun(runId)
                    .orElseThrow(() -> resourceNotFound("开放运行不存在"));
            if (TERMINAL_STATUSES.contains(run.status())) {
                return run;
            }
            try {
                Thread.sleep(JSON_RUN_POLL_INTERVAL_MILLIS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                agentRunService.requestCancellation(runId);
                throw new HaozGptProblemException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "open-agent-run-interrupted",
                        "Agent 回答已中断",
                        "服务端等待 Agent 回答时被中断");
            }
        }
        agentRunService.requestCancellation(runId);
        throw new HaozGptProblemException(
                HttpStatus.GATEWAY_TIMEOUT,
                "open-agent-run-timeout",
                "Agent 回答超时",
                "Agent 未能在五分钟内完成回答");
    }

    /**
     * 校验会话属于当前 API Key。
     *
     * @param conversationId 会话主键
     * @param apiKeyId API Key 主键
     * @return 开放会话
     */
    private OpenApiConversationRecord requireConversation(
            long conversationId,
            long apiKeyId) {
        return channelRepository.findOpenApiConversation(
                        conversationId,
                        subjectKeyHash(apiKeyId))
                .orElseThrow(() -> resourceNotFound(
                        "开放会话不存在或不属于当前 API Key"));
    }

    /**
     * 校验会话同时属于指定 Agent 和 API Key。
     *
     * @param agentId Agent 主键
     * @param conversationId 会话主键
     * @param apiKeyId API Key 主键
     * @return 开放会话
     */
    private OpenApiConversationRecord requireConversation(
            long agentId,
            long conversationId,
            long apiKeyId) {
        OpenApiConversationRecord conversation =
                requireConversation(conversationId, apiKeyId);
        if (conversation.agentId() != agentId) {
            throw resourceNotFound(
                    "开放会话不存在或不属于当前 Agent");
        }
        return conversation;
    }

    /**
     * 拒绝同一会话并发创建第二次运行。
     *
     * @param conversationId 会话主键
     */
    private void rejectRunningConversation(long conversationId) {
        if (channelRepository.hasRunningRun(conversationId)) {
            throw new HaozGptProblemException(
                    HttpStatus.CONFLICT,
                    "open-agent-run-in-progress",
                    "会话正在回答",
                    "请等待当前回答完成或先停止生成");
        }
    }

    /**
     * 将会话记录转换为开放视图。
     *
     * @param conversation 会话记录
     * @return 开放会话视图
     */
    private ConversationView toView(OpenApiConversationRecord conversation) {
        return new ConversationView(
                conversation.id(),
                conversation.agentId(),
                conversation.publicationVersion(),
                conversation.sessionId(),
                conversation.title(),
                conversation.externalConversationId(),
                conversation.createdAt(),
                conversation.updatedAt());
    }

    /**
     * 将消息记录转换为开放视图。
     *
     * @param message 消息记录
     * @return 开放消息视图
     */
    private MessageView toView(ChannelMessageRecord message) {
        return new MessageView(
                message.id(),
                message.role(),
                message.content(),
                message.createdAt(),
                message.runId(),
                readCitations(message.citationsJson()),
                message.status(),
                message.requestId(),
                message.durationMs());
    }

    /**
     * 解析持久化引用数组。
     *
     * @param citationsJson 引用 JSON
     * @return 引用列表
     */
    private List<JsonNode> readCitations(String citationsJson) {
        if (citationsJson == null || citationsJson.isBlank()) {
            return List.of();
        }
        try {
            JsonNode citations = objectMapper.readTree(citationsJson);
            if (!citations.isArray()) {
                return List.of();
            }
            List<JsonNode> result = new ArrayList<>();
            citations.forEach(result::add);
            return List.copyOf(result);
        } catch (JacksonException exception) {
            throw new IllegalStateException("数据库中的消息引用无效", exception);
        }
    }

    /**
     * 计算 API Key 会话归属摘要。
     *
     * @param apiKeyId API Key 主键
     * @return SHA-256 十六进制摘要
     */
    private String subjectKeyHash(long apiKeyId) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(("api-key:" + apiKeyId)
                            .getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", exception);
        }
    }

    /**
     * 将空文本转换为空值。
     *
     * @param value 原始文本
     * @return 规范文本
     */
    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 将空文本转换为默认值。
     *
     * @param value 原始文本
     * @param fallback 默认值
     * @return 规范文本
     */
    private String blankToDefault(String value, String fallback) {
        String normalized = blankToNull(value);
        return normalized == null ? fallback : normalized;
    }

    /**
     * 创建不泄露资源归属的 404。
     *
     * @param detail 错误说明
     * @return 资源不存在异常
     */
    private HaozGptProblemException resourceNotFound(String detail) {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "open-agent-resource-not-found",
                "开放 Agent 资源不存在",
                detail);
    }

    public record ConversationView(
            long id,
            long agentId,
            long publicationVersion,
            String sessionId,
            String title,
            String externalConversationId,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record MessageView(
            long id,
            String role,
            String content,
            OffsetDateTime createdAt,
            Long runId,
            List<JsonNode> citations,
            String status,
            String requestId,
            Long durationMs) {

        /**
         * 固化引用列表，避免响应构建后被修改。
         */
        public MessageView {
            citations = citations == null ? List.of() : List.copyOf(citations);
        }
    }

    public record RunAnswerView(
            long runId,
            long conversationId,
            String status,
            String answer,
            List<JsonNode> citations,
            Long durationMs,
            String requestId,
            String traceId) {

        /**
         * 固化引用列表，避免响应构建后被修改。
         */
        public RunAnswerView {
            citations = citations == null ? List.of() : List.copyOf(citations);
        }
    }

    public record CancellationView(long runId, String status) {
    }
}
