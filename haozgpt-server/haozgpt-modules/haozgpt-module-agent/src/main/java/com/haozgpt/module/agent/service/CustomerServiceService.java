package com.haozgpt.module.agent.service;

import com.haozgpt.ai.core.model.ChatMessage;
import com.haozgpt.module.agent.repository.CustomerServiceRepository;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.ConversationDetail;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.ConversationPage;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.ConversationState;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.CustomerMessage;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.RecommendationContext;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.ServiceRecord;
import com.haozgpt.module.agent.repository.CustomerServiceRepository.ServiceRecordCommand;
import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.web.error.HaozGptProblemException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 管理人工客服接管、消息和追加服务记录。
 */
@Service
public class CustomerServiceService {

    private static final int MAX_MESSAGE_CHARACTERS = 20000;
    private static final Set<String> STATUSES =
            Set.of("BOT", "WAITING_HUMAN", "HUMAN", "ENDED");
    private static final String RECOMMENDATION_PROMPT =
            "你是人工客服辅助工具。根据最近对话生成一条简洁、可编辑的回复草稿。"
                    + "只输出草稿，不声称已经执行未完成的操作。";

    private final CustomerServiceRepository repository;
    private final CurrentAdministratorApi currentAdministratorApi;
    private final AgentModelInvoker modelInvoker;
    private final AgentRunSanitizer sanitizer;
    private final ObjectMapper objectMapper;

    /**
     * 创建人工客服服务。
     *
     * @param repository 人工客服仓储
     * @param currentAdministratorApi 当前管理员接口
     * @param modelInvoker Agent 模型调用器
     * @param sanitizer 运行数据脱敏器
     * @param objectMapper JSON 编解码器
     */
    public CustomerServiceService(
            CustomerServiceRepository repository,
            CurrentAdministratorApi currentAdministratorApi,
            AgentModelInvoker modelInvoker,
            AgentRunSanitizer sanitizer,
            ObjectMapper objectMapper) {
        this.repository = repository;
        this.currentAdministratorApi = currentAdministratorApi;
        this.modelInvoker = modelInvoker;
        this.sanitizer = sanitizer;
        this.objectMapper = objectMapper;
    }

    /**
     * 分页查询客服会话。
     *
     * @param query 查询条件
     * @return 客服会话分页
     */
    public ConversationPage list(CustomerServiceQuery query) {
        String status = normalizeStatus(query.status(), true);
        return repository.listConversations(
                query.page(),
                query.size(),
                status,
                query.assignedUserId());
    }

    /**
     * 查询客服会话、消息和服务记录。
     *
     * @param conversationId 会话主键
     * @return 客服会话详情
     */
    public ConversationDetail detail(long conversationId) {
        ConversationState conversation = requireConversation(conversationId);
        return new ConversationDetail(
                conversation,
                repository.findMessages(conversationId),
                repository.findRecords(conversationId));
    }

    /**
     * 将机器人会话转入等待人工状态。
     *
     * @param conversationId 会话主键
     * @param reason 转接原因
     * @return 当前会话状态
     */
    @Transactional
    public ConversationState requestTransfer(
            long conversationId,
            String reason) {
        ConversationState conversation = lockConversation(conversationId);
        if ("WAITING_HUMAN".equals(conversation.serviceStatus())
                || "HUMAN".equals(conversation.serviceStatus())) {
            return conversation;
        }
        requireStatus(conversation, "BOT");
        ObjectNode metadata = objectMapper.createObjectNode();
        if (reason != null && !reason.isBlank()) {
            metadata.put("reason", sanitizer.sanitizeText(reason.trim()));
        }
        return transition(
                conversation,
                "WAITING_HUMAN",
                null,
                null,
                "TRANSFER_REQUESTED",
                null,
                metadata);
    }

    /**
     * 由当前管理员接管一条等待会话。
     *
     * @param conversationId 会话主键
     * @return 接管后的会话状态
     */
    @Transactional
    public ConversationState claim(long conversationId) {
        long operatorUserId = currentAdministratorApi.currentAdministratorId();
        ConversationState conversation = lockConversation(conversationId);
        requireStatus(conversation, "WAITING_HUMAN");
        return transition(
                conversation,
                "HUMAN",
                operatorUserId,
                operatorUserId,
                "CLAIMED",
                null,
                objectMapper.createObjectNode());
    }

    /**
     * 当前处理人释放会话并恢复机器人服务。
     *
     * @param conversationId 会话主键
     * @return 释放后的会话状态
     */
    @Transactional
    public ConversationState release(long conversationId) {
        long operatorUserId = currentAdministratorApi.currentAdministratorId();
        ConversationState conversation = lockConversation(conversationId);
        requireAssignedHuman(conversation, operatorUserId);
        return transition(
                conversation,
                "BOT",
                null,
                operatorUserId,
                "RELEASED",
                null,
                objectMapper.createObjectNode());
    }

    /**
     * 结束等待中或已接管的人工服务会话。
     *
     * @param conversationId 会话主键
     * @return 结束后的会话状态
     */
    @Transactional
    public ConversationState end(long conversationId) {
        long operatorUserId = currentAdministratorApi.currentAdministratorId();
        ConversationState conversation = lockConversation(conversationId);
        if ("HUMAN".equals(conversation.serviceStatus())) {
            requireAssignedHuman(conversation, operatorUserId);
        } else {
            requireStatus(conversation, "WAITING_HUMAN");
        }
        return transition(
                conversation,
                "ENDED",
                null,
                operatorUserId,
                "ENDED",
                null,
                objectMapper.createObjectNode());
    }

    /**
     * 追加一条客服备注。
     *
     * @param conversationId 会话主键
     * @param note 备注内容
     * @return 新客服记录
     */
    @Transactional
    public ServiceRecord addNote(long conversationId, String note) {
        long operatorUserId = currentAdministratorApi.currentAdministratorId();
        ConversationState conversation = lockConversation(conversationId);
        rejectEnded(conversation);
        if ("HUMAN".equals(conversation.serviceStatus())) {
            requireAssignedHuman(conversation, operatorUserId);
        }
        return repository.appendRecord(new ServiceRecordCommand(
                conversationId,
                "NOTE_ADDED",
                operatorUserId,
                null,
                null,
                sanitizer.sanitizeText(requireContent(note, "备注内容不能为空")),
                objectMapper.createObjectNode()));
    }

    /**
     * 发送一条人工客服消息并追加发送记录。
     *
     * @param conversationId 会话主键
     * @param content 消息正文
     * @return 新人工消息
     */
    @Transactional
    public CustomerMessage sendMessage(
            long conversationId,
            String content) {
        long operatorUserId = currentAdministratorApi.currentAdministratorId();
        ConversationState conversation = lockConversation(conversationId);
        requireAssignedHuman(conversation, operatorUserId);
        String safeContent = sanitizer.sanitizeText(
                requireContent(content, "人工消息不能为空"));
        CustomerMessage message = repository.appendMessage(
                conversationId,
                "HUMAN",
                safeContent,
                operatorUserId);
        repository.appendRecord(new ServiceRecordCommand(
                conversationId,
                "MESSAGE_SENT",
                operatorUserId,
                null,
                null,
                null,
                objectMapper.createObjectNode().put("messageId", message.id())));
        return message;
    }

    /**
     * 生成一条推荐回答草稿，不自动写入会话消息。
     *
     * @param conversationId 会话主键
     * @return 推荐回答草稿
     */
    @Transactional
    public RecommendationDraft recommend(long conversationId) {
        long operatorUserId = currentAdministratorApi.currentAdministratorId();
        ConversationState conversation = lockConversation(conversationId);
        requireAssignedHuman(conversation, operatorUserId);
        RecommendationContext context = repository
                .findRecommendationContext(conversationId)
                .orElseThrow(this::notFound);
        List<ChatMessage> messages = context.messages().stream()
                .map(message -> new ChatMessage(
                        "USER".equals(message.role()) ? "user" : "assistant",
                        message.content()))
                .toList();
        String draft = sanitizer.sanitizeText(modelInvoker.chat(
                        context.modelConfigId(),
                        RECOMMENDATION_PROMPT,
                        "请生成下一条人工客服回复草稿。",
                        messages,
                        delta -> {
                        })
                .content()
                .trim());
        if (draft.isBlank()) {
            throw new HaozGptProblemException(
                    HttpStatus.UNPROCESSABLE_CONTENT,
                    "customer-service-recommendation-empty",
                    "推荐回答生成失败",
                    "模型没有返回可用的推荐回答草稿");
        }
        ObjectNode metadata = objectMapper.createObjectNode()
                .put("draft", draft)
                .put("draftLength", draft.length());
        repository.appendRecord(new ServiceRecordCommand(
                conversationId,
                "RECOMMENDATION_GENERATED",
                operatorUserId,
                null,
                null,
                null,
                sanitizer.sanitize(metadata)));
        return new RecommendationDraft(draft);
    }

    /**
     * 人工等待或接管期间保存用户消息并阻止 Agent 运行。
     *
     * @param conversationId 会话主键
     * @param content 用户消息
     * @return 是否已由人工服务链路接收
     */
    @Transactional
    public boolean acceptHumanMessage(
            long conversationId,
            String content) {
        ConversationState conversation = lockConversation(conversationId);
        if ("ENDED".equals(conversation.serviceStatus())) {
            throw conflict(
                    "customer-service-conversation-ended",
                    "人工服务会话已结束");
        }
        if (!Set.of("WAITING_HUMAN", "HUMAN")
                .contains(conversation.serviceStatus())) {
            return false;
        }
        repository.appendMessage(
                conversationId,
                "USER",
                requireContent(content, "用户消息不能为空"),
                null);
        return true;
    }

    /**
     * 使用行锁查询客服会话。
     *
     * @param conversationId 会话主键
     * @return 已锁定会话
     */
    private ConversationState lockConversation(long conversationId) {
        return repository.lockConversation(conversationId)
                .orElseThrow(this::notFound);
    }

    /**
     * 查询客服会话。
     *
     * @param conversationId 会话主键
     * @return 客服会话
     */
    private ConversationState requireConversation(long conversationId) {
        return repository.findConversation(conversationId)
                .orElseThrow(this::notFound);
    }

    /**
     * 执行一次已加锁的客服状态转换并追加记录。
     *
     * @param conversation 原会话状态
     * @param targetStatus 目标状态
     * @param assignedUserId 目标处理人
     * @param operatorUserId 操作人主键
     * @param actionType 动作类型
     * @param note 可选说明
     * @param metadata 脱敏元数据
     * @return 新会话状态
     */
    private ConversationState transition(
            ConversationState conversation,
            String targetStatus,
            Long assignedUserId,
            Long operatorUserId,
            String actionType,
            String note,
            ObjectNode metadata) {
        repository.updateState(
                conversation.id(),
                targetStatus,
                assignedUserId);
        repository.appendRecord(new ServiceRecordCommand(
                conversation.id(),
                actionType,
                operatorUserId,
                conversation.serviceStatus(),
                targetStatus,
                note,
                metadata));
        return repository.findConversation(conversation.id())
                .orElseGet(() -> new ConversationState(
                        conversation.id(),
                        conversation.agentId(),
                        conversation.agentName(),
                        conversation.channelId(),
                        conversation.title(),
                        conversation.subjectDisplayName(),
                        targetStatus,
                        assignedUserId,
                        conversation.updatedAt()));
    }

    /**
     * 要求会话处于指定状态。
     *
     * @param conversation 当前会话
     * @param expectedStatus 预期状态
     */
    private void requireStatus(
            ConversationState conversation,
            String expectedStatus) {
        if (!expectedStatus.equals(conversation.serviceStatus())) {
            throw conflict(
                    "customer-service-state-conflict",
                    "当前会话状态不允许执行该客服操作");
        }
    }

    /**
     * 要求会话由当前管理员人工接管。
     *
     * @param conversation 当前会话
     * @param operatorUserId 当前管理员主键
     */
    private void requireAssignedHuman(
            ConversationState conversation,
            long operatorUserId) {
        requireStatus(conversation, "HUMAN");
        if (conversation.assignedUserId() == null
                || conversation.assignedUserId() != operatorUserId) {
            throw conflict(
                    "customer-service-assignee-conflict",
                    "当前会话已由其他客服接管");
        }
    }

    /**
     * 拒绝已结束会话继续写入客服动作。
     *
     * @param conversation 当前会话
     */
    private void rejectEnded(ConversationState conversation) {
        if ("ENDED".equals(conversation.serviceStatus())) {
            throw conflict(
                    "customer-service-conversation-ended",
                    "人工服务会话已结束");
        }
    }

    /**
     * 校验并限制消息或备注长度。
     *
     * @param content 原始内容
     * @param emptyMessage 空内容错误
     * @return 规范化内容
     */
    private String requireContent(String content, String emptyMessage) {
        if (content == null || content.isBlank()) {
            throw new HaozGptProblemException(
                    HttpStatus.BAD_REQUEST,
                    "customer-service-content-invalid",
                    "客服内容无效",
                    emptyMessage);
        }
        String normalized = content.trim();
        if (normalized.length() > MAX_MESSAGE_CHARACTERS) {
            throw new HaozGptProblemException(
                    HttpStatus.BAD_REQUEST,
                    "customer-service-content-too-long",
                    "客服内容过长",
                    "客服内容不能超过 20000 个字符");
        }
        return normalized;
    }

    /**
     * 规范化可选客服状态。
     *
     * @param status 原始状态
     * @param nullable 是否允许空值
     * @return 规范化状态
     */
    private String normalizeStatus(String status, boolean nullable) {
        if (status == null || status.isBlank()) {
            return nullable ? null : "BOT";
        }
        String normalized = status.trim().toUpperCase(Locale.ROOT);
        if (!STATUSES.contains(normalized)) {
            throw new HaozGptProblemException(
                    HttpStatus.BAD_REQUEST,
                    "customer-service-status-invalid",
                    "客服状态无效",
                    "客服状态只能是 BOT、WAITING_HUMAN、HUMAN 或 ENDED");
        }
        return normalized;
    }

    /**
     * 创建客服会话不存在异常。
     *
     * @return 业务异常
     */
    private HaozGptProblemException notFound() {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "customer-service-conversation-not-found",
                "客服会话不存在",
                "请求的客服会话不存在");
    }

    /**
     * 创建客服状态冲突异常。
     *
     * @param type 错误类型
     * @param detail 错误说明
     * @return 业务异常
     */
    private HaozGptProblemException conflict(String type, String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                type,
                "客服会话状态冲突",
                detail);
    }

    public record CustomerServiceQuery(
            int page,
            int size,
            String status,
            Long assignedUserId) {
    }

    public record RecommendationDraft(String draft) {
    }
}
