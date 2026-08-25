package com.haozgpt.module.agent.repository;

import com.haozgpt.storage.core.model.StoredObject;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 持久化用户语音输入和助手语音输出附件。
 */
@Repository
public class AgentMessageAttachmentRepository {

    private final JdbcClient jdbcClient;

    /**
     * 创建消息附件仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public AgentMessageAttachmentRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 为指定角色消息创建可用语音附件。
     *
     * @param messageId 消息主键
     * @param expectedRole 期望消息角色
     * @param attachmentType 附件类型
     * @param storedObject 已保存对象
     * @param serviceConfigurationId 外部服务配置主键
     * @param transcriptText 可选转写文本
     * @param durationMs 可选音频时长
     * @return 新附件主键
     */
    public long createAvailable(
            long messageId,
            String expectedRole,
            String attachmentType,
            StoredObject storedObject,
            long serviceConfigurationId,
            String transcriptText,
            Long durationMs) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_message_attachment (
                            message_id, attachment_order, attachment_type,
                            processing_status, storage_type, bucket, object_key,
                            content_type, content_size, duration_ms,
                            external_service_config_id, transcript_text
                        )
                        SELECT
                            message.id, 0, :attachmentType,
                            'AVAILABLE', :storageType, :bucket, :objectKey,
                            :contentType, :contentSize, :durationMs,
                            :serviceConfigurationId, :transcriptText
                        FROM agent_message message
                        WHERE message.id = :messageId
                          AND message.role = :expectedRole
                        RETURNING id
                        """)
                .param("attachmentType", attachmentType)
                .param("storageType", storedObject.storageType().name())
                .param("bucket", storedObject.bucket())
                .param("objectKey", storedObject.objectKey())
                .param("contentType", storedObject.contentType())
                .param("contentSize", storedObject.size())
                .param("durationMs", durationMs)
                .param("serviceConfigurationId", serviceConfigurationId)
                .param("transcriptText", transcriptText)
                .param("messageId", messageId)
                .param("expectedRole", expectedRole)
                .query(Long.class)
                .optional()
                .orElseThrow(() -> new IllegalStateException("语音附件消息角色不匹配"));
    }

    /**
     * 为助手消息记录一次脱敏的语音合成失败。
     *
     * @param messageId 消息主键
     * @param serviceConfigurationId 外部服务配置主键
     * @param errorSummary 脱敏错误摘要
     */
    public void createFailedOutput(
            long messageId,
            long serviceConfigurationId,
            String errorSummary) {
        jdbcClient.sql(
                        """
                        INSERT INTO agent_message_attachment (
                            message_id, attachment_order, attachment_type,
                            processing_status, external_service_config_id,
                            error_summary
                        )
                        SELECT
                            message.id, 0, 'AUDIO_OUTPUT',
                            'FAILED', :serviceConfigurationId, :errorSummary
                        FROM agent_message message
                        WHERE message.id = :messageId
                          AND message.role IN ('ASSISTANT', 'HUMAN')
                        ON CONFLICT (message_id, attachment_order) DO NOTHING
                        """)
                .param("serviceConfigurationId", serviceConfigurationId)
                .param("errorSummary", errorSummary)
                .param("messageId", messageId)
                .update();
    }

    /**
     * 批量查询消息下可用的语音附件。
     *
     * @param messageIds 消息主键
     * @return 可用附件
     */
    public List<MessageAttachmentRecord> findAvailableByMessageIds(
            Collection<Long> messageIds) {
        if (messageIds.isEmpty()) {
            return List.of();
        }
        return jdbcClient.sql(
                        """
                        SELECT id, message_id, attachment_type,
                               processing_status, storage_type, bucket,
                               object_key, content_type, content_size,
                               duration_ms, external_service_config_id,
                               transcript_text, error_summary,
                               created_at, updated_at
                        FROM agent_message_attachment
                        WHERE message_id IN (:messageIds)
                          AND processing_status = 'AVAILABLE'
                        ORDER BY message_id, attachment_order
                        """)
                .param("messageIds", messageIds)
                .query(this::mapRecord)
                .list();
    }

    /**
     * 查询当前可用且对象定位完整的语音附件引用。
     *
     * @return 可用语音附件对象引用
     */
    public List<AttachmentStorageReference> findAvailableStorageReferences() {
        return jdbcClient.sql(
                        """
                        SELECT id, storage_type, bucket, object_key, content_size
                        FROM agent_message_attachment
                        WHERE processing_status = 'AVAILABLE'
                          AND storage_type = 'MINIO'
                          AND BTRIM(bucket) <> ''
                          AND BTRIM(object_key) <> ''
                        ORDER BY id
                        """)
                .query((resultSet, rowNumber) ->
                        new AttachmentStorageReference(
                                resultSet.getLong("id"),
                                resultSet.getString("storage_type"),
                                resultSet.getString("bucket"),
                                resultSet.getString("object_key"),
                                resultSet.getObject(
                                        "content_size",
                                        Long.class)))
                .list();
    }

    /**
     * 查询当前管理员拥有的门户语音附件。
     *
     * @param attachmentId 附件主键
     * @param conversationId 会话主键
     * @param ownerUserId 管理员主键
     * @return 可下载附件
     */
    public Optional<MessageAttachmentRecord> findOwnedPortalAttachment(
            long attachmentId,
            long conversationId,
            long ownerUserId) {
        return jdbcClient.sql(
                        """
                        SELECT attachment.id, attachment.message_id,
                               attachment.attachment_type,
                               attachment.processing_status,
                               attachment.storage_type, attachment.bucket,
                               attachment.object_key, attachment.content_type,
                               attachment.content_size, attachment.duration_ms,
                               attachment.external_service_config_id,
                               attachment.transcript_text,
                               attachment.error_summary,
                               attachment.created_at, attachment.updated_at
                        FROM agent_message_attachment attachment
                        JOIN agent_message message
                          ON message.id = attachment.message_id
                        JOIN agent_conversation conversation
                          ON conversation.id = message.conversation_id
                        WHERE attachment.id = :attachmentId
                          AND attachment.processing_status = 'AVAILABLE'
                          AND conversation.id = :conversationId
                          AND conversation.conversation_scope = 'PORTAL'
                          AND conversation.owner_user_id = :ownerUserId
                        """)
                .param("attachmentId", attachmentId)
                .param("conversationId", conversationId)
                .param("ownerUserId", ownerUserId)
                .query(this::mapRecord)
                .optional();
    }

    /**
     * 将查询结果转换为附件记录。
     *
     * @param resultSet JDBC 结果
     * @param rowNumber 行号
     * @return 附件记录
     * @throws java.sql.SQLException 读取失败
     */
    private MessageAttachmentRecord mapRecord(
            java.sql.ResultSet resultSet,
            int rowNumber) throws java.sql.SQLException {
        return new MessageAttachmentRecord(
                resultSet.getLong("id"),
                resultSet.getLong("message_id"),
                resultSet.getString("attachment_type"),
                resultSet.getString("processing_status"),
                resultSet.getString("storage_type"),
                resultSet.getString("bucket"),
                resultSet.getString("object_key"),
                resultSet.getString("content_type"),
                resultSet.getObject("content_size", Long.class),
                resultSet.getObject("duration_ms", Long.class),
                resultSet.getObject("external_service_config_id", Long.class),
                resultSet.getString("transcript_text"),
                resultSet.getString("error_summary"),
                resultSet.getObject("created_at", OffsetDateTime.class),
                resultSet.getObject("updated_at", OffsetDateTime.class));
    }

    public record MessageAttachmentRecord(
            long id,
            long messageId,
            String attachmentType,
            String processingStatus,
            String storageType,
            String bucket,
            String objectKey,
            String contentType,
            Long contentSize,
            Long durationMs,
            Long externalServiceConfigurationId,
            String transcriptText,
            String errorSummary,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record AttachmentStorageReference(
            long attachmentId,
            String storageType,
            String bucket,
            String objectKey,
            Long contentSize) {
    }
}
