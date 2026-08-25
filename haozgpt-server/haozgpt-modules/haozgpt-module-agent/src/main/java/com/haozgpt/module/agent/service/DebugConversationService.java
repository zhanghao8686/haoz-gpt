package com.haozgpt.module.agent.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.haozgpt.module.agent.repository.entity.AgentConversationEntity;
import com.haozgpt.module.agent.repository.entity.AgentMessageEntity;
import com.haozgpt.module.agent.repository.mapper.AgentConversationMapper;
import com.haozgpt.module.agent.repository.mapper.AgentConversationMapper.DebugConversationRow;
import com.haozgpt.module.agent.repository.mapper.AgentMessageMapper;
import com.haozgpt.module.agent.repository.mapper.AgentMessageMapper.PortalMessageRow;
import com.haozgpt.module.system.api.ArchiveReferenceGuardApi;
import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 管理员调试会话服务。
 */
@Service
public class DebugConversationService {

    private static final String DEFAULT_TITLE = "新对话";
    private static final int MAX_TITLE_CODE_POINTS = 40;

    private final CurrentAdministratorApi currentAdministratorApi;
    private final AgentDraftService agentDraftService;
    private final AgentRunService agentRunService;
    private final AgentConversationMapper conversationMapper;
    private final AgentMessageMapper messageMapper;
    private final ArchiveReferenceGuardApi archiveReferenceGuardApi;
    private final ObjectMapper objectMapper;

    /**
     * 创建调试会话服务。
     *
     * @param currentAdministratorApi 当前管理员接口
     * @param agentDraftService Agent 草稿服务
     * @param agentRunService Agent 运行服务
     * @param conversationMapper 会话 Mapper
     * @param messageMapper 消息 Mapper
     * @param archiveReferenceGuardApi 归档引用守卫
     * @param objectMapper JSON 编解码器
     */
    public DebugConversationService(
            CurrentAdministratorApi currentAdministratorApi,
            AgentDraftService agentDraftService,
            AgentRunService agentRunService,
            AgentConversationMapper conversationMapper,
            AgentMessageMapper messageMapper,
            ArchiveReferenceGuardApi archiveReferenceGuardApi,
            ObjectMapper objectMapper) {
        this.currentAdministratorApi = currentAdministratorApi;
        this.agentDraftService = agentDraftService;
        this.agentRunService = agentRunService;
        this.conversationMapper = conversationMapper;
        this.messageMapper = messageMapper;
        this.archiveReferenceGuardApi = archiveReferenceGuardApi;
        this.objectMapper = objectMapper;
    }

    /**
     * 创建一个绑定当前草稿版本的管理员调试会话。
     *
     * @param agentId Agent 主键
     * @return 调试会话摘要
     */
    @Transactional
    public DebugConversationSummary create(long agentId) {
        long ownerUserId = currentAdministratorApi.currentAdministratorId();
        AgentExecutionSnapshot snapshot = agentDraftService.prepareDraftRun(agentId);
        AgentConversationEntity conversation = new AgentConversationEntity();
        conversation.setAgentId(agentId);
        conversation.setWorkflowSource("DRAFT");
        conversation.setWorkflowVersion(snapshot.definitionVersion());
        conversation.setConversationScope("DEBUG");
        conversation.setSessionId(UUID.randomUUID().toString());
        conversation.setOwnerUserId(ownerUserId);
        conversation.setTitle(DEFAULT_TITLE);
        conversationMapper.insert(conversation);
        return toSummary(
                new DebugConversationRow(
                        conversation.getId(),
                        conversation.getTitle(),
                        agentId,
                        snapshot.agentName(),
                        snapshot.definitionVersion(),
                        conversation.getSessionId(),
                        ownerUserId,
                        "DEBUG",
                        conversation.getCreatedAt(),
                        conversation.getUpdatedAt()));
    }

    /**
     * 查询当前管理员拥有的调试会话及其消息。
     *
     * @param agentId Agent 主键
     * @param conversationId 会话主键
     * @return 调试会话详情
     */
    public DebugConversationDetail get(long agentId, long conversationId) {
        DebugConversationRow conversation = requireOwnedConversation(
                agentId,
                conversationId);
        List<DebugMessageView> messages = messageMapper
                .selectPortalMessages(conversationId)
                .stream()
                .map(this::toMessageView)
                .toList();
        return new DebugConversationDetail(
                conversation.id(),
                conversation.title(),
                conversation.agentId(),
                conversation.agentName(),
                conversation.draftVersion(),
                conversation.sessionId(),
                conversation.createdAt(),
                conversation.updatedAt(),
                messages);
    }

    /**
     * 删除当前管理员拥有的调试会话，保留运行审计记录。
     *
     * @param agentId Agent 主键
     * @param conversationId 会话主键
     */
    @Transactional
    public void delete(long agentId, long conversationId) {
        DebugConversationRow conversation = requireOwnedConversationForUpdate(
                agentId,
                conversationId);
        rejectRunningConversation(conversation.id());
        rejectArchivedConversationReferences(conversation.id());
        conversationMapper.deleteById(conversation.id());
    }

    /**
     * 使用最新已保存草稿启动调试会话运行。
     *
     * @param agentId Agent 主键
     * @param conversationId 会话主键
     * @param message 用户消息
     * @param requestId 请求标识
     * @return SSE 事件流
     */
    @Transactional
    public SseEmitter startRun(
            long agentId,
            long conversationId,
            String message,
            String requestId) {
        DebugConversationRow conversation = requireOwnedConversationForUpdate(
                agentId,
                conversationId);
        rejectRunningConversation(conversation.id());
        AgentExecutionSnapshot snapshot = agentDraftService.prepareDraftRun(agentId);
        conversationMapper.updateDebugDraftVersion(
                conversation.id(),
                snapshot.definitionVersion());
        updateFirstMessageTitle(conversation, message);
        return agentRunService.startDebugConversationRun(
                snapshot,
                conversation.id(),
                message,
                conversation.sessionId(),
                requestId);
    }

    /**
     * 查询并校验调试会话归属。
     *
     * @param agentId Agent 主键
     * @param conversationId 会话主键
     * @return 调试会话
     */
    private DebugConversationRow requireOwnedConversation(
            long agentId,
            long conversationId) {
        long ownerUserId = currentAdministratorApi.currentAdministratorId();
        DebugConversationRow conversation =
                conversationMapper.selectOwnedDebugConversation(
                        agentId,
                        conversationId,
                        ownerUserId);
        if (conversation == null) {
            throw notFound();
        }
        return conversation;
    }

    /**
     * 锁定并校验调试会话归属。
     *
     * @param agentId Agent 主键
     * @param conversationId 会话主键
     * @return 调试会话
     */
    private DebugConversationRow requireOwnedConversationForUpdate(
            long agentId,
            long conversationId) {
        long ownerUserId = currentAdministratorApi.currentAdministratorId();
        DebugConversationRow conversation =
                conversationMapper.selectOwnedDebugConversationForUpdate(
                        agentId,
                        conversationId,
                        ownerUserId);
        if (conversation == null) {
            throw notFound();
        }
        return conversation;
    }

    /**
     * 拒绝删除或运行已有运行中的调试会话。
     *
     * @param conversationId 会话主键
     */
    private void rejectRunningConversation(long conversationId) {
        if (!conversationMapper.hasRunningRun(conversationId)) {
            return;
        }
        throw new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "conversation-run-active",
                "会话正在运行",
                "请等待当前回答结束后再操作会话");
    }

    /**
     * 拒绝删除仍被冷存储子资源引用的调试会话。
     *
     * @param conversationId 会话主键
     */
    private void rejectArchivedConversationReferences(long conversationId) {
        if (!archiveReferenceGuardApi.hasExternalReferences(
                "AGENT_CONVERSATION",
                Long.toString(conversationId))) {
            return;
        }
        throw new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "conversation-archive-reference",
                "会话仍被归档数据引用",
                "请先恢复或处置关联归档数据后再删除会话");
    }

    /**
     * 在第一条用户消息到来时生成会话标题。
     *
     * @param conversation 调试会话
     * @param message 用户消息
     */
    private void updateFirstMessageTitle(
            DebugConversationRow conversation,
            String message) {
        if (!DEFAULT_TITLE.equals(conversation.title())) {
            return;
        }
        long messageCount = messageMapper.selectCount(
                Wrappers.<AgentMessageEntity>lambdaQuery()
                        .eq(
                                AgentMessageEntity::getConversationId,
                                conversation.id()));
        if (messageCount > 0) {
            return;
        }
        AgentConversationEntity update = new AgentConversationEntity();
        update.setId(conversation.id());
        update.setTitle(title(message));
        conversationMapper.updateById(update);
    }

    /**
     * 将首条问题转换为短标题。
     *
     * @param message 用户问题
     * @return 会话标题
     */
    private String title(String message) {
        String normalized = message.trim().replaceAll("\\s+", " ");
        if (normalized.codePointCount(0, normalized.length())
                <= MAX_TITLE_CODE_POINTS) {
            return normalized;
        }
        int endIndex = normalized.offsetByCodePoints(0, MAX_TITLE_CODE_POINTS);
        return normalized.substring(0, endIndex);
    }

    /**
     * 将数据库消息转换为调试消息视图。
     *
     * @param message 消息投影
     * @return 调试消息
     */
    private DebugMessageView toMessageView(PortalMessageRow message) {
        return new DebugMessageView(
                message.id(),
                message.role(),
                message.content(),
                message.createdAt(),
                message.runId(),
                readCitations(message.citations()),
                message.status(),
                message.requestId());
    }

    /**
     * 解析消息引用数组，异常数据不扩散到接口层。
     *
     * @param citationsJson 引用 JSON
     * @return 引用数组
     */
    private JsonNode readCitations(String citationsJson) {
        if (citationsJson == null || citationsJson.isBlank()) {
            return objectMapper.createArrayNode();
        }
        try {
            JsonNode citations = objectMapper.readTree(citationsJson);
            return citations.isArray()
                    ? citations
                    : objectMapper.createArrayNode();
        } catch (JacksonException exception) {
            throw new IllegalStateException("数据库中的消息引用无效", exception);
        }
    }

    /**
     * 创建调试会话不存在错误。
     *
     * @return 资源不存在异常
     */
    private HaozGptProblemException notFound() {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "debug-conversation-not-found",
                "调试会话不存在",
                "调试会话不存在或无权访问");
    }

    /**
     * 调试会话摘要。
     *
     * @param id 会话主键
     * @param title 会话标题
     * @param agentId Agent 主键
     * @param agentName Agent 名称
     * @param draftVersion 草稿版本
     * @param sessionId 会话标识
     * @param createdAt 创建时间
     * @param updatedAt 更新时间
     */
    public record DebugConversationSummary(
            long id,
            String title,
            long agentId,
            String agentName,
            long draftVersion,
            String sessionId,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    /**
     * 调试会话详情。
     *
     * @param id 会话主键
     * @param title 会话标题
     * @param agentId Agent 主键
     * @param agentName Agent 名称
     * @param draftVersion 当前草稿版本
     * @param sessionId 会话标识
     * @param createdAt 创建时间
     * @param updatedAt 更新时间
     * @param messages 消息列表
     */
    public record DebugConversationDetail(
            long id,
            String title,
            long agentId,
            String agentName,
            long draftVersion,
            String sessionId,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            List<DebugMessageView> messages) {
    }

    /**
     * 调试消息视图。
     *
     * @param id 消息主键
     * @param role 消息角色
     * @param content 消息正文
     * @param createdAt 创建时间
     * @param runId 运行主键
     * @param citations 引用
     * @param status 消息状态
     * @param requestId 请求标识
     */
    public record DebugMessageView(
            long id,
            String role,
            String content,
            OffsetDateTime createdAt,
            Long runId,
            JsonNode citations,
            String status,
            String requestId) {
    }

    /**
     * 将查询投影转换为调试会话摘要。
     *
     * @param row 查询投影
     * @return 会话摘要
     */
    private DebugConversationSummary toSummary(DebugConversationRow row) {
        return new DebugConversationSummary(
                row.id(),
                row.title(),
                row.agentId(),
                row.agentName(),
                row.draftVersion(),
                row.sessionId(),
                row.createdAt(),
                row.updatedAt());
    }
}
