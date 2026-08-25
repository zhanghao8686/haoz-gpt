package com.haozgpt.module.agent.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.haozgpt.module.agent.repository.entity.AgentConversationEntity;
import com.haozgpt.module.agent.repository.entity.AgentMessageEntity;
import com.haozgpt.module.agent.repository.AgentMessageAttachmentRepository.MessageAttachmentRecord;
import com.haozgpt.module.agent.repository.mapper.AgentConversationMapper;
import com.haozgpt.module.agent.repository.mapper.AgentConversationMapper.PortalConversationRow;
import com.haozgpt.module.agent.repository.mapper.AgentMessageMapper;
import com.haozgpt.module.agent.repository.mapper.AgentMessageMapper.PortalMessageRow;
import com.haozgpt.module.agent.service.AgentRunService.PortalRunStart;
import com.haozgpt.module.agent.service.SpeechMessageAttachmentService.AudioDownload;
import com.haozgpt.module.agent.service.PublicationService.PublicationView;
import com.haozgpt.module.agent.service.PublicationService.PublishedExecution;
import com.haozgpt.module.agent.service.ChannelAccessGateway.ResolvedChannel;
import com.haozgpt.module.agent.service.SpeechMessageAttachmentService.PreparedAudioInput;
import com.haozgpt.module.system.api.ArchiveReferenceGuardApi;
import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class PortalConversationService {

    private static final String DEFAULT_TITLE = "新对话";
    private static final int MAX_TITLE_CODE_POINTS = 40;

    private final CurrentAdministratorApi currentAdministratorApi;
    private final PublicationService publicationService;
    private final ChannelAccessGateway channelAccessGateway;
    private final AgentRunService agentRunService;
    private final AgentConversationMapper conversationMapper;
    private final AgentMessageMapper messageMapper;
    private final SpeechMessageAttachmentService speechMessageAttachmentService;
    private final ArchiveReferenceGuardApi archiveReferenceGuardApi;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;

    /**
     * 创建门户会话服务。
     *
     * @param currentAdministratorApi 当前管理员接口
     * @param publicationService 发布服务
     * @param channelAccessGateway 渠道访问网关
     * @param agentRunService Agent 运行服务
     * @param conversationMapper 会话 Mapper
     * @param messageMapper 消息 Mapper
     * @param speechMessageAttachmentService 语音消息附件服务
     * @param archiveReferenceGuardApi 归档引用守卫
     * @param transactionManager 事务管理器
     * @param objectMapper JSON 编解码器
     */
    public PortalConversationService(
            CurrentAdministratorApi currentAdministratorApi,
            PublicationService publicationService,
            ChannelAccessGateway channelAccessGateway,
            AgentRunService agentRunService,
            AgentConversationMapper conversationMapper,
            AgentMessageMapper messageMapper,
            SpeechMessageAttachmentService speechMessageAttachmentService,
            ArchiveReferenceGuardApi archiveReferenceGuardApi,
            PlatformTransactionManager transactionManager,
            ObjectMapper objectMapper) {
        this.currentAdministratorApi = currentAdministratorApi;
        this.publicationService = publicationService;
        this.channelAccessGateway = channelAccessGateway;
        this.agentRunService = agentRunService;
        this.conversationMapper = conversationMapper;
        this.messageMapper = messageMapper;
        this.speechMessageAttachmentService = speechMessageAttachmentService;
        this.archiveReferenceGuardApi = archiveReferenceGuardApi;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.objectMapper = objectMapper;
    }

    /**
     * 查询门户可选择的当前发布 Agent。
     *
     * @return 当前发布 Agent
     */
    public List<PublicationView> listPublishedAgents() {
        currentAdministratorApi.currentAdministratorId();
        return publicationService.listCurrentPublications();
    }

    /**
     * 分页查询当前管理员的门户会话。
     *
     * @param page 页码
     * @param size 每页数量
     * @return 会话分页
     */
    public PortalConversationPage list(int page, int size) {
        long ownerUserId = currentAdministratorApi.currentAdministratorId();
        var result = conversationMapper.selectPortalPage(
                Page.of(page, size),
                ownerUserId);
        return new PortalConversationPage(
                page,
                size,
                result.getTotal(),
                result.getPages(),
                result.getRecords().stream().map(this::toSummary).toList());
    }

    /**
     * 按 Agent 当前发布版本创建门户会话。
     *
     * @param agentId Agent 主键
     * @return 新会话
     */
    @Transactional
    public PortalConversationSummary create(long agentId) {
        long ownerUserId = currentAdministratorApi.currentAdministratorId();
        ResolvedChannel resolved = channelAccessGateway.resolvePortalChannel(agentId);
        PublishedExecution publication = resolved.publication();
        AgentConversationEntity conversation = new AgentConversationEntity();
        conversation.setAgentId(agentId);
        conversation.setWorkflowSource("PUBLISHED");
        conversation.setWorkflowVersion(publication.versionNo());
        conversation.setConversationScope("PORTAL");
        conversation.setSessionId(UUID.randomUUID().toString());
        conversation.setOwnerUserId(ownerUserId);
        conversation.setTitle(DEFAULT_TITLE);
        conversation.setChannelId(resolved.channel().id());
        conversation.setSubjectType("ADMIN");
        conversationMapper.insert(conversation);
        return new PortalConversationSummary(
                conversation.getId(),
                conversation.getTitle(),
                agentId,
                publication.snapshot().agentName(),
                publication.versionNo(),
                conversation.getSessionId(),
                conversation.getCreatedAt(),
                conversation.getUpdatedAt());
    }

    /**
     * 查询当前管理员拥有的门户会话和消息。
     *
     * @param conversationId 会话主键
     * @return 会话详情
     */
    public PortalConversationDetail get(long conversationId) {
        PortalConversationRow conversation = requireOwnedConversation(conversationId);
        List<PortalMessageRow> messageRows =
                messageMapper.selectPortalMessages(conversationId);
        Map<Long, List<MessageAttachmentRecord>> attachmentsByMessage =
                speechMessageAttachmentService
                        .listAvailable(messageRows.stream()
                                .map(PortalMessageRow::id)
                                .toList())
                        .stream()
                        .collect(Collectors.groupingBy(
                                MessageAttachmentRecord::messageId));
        List<PortalMessageView> messages = messageRows.stream()
                .map(message -> toMessageView(
                        conversationId,
                        message,
                        attachmentsByMessage.getOrDefault(
                                message.id(),
                                List.of())))
                .toList();
        PublishedExecution publication = publicationService.resolvePublishedRun(
                conversation.agentId(),
                conversation.publicationVersion());
        return new PortalConversationDetail(
                conversation.id(),
                conversation.title(),
                conversation.agentId(),
                conversation.agentName(),
                conversation.publicationVersion(),
                publication.snapshot().conversationExperience().openingMessage(),
                publication.snapshot().conversationExperience().suggestedQuestions(),
                conversation.sessionId(),
                conversation.createdAt(),
                conversation.updatedAt(),
                messages);
    }

    /**
     * 打开当前管理员拥有的门户语音附件。
     *
     * @param conversationId 会话主键
     * @param attachmentId 附件主键
     * @return 音频下载内容
     */
    public AudioDownload openAudioAttachment(
            long conversationId,
            long attachmentId) {
        requireOwnedConversation(conversationId);
        return speechMessageAttachmentService.openPortalAudio(
                conversationId,
                attachmentId);
    }

    /**
     * 删除当前管理员拥有的门户会话，运行审计记录保持不变。
     *
     * @param conversationId 会话主键
     */
    @Transactional
    public void delete(long conversationId) {
        PortalConversationRow conversation =
                requireOwnedConversationForUpdate(conversationId);
        rejectRunningConversation(conversation.id());
        rejectArchivedConversationReferences(conversation.id());
        conversationMapper.deleteById(conversation.id());
    }

    /**
     * 使用会话创建时固定的发布快照启动运行。
     *
     * @param conversationId 会话主键
     * @param message 用户消息
     * @param requestId 请求标识
     * @return SSE 事件流
     */
    @Transactional
    public SseEmitter startRun(
            long conversationId,
            String message,
            String requestId) {
        PortalConversationRow conversation =
                requireOwnedConversationForUpdate(conversationId);
        rejectRunningConversation(conversation.id());
        updateFirstMessageTitle(conversation, message);
        ResolvedChannel resolved = channelAccessGateway.resolvePortalChannel(
                conversation.agentId(),
                conversation.publicationVersion());
        PublishedExecution publication = resolved.publication();
        return agentRunService.startPublishedRun(
                publication.snapshot(),
                publication.versionNo(),
                message,
                conversation.sessionId(),
                requestId,
                conversation.id(),
                resolved.knowledgeBaseScope(),
                new AgentRunService.RunAccessContext(
                        resolved.channel().id(),
                        null));
    }

    /**
     * 识别一段语音并在成功产生非空文本后启动门户运行。
     *
     * @param conversationId 会话主键
     * @param audioFile 上传音频
     * @param requestId 请求标识
     * @return SSE 事件流
     */
    public SseEmitter startVoiceRun(
            long conversationId,
            MultipartFile audioFile,
            String requestId) {
        PreparedAudioInput preparedAudioInput =
                speechMessageAttachmentService.prepareAudioInput(audioFile);
        try {
            PortalRunStart start = transactionTemplate.execute(status ->
                    startPreparedVoiceRun(
                            conversationId,
                            preparedAudioInput,
                            requestId));
            if (start == null) {
                throw new IllegalStateException("语音运行事务未返回启动结果");
            }
            return start.emitter();
        } catch (RuntimeException exception) {
            speechMessageAttachmentService.discardAudioInput(
                    preparedAudioInput);
            throw exception;
        }
    }

    /**
     * 在短事务内重新校验会话并创建运行、消息和附件绑定。
     *
     * @param conversationId 会话主键
     * @param preparedAudioInput 已识别并保存的语音
     * @param requestId 请求标识
     * @return 门户运行启动结果
     */
    private PortalRunStart startPreparedVoiceRun(
            long conversationId,
            PreparedAudioInput preparedAudioInput,
            String requestId) {
        PortalConversationRow conversation =
                requireOwnedConversationForUpdate(conversationId);
        rejectRunningConversation(conversation.id());
        updateFirstMessageTitle(
                conversation,
                preparedAudioInput.transcript());
        ResolvedChannel resolved = channelAccessGateway.resolvePortalChannel(
                conversation.agentId(),
                conversation.publicationVersion());
        PublishedExecution publication = resolved.publication();
        PortalRunStart start = agentRunService.startPublishedPortalRun(
                publication.snapshot(),
                publication.versionNo(),
                preparedAudioInput.transcript(),
                conversation.sessionId(),
                requestId,
                conversation.id(),
                resolved.knowledgeBaseScope(),
                new AgentRunService.RunAccessContext(
                        resolved.channel().id(),
                        null));
        if (start.userMessageId() == null) {
            throw new HaozGptProblemException(
                    HttpStatus.CONFLICT,
                    "voice-message-not-created",
                    "语音消息未创建",
                    "当前会话状态不能绑定语音附件");
        }
        speechMessageAttachmentService.bindAudioInput(
                start.userMessageId(),
                preparedAudioInput);
        return start;
    }

    /**
     * 查询并校验会话属于当前管理员。
     *
     * @param conversationId 会话主键
     * @return 门户会话
     */
    private PortalConversationRow requireOwnedConversation(long conversationId) {
        long ownerUserId = currentAdministratorApi.currentAdministratorId();
        PortalConversationRow conversation = conversationMapper.selectOwnedPortalConversation(
                conversationId,
                ownerUserId);
        if (conversation == null) {
            throw new HaozGptProblemException(
                    HttpStatus.NOT_FOUND,
                    "portal-conversation-not-found",
                    "门户会话不存在",
                    "门户会话不存在或无权访问");
        }
        return conversation;
    }

    /**
     * 锁定并校验会话属于当前管理员。
     *
     * @param conversationId 会话主键
     * @return 门户会话
     */
    private PortalConversationRow requireOwnedConversationForUpdate(long conversationId) {
        long ownerUserId = currentAdministratorApi.currentAdministratorId();
        PortalConversationRow conversation =
                conversationMapper.selectOwnedPortalConversationForUpdate(
                        conversationId,
                        ownerUserId);
        if (conversation == null) {
            throw new HaozGptProblemException(
                    HttpStatus.NOT_FOUND,
                    "portal-conversation-not-found",
                    "门户会话不存在",
                    "门户会话不存在或无权访问");
        }
        return conversation;
    }

    /**
     * 拒绝仍有运行中任务的门户会话操作。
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
     * 拒绝删除仍被冷存储子资源引用的门户会话。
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
     * 在首条用户消息写入前生成会话标题。
     *
     * @param conversation 当前会话
     * @param message 用户消息
     */
    private void updateFirstMessageTitle(
            PortalConversationRow conversation,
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
     * 将首条消息转换为不超过四十个 Unicode 字符的标题。
     *
     * @param message 用户消息
     * @return 会话标题
     */
    private String title(String message) {
        String normalized = message.trim().replaceAll("\\s+", " ");
        int codePointCount = normalized.codePointCount(0, normalized.length());
        if (codePointCount <= MAX_TITLE_CODE_POINTS) {
            return normalized;
        }
        int endIndex = normalized.offsetByCodePoints(0, MAX_TITLE_CODE_POINTS);
        return normalized.substring(0, endIndex);
    }

    /**
     * 将列表查询投影转换为公开摘要。
     *
     * @param row 查询投影
     * @return 会话摘要
     */
    private PortalConversationSummary toSummary(PortalConversationRow row) {
        return new PortalConversationSummary(
                row.id(),
                row.title(),
                row.agentId(),
                row.agentName(),
                row.publicationVersion(),
                row.sessionId(),
                row.createdAt(),
                row.updatedAt());
    }

    /**
     * 将消息实体转换为公开消息。
     *
     * @param conversationId 会话主键
     * @param message 消息投影
     * @param attachments 可用语音附件
     * @return 消息视图
     */
    private PortalMessageView toMessageView(
            long conversationId,
            PortalMessageRow message,
            Collection<MessageAttachmentRecord> attachments) {
        return new PortalMessageView(
                message.id(),
                message.role(),
                message.content(),
                message.createdAt(),
                message.runId(),
                readCitations(message.citations()),
                message.status(),
                message.requestId(),
                attachments.stream()
                        .map(attachment -> toAttachmentView(
                                conversationId,
                                attachment))
                        .toList());
    }

    /**
     * 将附件记录转换为不暴露对象存储位置的门户视图。
     *
     * @param conversationId 会话主键
     * @param attachment 附件记录
     * @return 门户附件视图
     */
    private PortalAudioAttachmentView toAttachmentView(
            long conversationId,
            MessageAttachmentRecord attachment) {
        return new PortalAudioAttachmentView(
                attachment.id(),
                attachment.attachmentType(),
                attachment.contentType(),
                attachment.contentSize(),
                attachment.durationMs(),
                "/api/admin/v1/portal/conversations/"
                        + conversationId
                        + "/attachments/"
                        + attachment.id());
    }

    /**
     * 解析数据库中的引用数组。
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
            return citations.isArray() ? citations : objectMapper.createArrayNode();
        } catch (JacksonException exception) {
            throw new IllegalStateException("数据库中的消息引用无效", exception);
        }
    }

    public record PortalConversationPage(
            int page,
            int size,
            long total,
            long totalPages,
            List<PortalConversationSummary> items) {
    }

    public record PortalConversationSummary(
            long id,
            String title,
            long agentId,
            String agentName,
            long publicationVersion,
            String sessionId,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record PortalConversationDetail(
            long id,
            String title,
            long agentId,
            String agentName,
            long publicationVersion,
            String openingMessage,
            List<String> suggestedQuestions,
            String sessionId,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            List<PortalMessageView> messages) {
    }

    public record PortalMessageView(
            long id,
            String role,
            String content,
            OffsetDateTime createdAt,
            Long runId,
            JsonNode citations,
            String status,
            String requestId,
            List<PortalAudioAttachmentView> audioAttachments) {
    }

    public record PortalAudioAttachmentView(
            long id,
            String attachmentType,
            String contentType,
            Long contentSize,
            Long durationMs,
            String downloadUrl) {
    }
}
