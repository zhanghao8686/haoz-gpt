package com.haozgpt.module.agent.repository;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.haozgpt.module.agent.repository.mapper.FeedbackMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class FeedbackRepository {

    private static final String FEEDBACK_COLUMNS =
            """
            id, message_id, conversation_id, agent_id, channel_id,
            subject_key_hash, feedback_type, category, content,
            handling_status, handling_note, optimization_status,
            optimization_note, handled_by_user_id, handled_at,
            created_at, updated_at
            """;

    private final JdbcClient jdbcClient;
    private final FeedbackMapper feedbackMapper;

    /**
     * 创建消息反馈仓储。
     *
     * @param jdbcClient JDBC 客户端
     * @param feedbackMapper 反馈 Mapper
     */
    public FeedbackRepository(
            JdbcClient jdbcClient,
            FeedbackMapper feedbackMapper) {
        this.jdbcClient = jdbcClient;
        this.feedbackMapper = feedbackMapper;
    }

    /**
     * 为已校验公开会话中的助手消息原子新增或更新反馈。
     *
     * @param messageId 助手消息主键
     * @param conversationId 会话主键
     * @param channelId 渠道主键
     * @param subjectKeyHash 主体摘要
     * @param submission 反馈内容
     * @return 当前反馈，消息事实不匹配时为空
     */
    public Optional<FeedbackRecord> upsertPublicFeedback(
            long messageId,
            long conversationId,
            long channelId,
            String subjectKeyHash,
            FeedbackSubmission submission) {
        return upsertFeedback(
                """
                AND conversation.id = :conversationId
                AND conversation.channel_id = :channelId
                AND conversation.conversation_scope IN ('PUBLIC', 'CHANNEL')
                """,
                messageId,
                conversationId,
                channelId,
                subjectKeyHash,
                null,
                submission);
    }

    /**
     * 为当前 API Key 拥有的开放会话助手消息原子新增或更新反馈。
     *
     * @param messageId 助手消息主键
     * @param subjectKeyHash API Key 主体摘要
     * @param allowedAgentIds 当前 API Key 允许访问的 Agent
     * @param submission 反馈内容
     * @return 当前反馈，消息事实不匹配时为空
     */
    public Optional<FeedbackRecord> upsertOpenFeedback(
            long messageId,
            String subjectKeyHash,
            Set<Long> allowedAgentIds,
            FeedbackSubmission submission) {
        if (allowedAgentIds == null) {
            return Optional.empty();
        }
        String agentScopeSql = allowedAgentIds.isEmpty()
                ? ""
                : "AND conversation.agent_id IN (:allowedAgentIds)\n";
        return upsertFeedback(
                """
                AND conversation.conversation_scope = 'OPEN_API'
                AND conversation.channel_id IS NULL
                """
                        + agentScopeSql,
                messageId,
                null,
                null,
                subjectKeyHash,
                allowedAgentIds.isEmpty() ? null : allowedAgentIds,
                submission);
    }

    /**
     * 使用消息和会话事实完成反馈 UPSERT。
     *
     * @param ownershipSql 入口专属归属条件
     * @param messageId 助手消息主键
     * @param conversationId 可选会话主键
     * @param channelId 可选渠道主键
     * @param subjectKeyHash 主体摘要
     * @param allowedAgentIds 可选 Agent 资源范围
     * @param submission 反馈内容
     * @return 当前反馈
     */
    private Optional<FeedbackRecord> upsertFeedback(
            String ownershipSql,
            long messageId,
            Long conversationId,
            Long channelId,
            String subjectKeyHash,
            Set<Long> allowedAgentIds,
            FeedbackSubmission submission) {
        String sql =
                """
                INSERT INTO agent_message_feedback (
                    message_id, conversation_id, agent_id, channel_id,
                    subject_key_hash, feedback_type, category, content
                )
                SELECT
                    message.id, conversation.id, conversation.agent_id,
                    conversation.channel_id, conversation.subject_key_hash,
                    :feedbackType, :category, :content
                FROM agent_message message
                JOIN agent_conversation conversation
                  ON conversation.id = message.conversation_id
                WHERE message.id = :messageId
                  AND message.role = 'ASSISTANT'
                  AND conversation.owner_user_id IS NULL
                  AND conversation.subject_key_hash = :subjectKeyHash
                """
                        + ownershipSql
                        + """
                ON CONFLICT (message_id, subject_key_hash)
                DO UPDATE SET
                    feedback_type = EXCLUDED.feedback_type,
                    category = EXCLUDED.category,
                    content = EXCLUDED.content,
                    updated_at = CURRENT_TIMESTAMP
                RETURNING
                """
                        + FEEDBACK_COLUMNS;
        JdbcClient.StatementSpec statement = jdbcClient.sql(sql)
                .param("messageId", messageId)
                .param("subjectKeyHash", subjectKeyHash)
                .param("feedbackType", submission.feedbackType())
                .param("category", submission.category())
                .param("content", submission.content());
        if (conversationId != null) {
            statement = statement.param("conversationId", conversationId);
        }
        if (channelId != null) {
            statement = statement.param("channelId", channelId);
        }
        if (allowedAgentIds != null) {
            statement = statement.param("allowedAgentIds", allowedAgentIds);
        }
        return statement.query(this::mapRecord).optional();
    }

    /**
     * 按主键查询反馈。
     *
     * @param feedbackId 反馈主键
     * @return 反馈记录
     */
    public Optional<FeedbackRecord> findById(long feedbackId) {
        return Optional.ofNullable(feedbackMapper.selectById(feedbackId))
                .map(this::toRecord);
    }

    /**
     * 使用 MyBatis-Plus 分页查询反馈。
     *
     * @param query 查询条件
     * @return 反馈分页
     */
    public FeedbackPage findPage(FeedbackPageQuery query) {
        QueryWrapper<FeedbackEntity> wrapper = new QueryWrapper<>();
        if (query.createdFrom() != null) {
            wrapper.ge("created_at", query.createdFrom());
        }
        if (query.createdTo() != null) {
            wrapper.lt("created_at", query.createdTo());
        }
        if (query.agentId() != null) {
            wrapper.eq("agent_id", query.agentId());
        }
        if (query.channelId() != null) {
            wrapper.eq("channel_id", query.channelId());
        }
        if (query.subjectKeyHash() != null) {
            wrapper.eq("subject_key_hash", query.subjectKeyHash());
        }
        if (query.feedbackType() != null) {
            wrapper.eq("feedback_type", query.feedbackType());
        }
        if (query.handlingStatus() != null) {
            wrapper.eq("handling_status", query.handlingStatus());
        }
        if (query.optimizationStatus() != null) {
            wrapper.eq("optimization_status", query.optimizationStatus());
        }
        wrapper.orderByDesc("updated_at", "id");
        Page<FeedbackEntity> page = feedbackMapper.selectPage(
                Page.of(query.page(), query.size()),
                wrapper);
        return new FeedbackPage(
                page.getRecords().stream().map(this::toRecord).toList(),
                page.getTotal());
    }

    /**
     * 保存运营处理状态、备注和处理人时间。
     *
     * @param feedbackId 反馈主键
     * @param administratorId 管理员主键
     * @param update 处理内容
     * @return 更新后的反馈
     */
    public Optional<FeedbackRecord> updateHandling(
            long feedbackId,
            long administratorId,
            FeedbackHandlingUpdate update) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        UPDATE agent_message_feedback
                        SET handling_status = :handlingStatus,
                            handling_note = :handlingNote,
                            optimization_status = :optimizationStatus,
                            optimization_note = :optimizationNote,
                            handled_by_user_id = :administratorId,
                            handled_at = :handledAt,
                            updated_at = :handledAt
                        WHERE id = :feedbackId
                        RETURNING
                        """
                                + FEEDBACK_COLUMNS)
                .param("handlingStatus", update.handlingStatus())
                .param("handlingNote", update.handlingNote(), Types.VARCHAR)
                .param("optimizationStatus", update.optimizationStatus())
                .param(
                        "optimizationNote",
                        update.optimizationNote(),
                        Types.VARCHAR)
                .param("administratorId", administratorId)
                .param("handledAt", now)
                .param("feedbackId", feedbackId)
                .query(this::mapRecord)
                .optional();
    }

    /**
     * 将数据库结果转换为反馈记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 反馈记录
     * @throws SQLException 字段读取失败
     */
    private FeedbackRecord mapRecord(ResultSet resultSet, int rowNumber)
            throws SQLException {
        return new FeedbackRecord(
                resultSet.getLong("id"),
                resultSet.getLong("message_id"),
                resultSet.getLong("conversation_id"),
                resultSet.getLong("agent_id"),
                resultSet.getObject("channel_id", Long.class),
                resultSet.getString("subject_key_hash"),
                resultSet.getString("feedback_type"),
                resultSet.getString("category"),
                resultSet.getString("content"),
                resultSet.getString("handling_status"),
                resultSet.getString("handling_note"),
                resultSet.getString("optimization_status"),
                resultSet.getString("optimization_note"),
                resultSet.getObject("handled_by_user_id", Long.class),
                resultSet.getObject("handled_at", OffsetDateTime.class),
                resultSet.getObject("created_at", OffsetDateTime.class),
                resultSet.getObject("updated_at", OffsetDateTime.class));
    }

    /**
     * 将 MyBatis-Plus 实体转换为反馈记录。
     *
     * @param entity 反馈实体
     * @return 反馈记录
     */
    private FeedbackRecord toRecord(FeedbackEntity entity) {
        return new FeedbackRecord(
                entity.id,
                entity.messageId,
                entity.conversationId,
                entity.agentId,
                entity.channelId,
                entity.subjectKeyHash,
                entity.feedbackType,
                entity.category,
                entity.content,
                entity.handlingStatus,
                entity.handlingNote,
                entity.optimizationStatus,
                entity.optimizationNote,
                entity.handledByUserId,
                entity.handledAt,
                entity.createdAt,
                entity.updatedAt);
    }

    public record FeedbackSubmission(
            String feedbackType,
            String category,
            String content) {
    }

    public record FeedbackHandlingUpdate(
            String handlingStatus,
            String handlingNote,
            String optimizationStatus,
            String optimizationNote) {
    }

    public record FeedbackPageQuery(
            int page,
            int size,
            OffsetDateTime createdFrom,
            OffsetDateTime createdTo,
            Long agentId,
            Long channelId,
            String subjectKeyHash,
            String feedbackType,
            String handlingStatus,
            String optimizationStatus) {
    }

    public record FeedbackPage(
            List<FeedbackRecord> items,
            long total) {
    }

    public record FeedbackRecord(
            long id,
            long messageId,
            long conversationId,
            long agentId,
            Long channelId,
            String subjectKeyHash,
            String feedbackType,
            String category,
            String content,
            String handlingStatus,
            String handlingNote,
            String optimizationStatus,
            String optimizationNote,
            Long handledByUserId,
            OffsetDateTime handledAt,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }
}
