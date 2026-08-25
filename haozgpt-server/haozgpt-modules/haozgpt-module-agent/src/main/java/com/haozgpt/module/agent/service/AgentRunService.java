package com.haozgpt.module.agent.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.haozgpt.ai.core.model.ChatResult;
import com.haozgpt.ai.core.model.ChatMessage;
import com.haozgpt.module.agent.repository.AgentRunRepository;
import com.haozgpt.module.agent.repository.AgentRunRepository.KnowledgeUsageRecord;
import com.haozgpt.module.agent.repository.entity.AgentMessageEntity;
import com.haozgpt.module.agent.repository.mapper.AgentConversationMapper;
import com.haozgpt.module.agent.repository.mapper.AgentMessageMapper;
import com.haozgpt.module.agent.service.AgentExecutionSnapshot.ToolBindingConfiguration;
import com.haozgpt.module.agent.service.IntentRoutingService.IntentDecision;
import com.haozgpt.module.agent.service.ToolCallService.ToolCallEvent;
import com.haozgpt.module.agent.service.ToolCallService.ToolExecutionRequest;
import com.haozgpt.module.agent.tool.PlatformToolHandler.ToolExecutionResult;
import com.haozgpt.module.agent.workflow.WorkflowExecutor;
import com.haozgpt.module.agent.workflow.WorkflowExecutor.NodeContext;
import com.haozgpt.module.agent.workflow.WorkflowExecutor.NodeResult;
import com.haozgpt.module.agent.workflow.WorkflowExecutor.WorkflowEvent;
import com.haozgpt.module.agent.workflow.WorkflowExecutor.WorkflowExecutionException;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.Citation;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.KnowledgeBasePolicy;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.KnowledgeBaseUsage;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.KnowledgeFilter;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.SearchRequest;
import com.haozgpt.module.knowledge.api.KnowledgeRetrievalApi.SearchResult;
import com.haozgpt.web.error.HaozGptProblemException;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Service
public class AgentRunService {

    private static final int CITATION_PREVIEW_MAX_CHARACTERS = 500;

    private static final long SSE_TIMEOUT_MILLIS = Duration.ofMinutes(11).toMillis();
    private static final int MAX_MESSAGE_CHARACTERS = 20000;
    private static final Pattern TEMPLATE_VARIABLE =
            Pattern.compile("\\{\\{([A-Za-z0-9_.-]+)}}");
    private static final Logger LOGGER = LoggerFactory.getLogger(AgentRunService.class);

    private final AgentDraftService agentDraftService;
    private final AgentRunRepository runRepository;
    private final AgentConversationMapper conversationMapper;
    private final AgentMessageMapper messageMapper;
    private final AgentRunCompletionService completionService;
    private final AgentModelInvoker modelInvoker;
    private final KnowledgeRetrievalApi knowledgeRetrievalApi;
    private final ToolSkillService toolSkillService;
    private final ToolCallService toolCallService;
    private final IntentRoutingService intentRoutingService;
    private final CustomerServiceService customerServiceService;
    private final WorkflowExecutor workflowExecutor;
    private final ExecutorService agentRunExecutor;
    private final AgentRunSanitizer sanitizer;
    private final ObjectMapper objectMapper;
    private final ConcurrentMap<Long, AtomicBoolean> cancellationSignals =
            new ConcurrentHashMap<>();
    private final ConcurrentMap<Long, Thread> activeRunThreads =
            new ConcurrentHashMap<>();

    /**
     * 创建 Agent 运行服务。
     *
     * @param agentDraftService Agent 草稿服务
     * @param runRepository 运行记录仓储
     * @param conversationMapper 会话 Mapper
     * @param messageMapper 消息 Mapper
     * @param completionService 运行终结服务
     * @param modelInvoker 模型调用器
     * @param knowledgeRetrievalApi 知识检索接口
     * @param toolSkillService 工具技能服务
     * @param toolCallService 工具确认和审计服务
     * @param intentRoutingService 意图路由服务
     * @param customerServiceService 人工客服服务
     * @param workflowExecutor 工作流执行器
     * @param agentRunExecutor 后台运行执行器
     * @param sanitizer 运行数据脱敏器
     * @param objectMapper JSON 编解码器
     */
    public AgentRunService(
            AgentDraftService agentDraftService,
            AgentRunRepository runRepository,
            AgentConversationMapper conversationMapper,
            AgentMessageMapper messageMapper,
            AgentRunCompletionService completionService,
            AgentModelInvoker modelInvoker,
            KnowledgeRetrievalApi knowledgeRetrievalApi,
            ToolSkillService toolSkillService,
            ToolCallService toolCallService,
            IntentRoutingService intentRoutingService,
            CustomerServiceService customerServiceService,
            WorkflowExecutor workflowExecutor,
            @Qualifier("agentRunExecutor")
            ExecutorService agentRunExecutor,
            AgentRunSanitizer sanitizer,
            ObjectMapper objectMapper) {
        this.agentDraftService = agentDraftService;
        this.runRepository = runRepository;
        this.conversationMapper = conversationMapper;
        this.messageMapper = messageMapper;
        this.completionService = completionService;
        this.modelInvoker = modelInvoker;
        this.knowledgeRetrievalApi = knowledgeRetrievalApi;
        this.toolSkillService = toolSkillService;
        this.toolCallService = toolCallService;
        this.intentRoutingService = intentRoutingService;
        this.customerServiceService = customerServiceService;
        this.workflowExecutor = workflowExecutor;
        this.agentRunExecutor = agentRunExecutor;
        this.sanitizer = sanitizer;
        this.objectMapper = objectMapper;
    }

    /**
     * 校验当前草稿、创建运行记录并立即返回 SSE 调试流。
     *
     * @param agentId Agent 主键
     * @param message 用户消息
     * @param sessionId 可选会话标识
     * @param requestId 请求标识
     * @return SSE 发送器
     */
    public SseEmitter startDebugRun(
            long agentId,
            String message,
            String sessionId,
            String requestId) {
        agentDraftService.requireEnabled(agentId);
        AgentExecutionSnapshot snapshot = agentDraftService.prepareDraftRun(agentId);
        return startRun(
                snapshot,
                "DRAFT",
                snapshot.workflowVersion(),
                message,
                sessionId,
                requestId,
                null,
                null,
                null);
    }

    /**
     * 使用持久化调试会话启动当前草稿运行。
     *
     * @param agentId Agent 主键
     * @param conversationId 调试会话主键
     * @param message 用户消息
     * @param sessionId 服务端会话标识
     * @param requestId 请求标识
     * @return SSE 发送器
     */
    public SseEmitter startDebugConversationRun(
            long agentId,
            long conversationId,
            String message,
            String sessionId,
            String requestId) {
        agentDraftService.requireEnabled(agentId);
        AgentExecutionSnapshot snapshot = agentDraftService.prepareDraftRun(agentId);
        return startDebugConversationRun(
                snapshot,
                conversationId,
                message,
                sessionId,
                requestId);
    }

    /**
     * 使用已准备的草稿快照启动持久化调试会话，保证版本记录与实际执行一致。
     *
     * @param snapshot 已校验的草稿执行快照
     * @param conversationId 调试会话主键
     * @param message 用户消息
     * @param sessionId 服务端会话标识
     * @param requestId 请求标识
     * @return SSE 发送器
     */
    public SseEmitter startDebugConversationRun(
            AgentExecutionSnapshot snapshot,
            long conversationId,
            String message,
            String sessionId,
            String requestId) {
        return startRun(
                snapshot,
                "DRAFT",
                snapshot.definitionVersion(),
                message,
                sessionId,
                requestId,
                conversationId,
                null,
                null);
    }

    /**
     * 创建已发布版本运行记录并立即返回 SSE 事件流。
     *
     * @param snapshot 不可变发布快照
     * @param publicationVersion 发布版本号
     * @param message 用户消息
     * @param sessionId 可选会话标识
     * @param requestId 请求标识
     * @return SSE 发送器
     */
    public SseEmitter startPublishedRun(
            AgentExecutionSnapshot snapshot,
            long publicationVersion,
            String message,
            String sessionId,
            String requestId) {
        return startRun(
                snapshot,
                "PUBLISHED",
                publicationVersion,
                message,
                sessionId,
                requestId,
                null,
                null,
                null);
    }

    /**
     * 使用渠道限定的知识库子集创建已发布版本运行。
     *
     * @param snapshot 不可变发布快照
     * @param publicationVersion 发布版本号
     * @param message 用户消息
     * @param sessionId 可选会话标识
     * @param requestId 请求标识
     * @param allowedKnowledgeBaseIds 渠道允许使用的知识库主键
     * @return SSE 发送器
     */
    public SseEmitter startPublishedRun(
            AgentExecutionSnapshot snapshot,
            long publicationVersion,
            String message,
            String sessionId,
            String requestId,
            Set<Long> allowedKnowledgeBaseIds) {
        return startRun(
                snapshot,
                "PUBLISHED",
                publicationVersion,
                message,
                sessionId,
                requestId,
                null,
                allowedKnowledgeBaseIds,
                null);
    }

    /**
     * 使用已经过所有权校验的门户会话启动固定发布版本运行。
     *
     * @param snapshot 不可变发布快照
     * @param publicationVersion 发布版本号
     * @param message 用户消息
     * @param sessionId 服务端会话标识
     * @param requestId 请求标识
     * @param conversationId 门户会话主键
     * @return SSE 发送器
     */
    public SseEmitter startPublishedRun(
            AgentExecutionSnapshot snapshot,
            long publicationVersion,
            String message,
            String sessionId,
            String requestId,
            long conversationId) {
        return startRun(
                snapshot,
                "PUBLISHED",
                publicationVersion,
                message,
                sessionId,
                requestId,
                conversationId,
                null,
                null);
    }

    /**
     * 使用固定会话和渠道知识库子集创建已发布版本运行。
     *
     * @param snapshot 不可变发布快照
     * @param publicationVersion 发布版本号
     * @param message 用户消息
     * @param sessionId 服务端会话标识
     * @param requestId 请求标识
     * @param conversationId 已校验的会话主键
     * @param allowedKnowledgeBaseIds 渠道允许使用的知识库主键
     * @return SSE 发送器
     */
    public SseEmitter startPublishedRun(
            AgentExecutionSnapshot snapshot,
            long publicationVersion,
            String message,
            String sessionId,
            String requestId,
            long conversationId,
            Set<Long> allowedKnowledgeBaseIds) {
        return startRun(
                snapshot,
                "PUBLISHED",
                publicationVersion,
                message,
                sessionId,
                requestId,
                conversationId,
                allowedKnowledgeBaseIds,
                null);
    }

    /**
     * 使用固定会话、渠道知识库子集和访问事实创建发布运行。
     *
     * @param snapshot 不可变发布快照
     * @param publicationVersion 发布版本号
     * @param message 用户消息
     * @param sessionId 服务端会话标识
     * @param requestId 请求标识
     * @param conversationId 已校验的会话主键
     * @param allowedKnowledgeBaseIds 渠道允许使用的知识库主键
     * @param accessContext 渠道和 API Key 访问事实
     * @return SSE 发送器
     */
    public SseEmitter startPublishedRun(
            AgentExecutionSnapshot snapshot,
            long publicationVersion,
            String message,
            String sessionId,
            String requestId,
            long conversationId,
            Set<Long> allowedKnowledgeBaseIds,
            RunAccessContext accessContext) {
        return startRun(
                snapshot,
                "PUBLISHED",
                publicationVersion,
                message,
                sessionId,
                requestId,
                conversationId,
                allowedKnowledgeBaseIds,
                accessContext);
    }

    /**
     * 为门户语音入口启动运行，并返回同步落库的用户消息主键。
     *
     * @param snapshot 不可变发布快照
     * @param publicationVersion 发布版本号
     * @param message 用户消息
     * @param sessionId 服务端会话标识
     * @param requestId 请求标识
     * @param conversationId 已校验的会话主键
     * @param allowedKnowledgeBaseIds 渠道允许使用的知识库主键
     * @param accessContext 渠道和 API Key 访问事实
     * @return 门户运行启动结果
     */
    public PortalRunStart startPublishedPortalRun(
            AgentExecutionSnapshot snapshot,
            long publicationVersion,
            String message,
            String sessionId,
            String requestId,
            long conversationId,
            Set<Long> allowedKnowledgeBaseIds,
            RunAccessContext accessContext) {
        RunStart start = startRunInternal(
                snapshot,
                "PUBLISHED",
                publicationVersion,
                message,
                sessionId,
                requestId,
                conversationId,
                allowedKnowledgeBaseIds,
                accessContext,
                false);
        return new PortalRunStart(start.emitter(), start.userMessageId());
    }

    /**
     * 为不直接消费 SSE 的官方渠道启动后台发布运行。
     *
     * @param snapshot 不可变发布快照
     * @param publicationVersion 发布版本号
     * @param message 用户消息
     * @param sessionId 服务端会话标识
     * @param requestId 请求标识
     * @param conversationId 已校验的会话主键
     * @param allowedKnowledgeBaseIds 渠道知识库授权子集
     * @param accessContext 渠道和 API Key 访问事实
     * @return 运行主键
     */
    public Long startPublishedDetachedRun(
            AgentExecutionSnapshot snapshot,
            long publicationVersion,
            String message,
            String sessionId,
            String requestId,
            long conversationId,
            Set<Long> allowedKnowledgeBaseIds,
            RunAccessContext accessContext) {
        return startRunInternal(
                snapshot,
                "PUBLISHED",
                publicationVersion,
                message,
                sessionId,
                requestId,
                conversationId,
                allowedKnowledgeBaseIds,
                accessContext,
                true).runId();
    }

    /**
     * 为后台评测启动不关联会话、渠道或 API Key 的发布运行。
     *
     * @param snapshot 不可变发布快照
     * @param publicationVersion 发布版本号
     * @param message 评测问题
     * @param requestId 请求标识
     * @return 运行主键
     */
    public long startPublishedDetachedRun(
            AgentExecutionSnapshot snapshot,
            long publicationVersion,
            String message,
            String requestId) {
        Long runId = startRunInternal(
                snapshot,
                "PUBLISHED",
                publicationVersion,
                message,
                null,
                requestId,
                null,
                null,
                null,
                true).runId();
        if (runId == null) {
            throw new IllegalStateException("评测运行不能进入人工客服状态");
        }
        return runId;
    }

    /**
     * 使用统一执行快照启动草稿或发布版本。
     *
     * @param snapshot 执行快照
     * @param source 工作流来源
     * @param executionVersion 运行记录版本
     * @param message 用户消息
     * @param sessionId 可选会话标识
     * @param requestId 请求标识
     * @param conversationId 已校验的门户会话主键
     * @param allowedKnowledgeBaseIds 可选的渠道知识库授权子集
     * @param accessContext 可选渠道和 API Key 事实
     * @return SSE 发送器
     */
    private SseEmitter startRun(
            AgentExecutionSnapshot snapshot,
            String source,
            long executionVersion,
            String message,
            String sessionId,
            String requestId,
            Long conversationId,
            Set<Long> allowedKnowledgeBaseIds,
            RunAccessContext accessContext) {
        return startRunInternal(
                snapshot,
                source,
                executionVersion,
                message,
                sessionId,
                requestId,
                conversationId,
                allowedKnowledgeBaseIds,
                accessContext,
                false).emitter();
    }

    /**
     * 创建流式或无 SSE 缓冲的后台运行。
     *
     * @param snapshot 执行快照
     * @param source 工作流来源
     * @param executionVersion 运行记录版本
     * @param message 用户消息
     * @param sessionId 可选会话标识
     * @param requestId 请求标识
     * @param conversationId 已校验的会话主键
     * @param allowedKnowledgeBaseIds 可选渠道知识库授权子集
     * @param accessContext 可选渠道和 API Key 事实
     * @param detached 是否为无 SSE 消费者的后台运行
     * @return 运行主键和可选 SSE 发送器
     */
    private RunStart startRunInternal(
            AgentExecutionSnapshot snapshot,
            String source,
            long executionVersion,
            String message,
            String sessionId,
            String requestId,
            Long conversationId,
            Set<Long> allowedKnowledgeBaseIds,
            RunAccessContext accessContext,
            boolean detached) {
        agentDraftService.requireEnabled(snapshot.agentId());
        Set<Long> normalizedKnowledgeBaseScope =
                normalizeKnowledgeBaseScope(allowedKnowledgeBaseIds);
        String normalizedSessionId = blankToNull(sessionId);
        Long resolvedConversationId = resolveConversationId(
                snapshot.agentId(),
                source,
                executionVersion,
                normalizedSessionId,
                conversationId);
        if (resolvedConversationId != null
                && customerServiceService.acceptHumanMessage(
                        resolvedConversationId,
                        boundedMessage(message))) {
            return humanServiceActive(resolvedConversationId, detached);
        }
        long runId = accessContext == null
                ? runRepository.createRun(
                        snapshot.agentId(),
                        source,
                        executionVersion,
                        requestId,
                        normalizedSessionId,
                        resolvedConversationId,
                        "{\"message\":\"***\"}")
                : runRepository.createRun(
                        snapshot.agentId(),
                        source,
                        executionVersion,
                        requestId,
                        normalizedSessionId,
                        resolvedConversationId,
                        accessContext.channelId(),
                        accessContext.apiKeyId(),
                        "{\"message\":\"***\"}");
        AtomicBoolean cancellationRequested = new AtomicBoolean();
        cancellationSignals.put(runId, cancellationRequested);
        try {
            List<ChatMessage> recentConversation =
                    recentConversation(
                            resolvedConversationId,
                            snapshot.generationConfiguration().contextMessageCount());
            Long userMessageId = null;
            if (resolvedConversationId != null) {
                userMessageId = appendConversationMessage(
                        resolvedConversationId,
                        "USER",
                        boundedMessage(message),
                        null,
                        objectMapper.createArrayNode());
            }
            SseEmitter emitter = detached
                    ? null
                    : new SseEmitter(SSE_TIMEOUT_MILLIS);
            AtomicBoolean disconnected = new AtomicBoolean();
            AtomicBoolean terminal = new AtomicBoolean();
            if (emitter != null) {
                emitter.onCompletion(() -> {
                    if (!terminal.get()) {
                        disconnected.set(true);
                    }
                });
                emitter.onTimeout(() -> disconnected.set(true));
                emitter.onError(error -> disconnected.set(true));
            }

            Long executionConversationId = resolvedConversationId;
            Runnable launch = () -> {
                Map<String, Object> started = new LinkedHashMap<>();
                started.put("eventType", "run_started");
                started.put("runId", runId);
                started.put("source", source);
                started.put("versionSource", source);
                started.put("workflowVersion", executionVersion);
                started.put("definitionVersion", snapshot.definitionVersion());
                started.put("agentType", snapshot.agentType());
                started.put("startedAt", Instant.now());
                started.put("requestId", requestId);
                if (!send(emitter, "run_started", started, disconnected)) {
                    completionService.cancelRun(
                            runId,
                            executionConversationId,
                            null,
                            null,
                            0L,
                            List.of());
                    cancellationSignals.remove(runId, cancellationRequested);
                    terminal.set(true);
                    return;
                }
                agentRunExecutor.submit(() -> {
                    Thread currentThread = Thread.currentThread();
                    activeRunThreads.put(runId, currentThread);
                    try {
                        execute(
                                snapshot,
                                source,
                                executionVersion,
                                message,
                                normalizedSessionId,
                                requestId,
                                runId,
                                emitter,
                                disconnected,
                                terminal,
                                cancellationRequested,
                                recentConversation,
                                executionConversationId,
                                normalizedKnowledgeBaseScope);
                    } finally {
                        activeRunThreads.remove(runId, currentThread);
                    }
                });
            };
            if (TransactionSynchronizationManager.isActualTransactionActive()
                    && TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(
                        new TransactionSynchronization() {
                            @Override
                            public void afterCommit() {
                                try {
                                    launch.run();
                                } catch (RuntimeException exception) {
                                    try {
                                        boolean failed = completionService.failRun(
                                                runId,
                                                executionConversationId,
                                                null,
                                                "run-initialization-failed",
                                                "运行初始化失败",
                                                0L,
                                                List.of());
                                        if (failed) {
                                            send(
                                                    emitter,
                                                    "run_failed",
                                                    eventData(
                                                            "eventType", "run_failed",
                                                            "runId", runId,
                                                            "errorType", "run-initialization-failed",
                                                            "message", "运行初始化失败",
                                                            "requestId", requestId,
                                                            "durationMs", 0L),
                                                    disconnected);
                                        }
                                    } catch (RuntimeException completionException) {
                                        exception.addSuppressed(completionException);
                                    } finally {
                                        cancellationSignals.remove(
                                                runId,
                                                cancellationRequested);
                                        terminal.set(true);
                                        LOGGER.error(
                                                "事务提交后启动 Agent 运行失败，runId={}",
                                                runId,
                                                exception);
                                        if (emitter != null
                                                && !disconnected.get()) {
                                            emitter.complete();
                                        }
                                    }
                                }
                            }
                        });
                return new RunStart(runId, emitter, userMessageId);
            }
            launch.run();
            return new RunStart(runId, emitter, userMessageId);
        } catch (RuntimeException exception) {
            cancellationSignals.remove(runId, cancellationRequested);
            completionService.failRun(
                    runId,
                    resolvedConversationId,
                    null,
                    "run-initialization-failed",
                    "运行初始化失败",
                    0L,
                    List.of());
            throw exception;
        }
    }

    /**
     * 在后台执行调试工作流并保存最终状态。
     *
     * @param snapshot 可执行快照
     * @param source 工作流来源
     * @param executionVersion 运行记录版本
     * @param message 用户消息
     * @param sessionId 会话标识
     * @param requestId 请求标识
     * @param runId 运行主键
     * @param emitter SSE 发送器
     * @param disconnected 客户端断开状态
     * @param terminal 是否已进入终态
     * @param cancellationRequested 是否收到服务端取消请求
     * @param recentConversation 受限最近对话
     * @param conversationId 会话主键
     * @param allowedKnowledgeBaseIds 可选的渠道知识库授权子集
     */
    private void execute(
            AgentExecutionSnapshot snapshot,
            String source,
            long executionVersion,
            String message,
            String sessionId,
            String requestId,
            long runId,
            SseEmitter emitter,
            AtomicBoolean disconnected,
            AtomicBoolean terminal,
            AtomicBoolean cancellationRequested,
            List<ChatMessage> recentConversation,
            Long conversationId,
            Set<Long> allowedKnowledgeBaseIds) {
        Instant startedAt = Instant.now();
        AtomicInteger sequence = new AtomicInteger();
        Map<String, JsonNode> citations = new LinkedHashMap<>();
        StringBuilder streamedContent = new StringBuilder();
        boolean cancellationSettlementAttempted = false;
        try {
            IntentDecision intentDecision = intentRoutingService.detect(
                    snapshot.routingConfiguration(),
                    snapshot.modelConfigId(),
                    message);
            if (intentDecision.modelCalled()) {
                runRepository.incrementModelCallCount(runId);
            }
            if (intentDecision.matched()) {
                persistAndSendIntent(
                        runId,
                        sequence,
                        intentDecision,
                        emitter,
                        disconnected);
                if (isProcessToolRoute(intentDecision)) {
                    completeProcessToolRoute(
                            snapshot,
                            intentDecision,
                            message,
                            sessionId,
                            requestId,
                            runId,
                            sequence,
                            emitter,
                            disconnected,
                            conversationId,
                            startedAt);
                    return;
                }
                if (isDirectRoute(intentDecision.targetType())) {
                    completeDirectRoute(
                            snapshot,
                            intentDecision,
                            requestId,
                            runId,
                            emitter,
                            disconnected,
                            conversationId,
                            startedAt);
                    return;
                }
            }
            var result = workflowExecutor.execute(
                    snapshot.workflow(),
                    (context, deltaConsumer) -> executeNode(
                            snapshot,
                            message,
                            sessionId,
                            context,
                            deltaConsumer,
                            recentConversation,
                            allowedKnowledgeBaseIds,
                            intentDecision,
                            runId,
                            conversationId,
                            requestId,
                            emitter,
                            disconnected),
                    event -> handleWorkflowEvent(
                            runId,
                            sequence,
                            snapshot.modelConfigId(),
                            event,
                            emitter,
                            disconnected,
                            citations,
                            streamedContent),
                    () -> disconnected.get() || cancellationRequested.get());
            JsonNode finalOutput = sanitizer.sanitize(result.finalOutput());
            String finalOutputText = finalOutputText(finalOutput);
            long durationMs = elapsedMillis(startedAt);
            boolean completed = completionService.completeRun(
                    runId,
                    conversationId,
                    finalOutputText,
                    durationMs,
                    citations.values().stream().toList());
            if (completed) {
                send(
                        emitter,
                        "run_completed",
                        eventData(
                                "eventType", "run_completed",
                                "runId", runId,
                                "output", finalOutput,
                                "finalOutput", finalOutput,
                                "durationMs", durationMs),
                        disconnected);
            }
        } catch (WorkflowExecutionException exception) {
            long durationMs = elapsedMillis(startedAt);
            if (cancellationRequested.get()
                    || "client-disconnected".equals(exception.errorType())) {
                cancellationSettlementAttempted = true;
                boolean cancelled = completionService.cancelRun(
                        runId,
                        conversationId,
                        exception.nodeId(),
                        streamedContent.toString(),
                        durationMs,
                        citations.values().stream().toList());
                if (cancelled && cancellationRequested.get()) {
                    send(
                            emitter,
                            "run_cancelled",
                            eventData(
                                    "eventType", "run_cancelled",
                                    "runId", runId,
                                    "requestId", requestId,
                                    "durationMs", durationMs),
                            disconnected);
                }
            } else {
                boolean failed = completionService.failRun(
                        runId,
                        conversationId,
                        exception.nodeId(),
                        exception.errorType(),
                        exception.getMessage(),
                        durationMs,
                        citations.values().stream().toList());
                if (failed) {
                    send(
                            emitter,
                            "run_failed",
                            eventData(
                                    "eventType", "run_failed",
                                    "runId", runId,
                                    "failedNodeId", exception.nodeId(),
                                    "errorType", exception.errorType(),
                                    "message", exception.getMessage(),
                                    "requestId", requestId,
                                    "durationMs", durationMs),
                            disconnected);
                }
            }
        } catch (RuntimeException exception) {
            long durationMs = elapsedMillis(startedAt);
            if (cancellationRequested.get()) {
                cancellationSettlementAttempted = true;
                boolean cancelled = completionService.cancelRun(
                        runId,
                        conversationId,
                        null,
                        streamedContent.toString(),
                        durationMs,
                        citations.values().stream().toList());
                if (cancelled) {
                    send(
                            emitter,
                            "run_cancelled",
                            eventData(
                                    "eventType", "run_cancelled",
                                    "runId", runId,
                                    "requestId", requestId,
                                    "durationMs", durationMs),
                            disconnected);
                }
            } else {
                boolean failed = completionService.failRun(
                        runId,
                        conversationId,
                        null,
                        "workflow-node-failed",
                        "工作流运行失败",
                        durationMs,
                        citations.values().stream().toList());
                if (failed) {
                    send(
                            emitter,
                            "run_failed",
                            eventData(
                                    "eventType", "run_failed",
                                    "runId", runId,
                                    "errorType", "workflow-node-failed",
                                    "message", "工作流运行失败",
                                    "requestId", requestId,
                                    "durationMs", durationMs),
                            disconnected);
                }
            }
        } finally {
            try {
                if (cancellationRequested.get()
                        && !cancellationSettlementAttempted) {
                    long durationMs = elapsedMillis(startedAt);
                    boolean cancelled = completionService.cancelRun(
                            runId,
                            conversationId,
                            null,
                            streamedContent.toString(),
                            durationMs,
                            citations.values().stream().toList());
                    if (cancelled) {
                        send(
                                emitter,
                                "run_cancelled",
                                eventData(
                                        "eventType", "run_cancelled",
                                        "runId", runId,
                                        "requestId", requestId,
                                        "durationMs", durationMs),
                                disconnected);
                    }
                }
            } finally {
                cancellationSignals.remove(runId, cancellationRequested);
                terminal.set(true);
                if (emitter != null && !disconnected.get()) {
                    emitter.complete();
                }
            }
        }
    }

    /**
     * 请求停止当前进程内正在执行的一次运行。
     *
     * @param runId 运行主键
     * @return 是否已接受取消请求
     */
    public boolean requestCancellation(long runId) {
        AtomicBoolean signal = cancellationSignals.get(runId);
        if (signal == null || !runRepository.requestCancellation(runId)) {
            return false;
        }
        signalCancellation(runId, signal);
        return true;
    }

    /**
     * 保存管理员取消审计并通知当前进程执行器停止运行。
     *
     * @param runId 运行主键
     * @param administratorId 管理员主键
     * @param reason 取消原因
     * @return 是否接受取消请求
     */
    public boolean requestAdministrativeCancellation(
            long runId,
            long administratorId,
            String reason) {
        if (!runRepository.requestCancellation(
                runId,
                administratorId,
                reason)) {
            return false;
        }
        AtomicBoolean signal = cancellationSignals.get(runId);
        if (signal == null) {
            runRepository.cancelRequestedRun(runId);
            return true;
        }
        signalCancellation(runId, signal);
        return true;
    }

    /**
     * 设置运行取消信号并中断正在执行模型流的线程。
     *
     * @param runId 运行主键
     * @param signal 当前运行取消信号
     */
    private void signalCancellation(long runId, AtomicBoolean signal) {
        signal.set(true);
        Thread activeRunThread = activeRunThreads.get(runId);
        if (activeRunThread != null) {
            activeRunThread.interrupt();
        }
    }

    /**
     * 执行一种首版工作流节点。
     *
     * @param snapshot 当前执行快照
     * @param message 用户消息
     * @param sessionId 会话标识
     * @param context 节点上下文
     * @param deltaConsumer 文本增量接收器
     * @param recentConversation 受限最近对话
     * @param allowedKnowledgeBaseIds 可选的渠道知识库授权子集
     * @param intentDecision 最终意图路由
     * @param runId 运行主键
     * @param conversationId 会话主键
     * @param requestId 请求标识
     * @param emitter SSE 发送器
     * @param disconnected 客户端断开状态
     * @return 节点输出
     */
    private NodeResult executeNode(
            AgentExecutionSnapshot snapshot,
            String message,
            String sessionId,
            NodeContext context,
            Consumer<String> deltaConsumer,
            List<ChatMessage> recentConversation,
            Set<Long> allowedKnowledgeBaseIds,
            IntentDecision intentDecision,
            long runId,
            Long conversationId,
            String requestId,
            SseEmitter emitter,
            AtomicBoolean disconnected) {
        return switch (context.nodeType()) {
            case "START" -> startNode(message, sessionId);
            case "KNOWLEDGE" -> knowledgeNode(
                    snapshot,
                    message,
                    context.config(),
                    snapshot.knowledgeBaseIds(),
                    recentConversation,
                    allowedKnowledgeBaseIds,
                    intentDecision);
            case "LLM" -> llmNode(
                    snapshot,
                    snapshot.skillPrompt(),
                    message,
                    context,
                    recentConversation,
                    deltaConsumer,
                    intentDecision);
            case "CONDITION" -> conditionNode(context);
            case "HTTP_TOOL" -> toolNode(
                    snapshot,
                    message,
                    sessionId,
                    context,
                    runId,
                    conversationId,
                    requestId,
                    emitter,
                    disconnected);
            case "END" -> endNode(context);
            default -> throw new IllegalArgumentException("不支持的工作流节点类型");
        };
    }

    /**
     * 输出开始节点的运行变量。
     *
     * @param message 用户消息
     * @param sessionId 会话标识
     * @return 开始节点结果
     */
    private NodeResult startNode(String message, String sessionId) {
        ObjectNode output = objectMapper.createObjectNode().put("message", message);
        if (sessionId != null) {
            output.put("sessionId", sessionId);
        }
        return NodeResult.output(output);
    }

    /**
     * 调用知识库混合检索并生成可定位引用。
     *
     * @param message 用户问题
     * @param config 节点配置
     * @param skillKnowledgeBaseIds 技能声明的知识库
     * @param recentConversation 受限最近对话
     * @param allowedKnowledgeBaseIds 可选的渠道知识库授权子集
     * @param intentDecision 最终意图路由
     * @return 检索节点结果
     */
    private NodeResult knowledgeNode(
            AgentExecutionSnapshot snapshot,
            String message,
            JsonNode config,
            Set<Long> skillKnowledgeBaseIds,
            List<ChatMessage> recentConversation,
            Set<Long> allowedKnowledgeBaseIds,
            IntentDecision intentDecision) {
        if (intentDecision.matched()
                && !"KNOWLEDGE_QA".equals(intentDecision.targetType())) {
            ObjectNode skipped = objectMapper.createObjectNode()
                    .put("insufficient", true)
                    .put("status", "SKIPPED")
                    .put("skippedByRoute", true);
            skipped.putArray("citations");
            skipped.putArray("knowledgeBaseUsages");
            return NodeResult.output(skipped);
        }
        Set<Long> knowledgeBaseIds = new LinkedHashSet<>();
        config.path("knowledgeBaseIds").forEach(id -> knowledgeBaseIds.add(id.asLong()));
        knowledgeBaseIds.addAll(skillKnowledgeBaseIds);
        for (JsonNode binding : config.path("knowledgeBindings")) {
            if (!binding.path("enabled").asBoolean(true)) {
                knowledgeBaseIds.remove(binding.path("knowledgeBaseId").asLong());
            }
        }
        if (allowedKnowledgeBaseIds != null) {
            knowledgeBaseIds.retainAll(allowedKnowledgeBaseIds);
        }
        List<String> additionalQueries = optimizedQueries(
                snapshot,
                message,
                config,
                recentConversation);
        SearchResult result = knowledgeBaseIds.isEmpty()
                ? new SearchResult(true, List.of())
                : knowledgeRetrievalApi.search(new SearchRequest(
                        new ArrayList<>(knowledgeBaseIds),
                        message,
                        config.path("retrievalMode").asString("HYBRID"),
                        nullablePositiveLong(config.path("rerankModelConfigId")),
                        nullableScore(config),
                        config.has("citationTokenBudget")
                                ? config.path("citationTokenBudget").asInt()
                                : null,
                        additionalQueries,
                        nullablePositiveInteger(config.path("topK")),
                        config.path("sortStrategy").asString("SCORE"),
                        knowledgePolicies(config, knowledgeBaseIds)));
        ArrayNode citations = objectMapper.createArrayNode();
        List<JsonNode> citationEvents = new ArrayList<>();
        for (Citation citation : result.citations()) {
            ObjectNode internal = citationJson(citation, true);
            citations.add(internal);
            citationEvents.add(citationJson(citation, false));
        }
        ObjectNode output = objectMapper.createObjectNode()
                .put("insufficient", result.insufficient())
                .put("status", result.insufficient() ? "INSUFFICIENT" : "SUFFICIENT");
        output.set("citations", citations);
        ArrayNode usages = output.putArray("knowledgeBaseUsages");
        result.knowledgeBaseUsages().forEach(usage -> usages.add(knowledgeUsageJson(usage)));
        return new NodeResult(output, null, citationEvents);
    }

    /**
     * 从知识节点配置读取每个知识库的权重、优先级和过滤条件。
     *
     * @param config 知识节点配置
     * @param knowledgeBaseIds 当前参与检索的知识库
     * @return 知识库检索策略
     */
    private Map<Long, KnowledgeBasePolicy> knowledgePolicies(
            JsonNode config,
            Set<Long> knowledgeBaseIds) {
        Map<Long, KnowledgeBasePolicy> policies = new LinkedHashMap<>();
        for (JsonNode binding : config.path("knowledgeBindings")) {
            long knowledgeBaseId = binding.path("knowledgeBaseId").asLong(0);
            if (knowledgeBaseId <= 0
                    || !knowledgeBaseIds.contains(knowledgeBaseId)
                    || !binding.path("enabled").asBoolean(true)) {
                continue;
            }
            JsonNode filter = binding.path("filterExpression");
            policies.put(
                    knowledgeBaseId,
                    new KnowledgeBasePolicy(
                            binding.path("weight").asDouble(1.0),
                            binding.path("priority").asInt(0),
                            new KnowledgeFilter(
                                    positiveLongValues(filter.path("documentIds")),
                                    textValues(filter.path("fileNames")))));
        }
        return Map.copyOf(policies);
    }

    /**
     * 读取 JSON 数组中的正数主键。
     *
     * @param values JSON 数组
     * @return 主键列表
     */
    private List<Long> positiveLongValues(JsonNode values) {
        if (!values.isArray()) {
            return List.of();
        }
        List<Long> result = new ArrayList<>();
        values.forEach(value -> {
            long id = value.asLong(0);
            if (id > 0) {
                result.add(id);
            }
        });
        return List.copyOf(result);
    }

    /**
     * 读取 JSON 数组中的非空文本。
     *
     * @param values JSON 数组
     * @return 文本列表
     */
    private List<String> textValues(JsonNode values) {
        if (!values.isArray()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        values.forEach(value -> {
            String text = value.asString("").trim();
            if (!text.isEmpty()) {
                result.add(text);
            }
        });
        return List.copyOf(result);
    }

    /**
     * 将知识库使用事实转换为节点内部 JSON。
     *
     * @param usage 知识库使用事实
     * @return JSON 对象
     */
    private ObjectNode knowledgeUsageJson(KnowledgeBaseUsage usage) {
        ObjectNode result = objectMapper.createObjectNode()
                .put("knowledgeBaseId", usage.knowledgeBaseId())
                .put("retrievedCount", usage.retrievedCount())
                .put("hitCount", usage.hitCount())
                .put("citationCount", usage.citationCount());
        putIfNotNull(result, "maximumScore", usage.maximumScore());
        putIfNotNull(result, "scoreType", usage.scoreType());
        return result;
    }

    /**
     * 按节点开关生成一个额外检索词，失败时保留原问题继续。
     *
     * @param snapshot 当前执行快照
     * @param message 原始问题
     * @param config 知识节点配置
     * @param recentConversation 受限最近对话
     * @return 可选补全问题
     */
    private List<String> optimizedQueries(
            AgentExecutionSnapshot snapshot,
            String message,
            JsonNode config,
            List<ChatMessage> recentConversation) {
        if (!config.path("queryOptimization").asBoolean(false)) {
            return List.of();
        }
        try {
            String optimized = modelInvoker.optimizeQuestion(
                    snapshot.modelConfigId(),
                    message,
                    recentConversation);
            return optimized.equals(message) ? List.of() : List.of(optimized);
        } catch (RuntimeException exception) {
            LOGGER.warn(
                    "Agent {} 的问题优化失败，已使用原问题继续检索",
                    snapshot.agentId());
            return List.of();
        }
    }

    /**
     * 调用对话模型并逐段转发文本。
     *
     * @param snapshot 当前执行快照
     * @param skillPrompt 技能提示词
     * @param message 用户问题
     * @param context 节点上下文
     * @param recentConversation 受限最近对话
     * @param deltaConsumer 文本增量接收器
     * @param intentDecision 最终意图路由
     * @return 模型节点结果
     */
    private NodeResult llmNode(
            AgentExecutionSnapshot snapshot,
            String skillPrompt,
            String message,
            NodeContext context,
            List<ChatMessage> recentConversation,
            Consumer<String> deltaConsumer,
            IntentDecision intentDecision) {
        long modelConfigId = context.config().has("modelConfigId")
                ? context.config().path("modelConfigId").asLong()
                : snapshot.modelConfigId();
        String configuredPrompt = context.config().path("prompt").asString("");
        boolean knowledgeInsufficient = knowledgeInsufficient(context.upstreamOutputs());
        String fallbackPolicy = snapshot.routingConfiguration().fallbackPolicy();
        boolean fallbackApplied = knowledgeInsufficient
                && (!intentDecision.matched()
                || "KNOWLEDGE_QA".equals(intentDecision.targetType()));
        if (fallbackApplied && "STRICT_KNOWLEDGE".equals(fallbackPolicy)) {
            String fallbackMessage = fallbackMessage(snapshot);
            deltaConsumer.accept(fallbackMessage);
            return NodeResult.output(objectMapper.createObjectNode()
                    .put("output", fallbackMessage)
                    .put("fallbackApplied", true)
                    .put("modelCalled", false));
        }
        String systemPrompt =
                joinPrompt(snapshot.systemPrompt(), skillPrompt, configuredPrompt);
        if (fallbackApplied && "KNOWLEDGE_FIRST".equals(fallbackPolicy)) {
            systemPrompt = joinPrompt(
                    systemPrompt,
                    "知识检索没有找到满足阈值的可靠内容。"
                            + "可以给出受限的辅助说明，但必须明确知识不足，不得编造确定事实。");
        }
        String userPrompt = "用户问题：\n" + message;
        if (!(fallbackApplied && "MODEL_FALLBACK".equals(fallbackPolicy))) {
            userPrompt += "\n\n上游节点输出：\n" + contextJson(context.upstreamOutputs());
        }
        ChatResult chatResult = modelInvoker.chat(
                modelConfigId,
                systemPrompt,
                userPrompt,
                recentConversation,
                deltaConsumer);
        ObjectNode output = objectMapper.createObjectNode()
                .put("output", chatResult.content())
                .put("fallbackApplied", fallbackApplied)
                .put("modelCalled", true);
        putIfNotNull(output, "model", chatResult.model());
        putIfNotNull(output, "finishReason", chatResult.finishReason());
        putIfNotNull(output, "promptTokens", chatResult.promptTokens());
        putIfNotNull(output, "completionTokens", chatResult.completionTokens());
        putIfNotNull(output, "providerRequestId", chatResult.providerRequestId());
        putIfNotNull(output, "firstTokenLatencyMs", chatResult.firstTokenLatencyMs());
        putIfNotNull(output, "totalLatencyMs", chatResult.totalLatencyMs());
        return NodeResult.output(output);
    }

    /**
     * 计算条件并选择 true 或 false 端口。
     *
     * @param context 节点上下文
     * @return 条件节点结果
     */
    private NodeResult conditionNode(NodeContext context) {
        String field = context.config().path("field").asString();
        String operator = context.config().path("operator").asString().toUpperCase();
        JsonNode actual = resolveVariable(field, context.upstreamOutputs());
        JsonNode expected = context.config().path("value");
        boolean matched = switch (operator) {
            case "EQUALS" -> !actual.isMissingNode() && actual.equals(expected);
            case "NOT_EQUALS" -> actual.isMissingNode() || !actual.equals(expected);
            case "CONTAINS" -> contains(actual, expected);
            case "EXISTS" -> !actual.isMissingNode() && !actual.isNull();
            default -> throw new IllegalArgumentException("条件操作符不受支持");
        };
        ObjectNode output = objectMapper.createObjectNode()
                .put("matched", matched)
                .put("field", field);
        return new NodeResult(output, matched ? "true" : "false", List.of());
    }

    /**
     * 通过确认和审计服务调用当前快照授权的平台工具。
     *
     * @param snapshot 当前执行快照
     * @param message 用户消息
     * @param sessionId 会话标识
     * @param context 节点上下文
     * @param runId 运行主键
     * @param conversationId 会话主键
     * @param requestId 请求标识
     * @param emitter SSE 发送器
     * @param disconnected 客户端断开状态
     * @return 工具节点结果
     */
    private NodeResult toolNode(
            AgentExecutionSnapshot snapshot,
            String message,
            String sessionId,
            NodeContext context,
            long runId,
            Long conversationId,
            String requestId,
            SseEmitter emitter,
            AtomicBoolean disconnected) {
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("message", message);
        if (sessionId != null) {
            parameters.put("sessionId", sessionId);
        }
        context.upstreamOutputs().forEach((nodeId, output) -> {
            parameters.put(nodeId, objectMapper.convertValue(output, Object.class));
            if (output.isObject()) {
                output.properties().forEach(entry -> {
                    if (entry.getValue().isValueNode()) {
                        parameters.putIfAbsent(
                                entry.getKey(),
                                objectMapper.convertValue(entry.getValue(), Object.class));
                    }
                });
            }
        });
        long toolId = context.config().path("toolId").asLong();
        ToolBindingConfiguration binding = requireToolBinding(snapshot, toolId);
        try {
            ToolExecutionResult result = toolCallService.execute(
                    new ToolExecutionRequest(
                            runId,
                            context.nodeId(),
                            conversationId,
                            requestId,
                            requestId,
                            toolId,
                            snapshot.toolIds(),
                            binding,
                            parameters),
                    event -> sendToolCallEvent(
                            context.nodeId(),
                            event,
                            emitter,
                            disconnected));
            ObjectNode output = objectMapper.createObjectNode();
            if (result.httpStatus() != null) {
                output.put("statusCode", result.httpStatus());
            }
            output.set(
                    "output",
                    result.output() == null
                            ? objectMapper.nullNode()
                            : result.output().deepCopy());
            return NodeResult.output(output);
        } catch (HaozGptProblemException exception) {
            throw new WorkflowExecutionException(
                    context.nodeId(),
                    exception.type(),
                    exception.getMessage());
        }
    }

    /**
     * 读取当前工具在发布快照中的有效绑定配置。
     *
     * @param snapshot 当前执行快照
     * @param toolId 工具主键
     * @return 工具绑定配置
     */
    private ToolBindingConfiguration requireToolBinding(
            AgentExecutionSnapshot snapshot,
            long toolId) {
        return snapshot.toolBindings().stream()
                .filter(binding -> binding.toolId() == toolId)
                .findFirst()
                .orElseThrow(() -> new WorkflowExecutionException(
                        String.valueOf(toolId),
                        "workflow-tool-not-authorized",
                        "工具未被当前执行快照授权"));
    }

    /**
     * 向客户端转发安全的工具确认状态事件。
     *
     * @param nodeId 当前工具节点标识
     * @param event 工具确认事件
     * @param emitter SSE 发送器
     * @param disconnected 客户端断开状态
     */
    private void sendToolCallEvent(
            String nodeId,
            ToolCallEvent event,
            SseEmitter emitter,
            AtomicBoolean disconnected) {
        Map<String, Object> data = eventData(
                "eventType", event.eventType(),
                "nodeId", nodeId,
                "toolCallId", event.toolCallId(),
                "toolName", event.toolName(),
                "riskLevel", event.riskLevel(),
                "summary", event.summary(),
                "expiresAt", event.expiresAt(),
                "confirmationToken", event.confirmationToken(),
                "decision", event.decision(),
                "status", event.status());
        if (!send(emitter, event.eventType(), data, disconnected)) {
            throw new WorkflowExecutionException(
                    nodeId,
                    "client-disconnected",
                    "客户端已断开连接");
        }
    }

    /**
     * 渲染结束节点模板并生成最终输出。
     *
     * @param context 节点上下文
     * @return 结束节点结果
     */
    private NodeResult endNode(NodeContext context) {
        String template = context.config().path("outputTemplate").asString("");
        String output = template.isBlank()
                ? lastOutputText(context.upstreamOutputs())
                : renderTemplate(template, context.upstreamOutputs());
        return NodeResult.output(objectMapper.createObjectNode().put("output", output));
    }

    /**
     * 将执行器节点事件持久化并推送给 SSE 客户端。
     *
     * @param runId 运行主键
     * @param sequence 节点执行顺序
     * @param event 工作流事件
     * @param emitter SSE 发送器
     * @param disconnected 客户端断开状态
     * @param citations 本次运行已去重引用
     * @param streamedContent 已发送的文本增量
     */
    private void handleWorkflowEvent(
            long runId,
            AtomicInteger sequence,
            long defaultModelConfigId,
            WorkflowEvent event,
            SseEmitter emitter,
            AtomicBoolean disconnected,
            Map<String, JsonNode> citations,
            StringBuilder streamedContent) {
        JsonNode safeOutput = event.output() == null
                ? null
                : outputSummary(event.nodeType(), event.output());
        JsonNode safeCitation = event.citation() == null
                ? null
                : sanitizer.sanitize(event.citation());
        String safeText = sanitizer.sanitizeText(event.text());
        if (safeCitation != null && safeCitation.isObject()) {
            citations.putIfAbsent(
                    citationKey(safeCitation),
                    safeCitation.deepCopy());
        }
        if ("text_delta".equals(event.eventType())) {
            appendBoundedText(streamedContent, safeText);
        }
        if ("node_started".equals(event.eventType())) {
            runRepository.startNode(
                    runId,
                    sequence.incrementAndGet(),
                    event.nodeId(),
                    event.nodeType(),
                    writeJson(inputSummary(event, defaultModelConfigId)));
        } else if ("node_output".equals(event.eventType())) {
            if ("KNOWLEDGE".equals(event.nodeType())) {
                List<KnowledgeUsageRecord> usages = knowledgeUsageRecords(event.output());
                runRepository.saveKnowledgeUsages(runId, event.nodeId(), usages);
                runRepository.updateKnowledgeHit(runId);
            }
            if ("LLM".equals(event.nodeType())) {
                if (event.output().path("fallbackApplied").asBoolean(false)) {
                    runRepository.updateFallbackApplied(runId, true);
                }
                if (event.output().path("modelCalled").asBoolean(true)) {
                    runRepository.incrementModelCallCount(runId);
                }
            }
            runRepository.completeNode(
                    runId,
                    event.nodeId(),
                    writeJson(safeOutput),
                    event.durationMs());
        } else if ("node_failed".equals(event.eventType())) {
            runRepository.failNode(
                    runId,
                    event.nodeId(),
                    event.errorType(),
                    event.message(),
                    event.durationMs());
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("eventType", event.eventType());
        data.put("nodeId", event.nodeId());
        data.put("nodeType", event.nodeType());
        putIfNotNull(data, "startedAt", event.startedAt());
        putIfNotNull(data, "output", safeOutput);
        putIfNotNull(data, "outputSummary", safeOutput);
        putIfNotNull(data, "text", safeText);
        putIfNotNull(data, "delta", safeText);
        putIfNotNull(data, "citation", safeCitation);
        putIfNotNull(data, "errorType", event.errorType());
        putIfNotNull(data, "message", event.message());
        putIfNotNull(data, "durationMs", event.durationMs());
        if (!send(emitter, event.eventType(), data, disconnected)) {
            throw new WorkflowExecutionException(
                    event.nodeId(),
                    "client-disconnected",
                    "客户端已断开连接");
        }
    }

    /**
     * 生成不同节点的安全输出摘要。
     *
     * @param nodeType 节点类型
     * @param output 原始节点输出
     * @return 脱敏摘要
     */
    private JsonNode outputSummary(String nodeType, JsonNode output) {
        return switch (nodeType) {
            case "START" -> objectMapper.createObjectNode()
                    .put("summary", "已接收用户消息");
            case "KNOWLEDGE" -> knowledgeOutputSummary(output);
            case "LLM" -> llmOutputSummary(output);
            case "HTTP_TOOL" -> toolOutputSummary(output);
            default -> sanitizer.sanitize(output);
        };
    }

    /**
     * 创建不包含工具原始响应的安全输出摘要。
     *
     * @param output 工具节点输出
     * @return 安全摘要
     */
    private ObjectNode toolOutputSummary(JsonNode output) {
        ObjectNode summary = objectMapper.createObjectNode()
                .put("summary", "工具调用完成");
        if (output.has("statusCode")) {
            summary.put("statusCode", output.path("statusCode").asInt());
        }
        return summary;
    }

    /**
     * 生成知识节点的安全运行摘要。
     *
     * @param output 原始知识节点输出
     * @return 不包含完整正文的检索摘要
     */
    private ObjectNode knowledgeOutputSummary(JsonNode output) {
        ObjectNode summary = objectMapper.createObjectNode()
                .put("insufficient", output.path("insufficient").asBoolean())
                .put("selectedCount", output.path("citations").size());
        ArrayNode citations = objectMapper.createArrayNode();
        output.path("citations").forEach(citation -> {
            if (!citation.isObject()) {
                return;
            }
            ObjectNode safeCitation = (ObjectNode) citation.deepCopy();
            safeCitation.put(
                    "contentPreview",
                    citationPreview(citation.path("content").asString("")));
            safeCitation.remove("content");
            citations.add(safeCitation);
        });
        summary.set("citations", citations);
        summary.set(
                "knowledgeBaseUsages",
                output.path("knowledgeBaseUsages").deepCopy());
        return summary;
    }

    /**
     * 保存意图节点和运行事实，并推送公开的路由摘要。
     *
     * @param runId 运行主键
     * @param sequence 节点执行顺序
     * @param decision 路由决策
     * @param emitter SSE 发送器
     * @param disconnected 客户端断开状态
     */
    private void persistAndSendIntent(
            long runId,
            AtomicInteger sequence,
            IntentDecision decision,
            SseEmitter emitter,
            AtomicBoolean disconnected) {
        Instant startedAt = Instant.now();
        runRepository.startNode(
                runId,
                sequence.incrementAndGet(),
                "intent-routing",
                "INTENT",
                "{}");
        ObjectNode output = objectMapper.createObjectNode()
                .put("intentCode", decision.intentCode())
                .put("method", decision.method())
                .put("targetType", decision.targetType());
        runRepository.completeNode(
                runId,
                "intent-routing",
                writeJson(output),
                elapsedMillis(startedAt));
        runRepository.updateRoutingFacts(
                runId,
                decision.intentCode(),
                decision.method(),
                decision.targetType());
        if (!send(
                emitter,
                "intent_detected",
                eventData(
                        "eventType", "intent_detected",
                        "runId", runId,
                        "intentCode", decision.intentCode(),
                        "targetType", decision.targetType(),
                        "method", decision.method()),
                disconnected)) {
            throw new WorkflowExecutionException(
                    "intent-routing",
                    "client-disconnected",
                    "客户端已断开连接");
        }
    }

    /**
     * 判断路由目标是否需要在普通问答链路前直接结束。
     *
     * @param targetType 路由目标
     * @return 是否直接结束
     */
    private boolean isDirectRoute(String targetType) {
        return Set.of("SAFETY_SENSITIVE", "REFUSAL", "HUMAN_SERVICE")
                .contains(targetType);
    }

    /**
     * 判断流程办理路由是否明确指定了平台工具。
     *
     * @param decision 意图路由结果
     * @return 是否直接调用工具
     */
    private boolean isProcessToolRoute(IntentDecision decision) {
        return "PROCESS_HANDLING".equals(decision.targetType())
                && decision.targetConfig().path("toolId").asLong() > 0;
    }

    /**
     * 执行流程办理路由指定的工具并结束本次对话运行。
     *
     * @param snapshot 当前执行快照
     * @param decision 意图路由结果
     * @param userMessage 用户消息
     * @param sessionId 会话标识
     * @param requestId 请求标识
     * @param runId 运行主键
     * @param sequence 节点顺序
     * @param emitter SSE 发送器
     * @param disconnected 客户端断开状态
     * @param conversationId 会话主键
     * @param runStartedAt 运行开始时间
     */
    private void completeProcessToolRoute(
            AgentExecutionSnapshot snapshot,
            IntentDecision decision,
            String userMessage,
            String sessionId,
            String requestId,
            long runId,
            AtomicInteger sequence,
            SseEmitter emitter,
            AtomicBoolean disconnected,
            Long conversationId,
            Instant runStartedAt) {
        String nodeId = "intent-tool";
        Instant nodeStartedAt = Instant.now();
        runRepository.startNode(
                runId,
                sequence.incrementAndGet(),
                nodeId,
                "TOOL",
                writeJson(objectMapper.createObjectNode()
                        .put("toolId", decision.targetConfig().path("toolId").asLong())));
        try {
            if (!send(
                    emitter,
                    "node_started",
                    eventData(
                            "eventType", "node_started",
                            "nodeId", nodeId,
                            "nodeType", "TOOL",
                            "startedAt", nodeStartedAt),
                    disconnected)) {
                throw new WorkflowExecutionException(
                        nodeId,
                        "client-disconnected",
                        "客户端已断开连接");
            }
            NodeResult result = toolNode(
                    snapshot,
                    userMessage,
                    sessionId,
                    new NodeContext(
                            nodeId,
                            "HTTP_TOOL",
                            decision.targetConfig(),
                            Map.of()),
                    runId,
                    conversationId,
                    requestId,
                    emitter,
                    disconnected);
            long nodeDurationMs = elapsedMillis(nodeStartedAt);
            JsonNode safeSummary = outputSummary("HTTP_TOOL", result.output());
            runRepository.completeNode(
                    runId,
                    nodeId,
                    writeJson(safeSummary),
                    nodeDurationMs);
            if (!send(
                    emitter,
                    "node_output",
                    eventData(
                            "eventType", "node_output",
                            "nodeId", nodeId,
                            "nodeType", "TOOL",
                            "output", safeSummary,
                            "outputSummary", safeSummary,
                            "durationMs", nodeDurationMs),
                    disconnected)) {
                throw new WorkflowExecutionException(
                        nodeId,
                        "client-disconnected",
                        "客户端已断开连接");
            }
            String answer = processToolAnswer(decision.targetConfig(), result.output());
            completeDirectMessage(
                    answer,
                    requestId,
                    runId,
                    emitter,
                    disconnected,
                    conversationId,
                    runStartedAt);
        } catch (WorkflowExecutionException exception) {
            runRepository.failNode(
                    runId,
                    nodeId,
                    exception.errorType(),
                    exception.getMessage(),
                    elapsedMillis(nodeStartedAt));
            throw exception;
        }
    }

    /**
     * 选择流程工具完成后的公开回复。
     *
     * @param targetConfig 路由目标配置
     * @param nodeOutput 工具节点输出
     * @return 可发送给用户的文本
     */
    private String processToolAnswer(
            JsonNode targetConfig,
            JsonNode nodeOutput) {
        String configuredMessage = blankToNull(targetConfig.path("message").asString(null));
        if (configuredMessage != null) {
            return sanitizer.sanitizeText(configuredMessage);
        }
        JsonNode output = nodeOutput.path("output");
        if (output.isTextual()) {
            return sanitizer.sanitizeText(output.asString());
        }
        if (output.path("message").isTextual()) {
            return sanitizer.sanitizeText(output.path("message").asString());
        }
        return sanitizer.sanitizeText(output.toString());
    }

    /**
     * 返回安全、拒答或人工客服路由的公开话术并结束运行。
     *
     * @param snapshot 执行快照
     * @param decision 路由决策
     * @param requestId 请求标识
     * @param runId 运行主键
     * @param emitter SSE 发送器
     * @param disconnected 客户端断开状态
     * @param conversationId 会话主键
     * @param startedAt 运行开始时间
     */
    private void completeDirectRoute(
            AgentExecutionSnapshot snapshot,
            IntentDecision decision,
            String requestId,
            long runId,
            SseEmitter emitter,
            AtomicBoolean disconnected,
            Long conversationId,
            Instant startedAt) {
        String message = blankToNull(decision.targetConfig().path("message").asString(null));
        if (message == null) {
            message = switch (decision.targetType()) {
                case "HUMAN_SERVICE" -> "已为你转接人工客服，请稍候。";
                case "SAFETY_SENSITIVE" -> "该请求涉及安全限制，暂时无法处理。";
                default -> fallbackMessage(snapshot);
            };
        }
        if ("HUMAN_SERVICE".equals(decision.targetType())
                && conversationId != null) {
            customerServiceService.requestTransfer(
                    conversationId,
                    decision.intentCode());
        }
        if ("HUMAN_SERVICE".equals(decision.targetType())
                && !send(
                emitter,
                "handoff_required",
                eventData(
                        "eventType", "handoff_required",
                        "runId", runId,
                        "conversationId", conversationId,
                        "reason", decision.intentCode()),
                disconnected)) {
            throw new WorkflowExecutionException(
                    "intent-routing",
                    "client-disconnected",
                    "客户端已断开连接");
        }
        completeDirectMessage(
                message,
                requestId,
                runId,
                emitter,
                disconnected,
                conversationId,
                startedAt);
    }

    /**
     * 发送直接回复并把运行转换为成功终态。
     *
     * @param message 公开回复
     * @param requestId 请求标识
     * @param runId 运行主键
     * @param emitter SSE 发送器
     * @param disconnected 客户端断开状态
     * @param conversationId 会话主键
     * @param startedAt 运行开始时间
     */
    private void completeDirectMessage(
            String message,
            String requestId,
            long runId,
            SseEmitter emitter,
            AtomicBoolean disconnected,
            Long conversationId,
            Instant startedAt) {
        if (!send(
                emitter,
                "text_delta",
                eventData(
                        "eventType", "text_delta",
                        "runId", runId,
                        "text", message,
                        "delta", message),
                disconnected)) {
            throw new WorkflowExecutionException(
                    "intent-routing",
                    "client-disconnected",
                    "客户端已断开连接");
        }
        long durationMs = elapsedMillis(startedAt);
        boolean completed = completionService.completeRun(
                runId,
                conversationId,
                message,
                durationMs,
                List.of());
        if (completed) {
            send(
                    emitter,
                    "run_completed",
                    eventData(
                            "eventType", "run_completed",
                            "runId", runId,
                            "output", objectMapper.createObjectNode().put("output", message),
                            "finalOutput", objectMapper.createObjectNode().put("output", message),
                            "requestId", requestId,
                            "durationMs", durationMs),
                    disconnected);
        }
    }

    /**
     * 判断上游知识节点是否正常执行但没有有效命中。
     *
     * @param outputs 上游节点输出
     * @return 是否知识不足
     */
    private boolean knowledgeInsufficient(Map<String, JsonNode> outputs) {
        return outputs.values().stream().anyMatch(output ->
                output.has("insufficient")
                        && output.path("insufficient").asBoolean()
                        && !output.path("skippedByRoute").asBoolean(false));
    }

    /**
     * 返回配置的兜底话术或稳定默认话术。
     *
     * @param snapshot 执行快照
     * @return 兜底话术
     */
    private String fallbackMessage(AgentExecutionSnapshot snapshot) {
        String configured = blankToNull(snapshot.routingConfiguration().fallbackMessage());
        return configured == null
                ? "暂未检索到可靠知识，无法给出确定回答。"
                : configured;
    }

    /**
     * 从知识节点输出读取可持久化的库级使用事实。
     *
     * @param output 知识节点原始输出
     * @return 知识库使用事实
     */
    private List<KnowledgeUsageRecord> knowledgeUsageRecords(JsonNode output) {
        List<KnowledgeUsageRecord> usages = new ArrayList<>();
        for (JsonNode usage : output.path("knowledgeBaseUsages")) {
            double maximumScore = usage.path("maximumScore").asDouble(Double.NaN);
            usages.add(new KnowledgeUsageRecord(
                    usage.path("knowledgeBaseId").asLong(),
                    usage.path("retrievedCount").asInt(),
                    usage.path("hitCount").asInt(),
                    usage.path("citationCount").asInt(),
                    Double.isNaN(maximumScore) ? null : BigDecimal.valueOf(maximumScore),
                    blankToNull(usage.path("scoreType").asString(null)),
                    usage.path("citationCount").asInt() > 0));
        }
        return List.copyOf(usages);
    }

    /**
     * 根据节点上下文生成最小安全输入摘要。
     *
     * @param event 节点开始事件
     * @param defaultModelConfigId Agent 默认模型配置
     * @return 不包含系统提示词和完整工具参数的输入摘要
     */
    private JsonNode inputSummary(
            WorkflowEvent event,
            long defaultModelConfigId) {
        ObjectNode summary = objectMapper.createObjectNode();
        if (event.context() == null) {
            return summary;
        }
        var context = event.context();
        JsonNode config = context.config();
        switch (event.nodeType()) {
            case "START" -> {
                String message = upstreamMessage(context.upstreamOutputs());
                if (!message.isBlank()) {
                    summary.put("message", message);
                }
            }
            case "KNOWLEDGE" -> {
                summary.put("query", upstreamMessage(context.upstreamOutputs()));
                summary.put("mode", config.path("retrievalMode").asString("HYBRID"));
                summary.put(
                        "citationTokenBudget",
                        config.has("citationTokenBudget")
                                ? config.path("citationTokenBudget").asInt()
                                : 3000);
                if (config.has("queryOptimization")) {
                    summary.put(
                            "queryOptimization",
                            config.path("queryOptimization").asBoolean());
                }
                putIfNotNull(summary, "minimumRelevance", nullableScore(config));
                putIfNotNull(
                        summary,
                        "rerankModelConfigId",
                        nullablePositiveLong(config.path("rerankModelConfigId")));
                putIfNotNull(summary, "topK", nullablePositiveInteger(config.path("topK")));
                summary.put("sortStrategy", config.path("sortStrategy").asString("SCORE"));
                ArrayNode knowledgeBaseIds = objectMapper.createArrayNode();
                config.path("knowledgeBaseIds").forEach(id -> knowledgeBaseIds.add(id.asLong()));
                summary.set("knowledgeBaseIds", knowledgeBaseIds);
            }
            case "LLM" -> summary.put(
                    "modelConfigId",
                    config.has("modelConfigId")
                            ? config.path("modelConfigId").asLong()
                            : defaultModelConfigId);
            case "HTTP_TOOL" -> putIfNotNull(
                    summary,
                    "toolId",
                    nullablePositiveLong(config.path("toolId")));
            default -> {
                // 其他节点没有稳定的可展示输入字段，保留空摘要。
            }
        }
        return summary;
    }

    /**
     * 从上游节点输出中读取用户问题。
     *
     * @param upstreamOutputs 上游节点输出
     * @return 用户问题或空字符串
     */
    private String upstreamMessage(Map<String, JsonNode> upstreamOutputs) {
        for (JsonNode output : upstreamOutputs.values()) {
            String message = output.path("message").asString("");
            if (!message.isBlank()) {
                return sanitizer.sanitizeText(message);
            }
        }
        return "";
    }

    /**
     * 将检索引用转换为运行时 JSON。
     *
     * @param citation 检索引用
     * @param includeContent 是否保留供模型使用的正文
     * @return 引用 JSON
     */
    private ObjectNode citationJson(Citation citation, boolean includeContent) {
        ObjectNode result = objectMapper.createObjectNode()
                .put("documentId", citation.documentId())
                .put("documentName", citation.documentName())
                .put("chunkId", citation.chunkId())
                .put("position", citation.position())
                .put("chunkNumber", citation.chunkNumber())
                .put("tokenCount", citation.tokenCount())
                .put("indexVersion", citation.indexVersion());
        if (citation.headingPath() != null) {
            result.put("headingPath", citation.headingPath());
        }
        putIfNotNull(result, "pageNumber", citation.pageNumber());
        putIfNotNull(result, "semanticScore", citation.semanticScore());
        putIfNotNull(result, "keywordScore", citation.keywordScore());
        putIfNotNull(result, "rrfScore", citation.rrfScore());
        putIfNotNull(result, "rerankScore", citation.rerankScore());
        putIfNotNull(result, "finalScoreType", citation.finalScoreType());
        putIfNotNull(result, "matchedIndexType", citation.matchedIndexType());
        putIfNotNull(result, "matchedQuestion", citation.matchedQuestion());
        putIfNotNull(result, "matchedAnswer", citation.matchedAnswer());
        if (includeContent) {
            result.put("content", citation.content());
        } else {
            result.put("contentPreview", citationPreview(citation.content()));
        }
        return result;
    }

    /**
     * 生成适合引用详情展示的紧凑正文摘要。
     *
     * @param content 原始分片正文
     * @return 去除多余空白且限制长度的摘要
     */
    private String citationPreview(String content) {
        if (content == null || content.isBlank()) {
            return "";
        }
        String normalized = content.replaceAll("\\s+", " ").trim();
        if (normalized.length() <= CITATION_PREVIEW_MAX_CHARACTERS) {
            return normalized;
        }
        return normalized.substring(0, CITATION_PREVIEW_MAX_CHARACTERS) + "…";
    }

    /**
     * 生成稳定引用去重键。
     *
     * @param citation 已脱敏引用
     * @return 去重键
     */
    private String citationKey(JsonNode citation) {
        long documentId = citation.path("documentId").asLong();
        long chunkId = citation.path("chunkId").asLong();
        long indexVersion = citation.path("indexVersion").asLong();
        if (documentId > 0 && chunkId > 0 && indexVersion > 0) {
            return documentId + ":" + chunkId + ":" + indexVersion;
        }
        return citation.path("documentName").asText()
                + ":" + citation.path("position").asText()
                + ":" + citation.path("headingPath").asText();
    }

    /**
     * 解析条件或模板变量，首段为上游节点 ID。
     *
     * @param reference 变量引用
     * @param outputs 上游输出
     * @return JSON 值或缺失节点
     */
    private JsonNode resolveVariable(
            String reference,
            Map<String, JsonNode> outputs) {
        int dot = reference.indexOf('.');
        String nodeId = dot < 0 ? reference : reference.substring(0, dot);
        JsonNode value = outputs.get(nodeId);
        if (value == null) {
            return objectMapper.getNodeFactory().missingNode();
        }
        if (dot < 0) {
            return value;
        }
        String pointer = "/" + reference.substring(dot + 1).replace(".", "/");
        return value.at(pointer);
    }

    /**
     * 判断文本或数组是否包含期望值。
     *
     * @param actual 实际值
     * @param expected 期望值
     * @return 是否包含
     */
    private boolean contains(JsonNode actual, JsonNode expected) {
        if (actual.isString()) {
            return actual.asString().contains(expected.asString());
        }
        if (actual.isArray()) {
            for (JsonNode item : actual) {
                if (item.equals(expected)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 渲染结束节点变量模板。
     *
     * @param template 输出模板
     * @param outputs 上游输出
     * @return 渲染文本
     */
    private String renderTemplate(String template, Map<String, JsonNode> outputs) {
        Matcher matcher = TEMPLATE_VARIABLE.matcher(template);
        StringBuilder rendered = new StringBuilder();
        while (matcher.find()) {
            JsonNode value = resolveVariable(matcher.group(1), outputs);
            if (value.isMissingNode() || value.isNull()) {
                throw new IllegalArgumentException("结束节点引用的变量不存在");
            }
            matcher.appendReplacement(
                    rendered,
                    Matcher.quoteReplacement(value.isValueNode()
                            ? value.asString()
                            : value.toString()));
        }
        matcher.appendTail(rendered);
        return rendered.toString();
    }

    /**
     * 获取最后一个已执行上游节点的文本输出。
     *
     * @param outputs 上游输出
     * @return 文本输出
     */
    private String lastOutputText(Map<String, JsonNode> outputs) {
        JsonNode last = null;
        for (JsonNode output : outputs.values()) {
            last = output;
        }
        if (last == null) {
            return "";
        }
        return last.path("output").isValueNode()
                ? last.path("output").asString()
                : last.toString();
    }

    /**
     * 将上游输出序列化为模型上下文。
     *
     * @param outputs 上游输出
     * @return JSON 文本
     */
    private String contextJson(Map<String, JsonNode> outputs) {
        return writeJson(outputs);
    }

    /**
     * 组合非空系统提示词。
     *
     * @param prompts 提示词
     * @return 组合提示词
     */
    private String joinPrompt(String... prompts) {
        List<String> values = new ArrayList<>();
        for (String prompt : prompts) {
            if (prompt != null && !prompt.isBlank()) {
                values.add(prompt.trim());
            }
        }
        return String.join("\n\n", values);
    }

    /**
     * 固化渠道允许使用的知识库范围，空集合表示禁止使用知识库。
     *
     * @param knowledgeBaseIds 渠道知识库主键，可为空表示不限制
     * @return 固化后的知识库范围
     */
    private Set<Long> normalizeKnowledgeBaseScope(Set<Long> knowledgeBaseIds) {
        if (knowledgeBaseIds == null) {
            return null;
        }
        for (Long knowledgeBaseId : knowledgeBaseIds) {
            if (knowledgeBaseId == null || knowledgeBaseId <= 0) {
                throw new IllegalArgumentException("渠道知识库主键必须为正数");
            }
        }
        return Set.copyOf(knowledgeBaseIds);
    }

    /**
     * 读取可选正数主键。
     *
     * @param value JSON 值
     * @return 主键或空值
     */
    private Long nullablePositiveLong(JsonNode value) {
        long id = value.asLong(0);
        return id > 0 ? id : null;
    }

    /**
     * 读取可选正整数。
     *
     * @param value JSON 值
     * @return 正整数或空值
     */
    private Integer nullablePositiveInteger(JsonNode value) {
        int number = value.asInt(0);
        return number > 0 ? number : null;
    }

    /**
     * 兼容前端 minimumScore 和设计文档 minimumRelevance 字段。
     *
     * @param config 节点配置
     * @return 最低相关度或空值
     */
    private Double nullableScore(JsonNode config) {
        JsonNode value = config.has("minimumRelevance")
                ? config.path("minimumRelevance")
                : config.path("minimumScore");
        return value.isNumber() ? value.asDouble() : null;
    }

    /**
     * 查询并转换同一会话最近的有限条消息。
     *
     * @param conversationId 会话主键
     * @param limit 最大消息数量
     * @return 模型消息
     */
    private List<ChatMessage> recentConversation(Long conversationId, int limit) {
        if (conversationId == null || limit == 0) {
            return List.of();
        }
        List<AgentMessageEntity> recent = new ArrayList<>(messageMapper.selectList(
                Wrappers.<AgentMessageEntity>lambdaQuery()
                        .eq(
                                AgentMessageEntity::getConversationId,
                                conversationId)
                        .orderByDesc(AgentMessageEntity::getId)
                        .last("LIMIT " + limit)));
        Collections.reverse(recent);
        return recent.stream()
                .map(message -> new ChatMessage(
                        message.getRole().toLowerCase(Locale.ROOT),
                        message.getContent()))
                .toList();
    }

    /**
     * 解析运行使用的会话主键，匿名场景按调用方会话标识创建或复用。
     *
     * @param agentId Agent 主键
     * @param source 工作流来源
     * @param executionVersion 工作流版本
     * @param sessionId 会话标识
     * @param conversationId 已校验门户会话主键
     * @return 会话主键或空值
     */
    private Long resolveConversationId(
            long agentId,
            String source,
            long executionVersion,
            String sessionId,
            Long conversationId) {
        if (conversationId != null) {
            return conversationId;
        }
        if (sessionId == null) {
            return null;
        }
        Long anonymousConversationId = conversationMapper.upsertAnonymousConversation(
                agentId,
                source,
                executionVersion,
                sessionId);
        if (anonymousConversationId == null) {
            throw new HaozGptProblemException(
                    org.springframework.http.HttpStatus.CONFLICT,
                    "conversation-session-conflict",
                    "会话标识不可用",
                    "该会话标识无法用于当前调用");
        }
        return anonymousConversationId;
    }

    /**
     * 使用 MyBatis-Plus 追加消息并刷新会话活动时间。
     *
     * @param conversationId 会话主键
     * @param role 消息角色
     * @param content 消息正文
     * @param runId 可选运行主键
     * @param citations 引用数组
     * @return 新消息主键
     */
    private Long appendConversationMessage(
            long conversationId,
            String role,
            String content,
            Long runId,
            JsonNode citations) {
        AgentMessageEntity message = new AgentMessageEntity();
        message.setConversationId(conversationId);
        message.setRole(role);
        message.setContent(content);
        message.setRunId(runId);
        message.setCitations(writeJson(citations));
        messageMapper.insert(message);
        conversationMapper.touchConversation(conversationId);
        return message.getId();
    }

    /**
     * 返回人工客服正在处理的即时结果，不创建 Agent 运行。
     *
     * @param conversationId 会话主键
     * @param detached 是否为无 SSE 消费者的后台入口
     * @return 不含运行主键的启动结果
     */
    private RunStart humanServiceActive(
            long conversationId,
            boolean detached) {
        if (detached) {
            return new RunStart(null, null, null);
        }
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MILLIS);
        AtomicBoolean disconnected = new AtomicBoolean();
        send(
                emitter,
                "human_service_active",
                eventData(
                        "eventType", "human_service_active",
                        "conversationId", conversationId),
                disconnected);
        emitter.complete();
        return new RunStart(null, emitter, null);
    }

    /**
     * 将消息限制在数据库首版正文上限内。
     *
     * @param message 原始消息
     * @return 可保存消息
     */
    private String boundedMessage(String message) {
        return message.length() <= MAX_MESSAGE_CHARACTERS
                ? message
                : message.substring(0, MAX_MESSAGE_CHARACTERS);
    }

    /**
     * 在消息正文上限内累积已经发送的文本增量。
     *
     * @param target 已发送文本
     * @param delta 新文本增量
     */
    private void appendBoundedText(StringBuilder target, String delta) {
        if (delta == null || delta.isEmpty() || target.length() >= MAX_MESSAGE_CHARACTERS) {
            return;
        }
        int remaining = MAX_MESSAGE_CHARACTERS - target.length();
        target.append(delta, 0, Math.min(delta.length(), remaining));
    }

    /**
     * 将最终 JSON 转换为数据库文本输出。
     *
     * @param finalOutput 最终输出
     * @return 文本
     */
    private String finalOutputText(JsonNode finalOutput) {
        JsonNode output = finalOutput.path("output");
        return output.isValueNode() ? output.asString() : finalOutput.toString();
    }

    /**
     * 向 SSE 客户端发送结构化事件。
     *
     * @param emitter SSE 发送器
     * @param eventType 事件类型
     * @param data 事件数据
     * @param disconnected 客户端断开状态
     * @return 是否发送成功
     */
    private boolean send(
            SseEmitter emitter,
            String eventType,
            Map<String, Object> data,
            AtomicBoolean disconnected) {
        if (emitter == null) {
            return true;
        }
        if (disconnected.get()) {
            return false;
        }
        try {
            emitter.send(SseEmitter.event().name(eventType).data(data));
            return true;
        } catch (IOException | IllegalStateException exception) {
            disconnected.set(true);
            return false;
        }
    }

    /**
     * 运行入口携带的渠道和平台 Key 事实。
     *
     * @param channelId 渠道主键
     * @param apiKeyId 平台 API Key 主键
     */
    public record RunAccessContext(Long channelId, Long apiKeyId) {
    }

    /**
     * 运行创建结果。
     *
     * @param runId 运行主键
     * @param emitter 可选 SSE 发送器
     */
    public record PortalRunStart(
            SseEmitter emitter,
            Long userMessageId) {
    }

    private record RunStart(
            Long runId,
            SseEmitter emitter,
            Long userMessageId) {
    }

    /**
     * 创建事件字段映射。
     *
     * @param values 交替排列的字段名和值
     * @return 事件字段
     */
    private Map<String, Object> eventData(Object... values) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index < values.length; index += 2) {
            putIfNotNull(result, String.valueOf(values[index]), values[index + 1]);
        }
        return result;
    }

    /**
     * 只写入非空事件字段。
     *
     * @param target 目标映射
     * @param key 字段名
     * @param value 字段值
     */
    private void putIfNotNull(
            Map<String, Object> target,
            String key,
            Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    /**
     * 将模型真实元数据写入 JSON 摘要，缺失值不生成伪造字段。
     *
     * @param target JSON 摘要
     * @param key 字段名
     * @param value 字段值
     */
    private void putIfNotNull(
            ObjectNode target,
            String key,
            Object value) {
        if (value != null) {
            target.set(key, objectMapper.valueToTree(value));
        }
    }

    /**
     * 创建不包含提示词和原始响应的模型节点摘要。
     *
     * @param output 模型节点输出
     * @return 安全摘要
     */
    private ObjectNode llmOutputSummary(JsonNode output) {
        ObjectNode summary = objectMapper.createObjectNode()
                .put("summary", "模型回答完成")
                .put("characters", output.path("output").asString("").length());
        putIfNotNull(summary, "model", output.get("model"));
        putIfNotNull(summary, "finishReason", output.get("finishReason"));
        putIfNotNull(summary, "promptTokens", output.get("promptTokens"));
        putIfNotNull(summary, "completionTokens", output.get("completionTokens"));
        putIfNotNull(summary, "providerRequestId", output.get("providerRequestId"));
        putIfNotNull(summary, "firstTokenLatencyMs", output.get("firstTokenLatencyMs"));
        putIfNotNull(summary, "totalLatencyMs", output.get("totalLatencyMs"));
        summary.put(
                "fallbackApplied",
                output.path("fallbackApplied").asBoolean(false));
        summary.put("modelCalled", output.path("modelCalled").asBoolean(true));
        return summary;
    }

    /**
     * 将值序列化为 JSON。
     *
     * @param value 待序列化值
     * @return JSON 文本
     */
    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("运行数据无法序列化", exception);
        }
    }

    /**
     * 计算非负耗时。
     *
     * @param startedAt 开始时间
     * @return 毫秒数
     */
    private long elapsedMillis(Instant startedAt) {
        return Math.max(0L, Duration.between(startedAt, Instant.now()).toMillis());
    }

    /**
     * 把空白文本转换为空值。
     *
     * @param value 输入文本
     * @return 非空文本或空值
     */
    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
