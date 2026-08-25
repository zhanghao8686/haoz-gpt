package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.repository.AgentRunRepository;
import com.haozgpt.module.agent.repository.ChannelReplyDeliveryRepository;
import com.haozgpt.module.agent.repository.entity.AgentConversationEntity;
import com.haozgpt.module.agent.repository.entity.AgentMessageEntity;
import com.haozgpt.module.agent.repository.mapper.AgentConversationMapper;
import com.haozgpt.module.agent.repository.mapper.AgentMessageMapper;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

@Service
public class AgentRunCompletionService {

    private static final int MAX_MESSAGE_CHARACTERS = 20000;
    private static final String EMPTY_ANSWER = "本次运行没有返回内容";
    private static final String STOPPED_ANSWER = "生成已停止";
    private static final Logger LOGGER =
            LoggerFactory.getLogger(AgentRunCompletionService.class);

    private final AgentRunRepository runRepository;
    private final AgentConversationMapper conversationMapper;
    private final AgentMessageMapper messageMapper;
    private final ChannelReplyDeliveryRepository deliveryRepository;
    private final SpeechMessageAttachmentService speechMessageAttachmentService;
    private final ObjectMapper objectMapper;

    /**
     * 创建运行终结服务。
     *
     * @param runRepository 运行仓储
     * @param conversationMapper 会话 Mapper
     * @param messageMapper 消息 Mapper
     * @param deliveryRepository 官方回复任务仓储
     * @param speechMessageAttachmentService 语音消息附件服务
     * @param objectMapper JSON 编解码器
     */
    public AgentRunCompletionService(
            AgentRunRepository runRepository,
            AgentConversationMapper conversationMapper,
            AgentMessageMapper messageMapper,
            ChannelReplyDeliveryRepository deliveryRepository,
            SpeechMessageAttachmentService speechMessageAttachmentService,
            ObjectMapper objectMapper) {
        this.runRepository = runRepository;
        this.conversationMapper = conversationMapper;
        this.messageMapper = messageMapper;
        this.deliveryRepository = deliveryRepository;
        this.speechMessageAttachmentService = speechMessageAttachmentService;
        this.objectMapper = objectMapper;
    }

    /**
     * 原子保存成功终态和助手消息。
     *
     * @param runId 运行主键
     * @param conversationId 可选会话主键
     * @param finalOutput 最终输出
     * @param durationMs 运行耗时
     * @param citations 已脱敏引用
     * @return 是否完成状态转换
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean completeRun(
            long runId,
            Long conversationId,
            String finalOutput,
            long durationMs,
            List<JsonNode> citations) {
        if (!runRepository.completeRun(runId, finalOutput, durationMs)) {
            return false;
        }
        Long messageId = appendAssistantMessage(
                conversationId,
                runId,
                readableContent(finalOutput, EMPTY_ANSWER),
                citations);
        activateDelivery(runId, messageId);
        createAssistantAudioQuietly(
                conversationId,
                messageId,
                readableContent(finalOutput, EMPTY_ANSWER));
        return true;
    }

    /**
     * 原子保存失败终态和安全错误消息。
     *
     * @param runId 运行主键
     * @param conversationId 可选会话主键
     * @param failedNodeId 失败节点
     * @param errorType 稳定错误类型
     * @param errorSummary 安全错误摘要
     * @param durationMs 运行耗时
     * @param citations 已脱敏引用
     * @return 是否完成状态转换
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean failRun(
            long runId,
            Long conversationId,
            String failedNodeId,
            String errorType,
            String errorSummary,
            long durationMs,
            List<JsonNode> citations) {
        if (!runRepository.failRun(
                runId,
                failedNodeId,
                errorType,
                errorSummary,
                durationMs)) {
            return false;
        }
        Long messageId = appendAssistantMessage(
                conversationId,
                runId,
                readableContent(errorSummary, "工作流运行失败"),
                citations);
        activateDelivery(runId, messageId);
        return true;
    }

    /**
     * 原子保存取消终态和已经生成的部分回答。
     *
     * @param runId 运行主键
     * @param conversationId 可选会话主键
     * @param failedNodeId 停止时节点
     * @param partialOutput 已生成的部分回答
     * @param durationMs 运行耗时
     * @param citations 已脱敏引用
     * @return 是否完成状态转换
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean cancelRun(
            long runId,
            Long conversationId,
            String failedNodeId,
            String partialOutput,
            long durationMs,
            List<JsonNode> citations) {
        if (!runRepository.cancelRun(runId, failedNodeId, durationMs)) {
            return false;
        }
        Long messageId = appendAssistantMessage(
                conversationId,
                runId,
                readableContent(partialOutput, STOPPED_ANSWER),
                citations);
        activateDelivery(runId, messageId);
        return true;
    }

    /**
     * 保存助手消息并刷新会话活动时间。
     *
     * @param conversationId 可选会话主键
     * @param runId 运行主键
     * @param content 消息正文
     * @param citations 已脱敏引用
     * @return 新消息主键；无会话时为空
     */
    private Long appendAssistantMessage(
            Long conversationId,
            long runId,
            String content,
            List<JsonNode> citations) {
        if (conversationId == null) {
            return null;
        }
        ArrayNode citationArray = objectMapper.createArrayNode();
        citations.forEach(citationArray::add);
        AgentMessageEntity message = new AgentMessageEntity();
        message.setConversationId(conversationId);
        message.setRole("ASSISTANT");
        message.setContent(bounded(content));
        message.setRunId(runId);
        message.setCitations(writeJson(citationArray));
        messageMapper.insert(message);
        conversationMapper.touchConversation(conversationId);
        return message.getId();
    }

    /**
     * 在助手消息存在时激活对应的官方回复任务。
     *
     * @param runId 运行主键
     * @param messageId 助手消息主键
     */
    private void activateDelivery(long runId, Long messageId) {
        if (messageId != null) {
            deliveryRepository.activate(runId, messageId);
        }
    }

    /**
     * 尽力生成助手音频，任何失败都不能回滚文本回答。
     *
     * @param conversationId 会话主键
     * @param messageId 助手消息主键
     * @param content 助手文本
     */
    private void createAssistantAudioQuietly(
            Long conversationId,
            Long messageId,
            String content) {
        if (conversationId == null || messageId == null) {
            return;
        }
        AgentConversationEntity conversation =
                conversationMapper.selectById(conversationId);
        if (conversation == null
                || !"PORTAL".equals(conversation.getConversationScope())) {
            return;
        }
        try {
            speechMessageAttachmentService.createAssistantAudio(
                    messageId,
                    content);
        } catch (RuntimeException exception) {
            LOGGER.warn(
                    "助手语音合成失败，文本回答已保留，messageId={}",
                    messageId,
                    exception);
        }
    }

    /**
     * 返回非空可读消息。
     *
     * @param content 原始正文
     * @param fallback 空正文提示
     * @return 可保存正文
     */
    private String readableContent(String content, String fallback) {
        return content == null || content.isBlank() ? fallback : content;
    }

    /**
     * 将消息限制在数据库正文长度内。
     *
     * @param content 原始正文
     * @return 有界正文
     */
    private String bounded(String content) {
        return content.length() <= MAX_MESSAGE_CHARACTERS
                ? content
                : content.substring(0, MAX_MESSAGE_CHARACTERS);
    }

    /**
     * 将引用数组写为 JSON。
     *
     * @param value 引用数组
     * @return JSON 文本
     */
    private String writeJson(JsonNode value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("消息引用序列化失败", exception);
        }
    }
}
