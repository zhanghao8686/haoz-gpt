package com.haozgpt.module.agent.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 人工客服会话、消息和追加记录仓储。
 */
@Repository
public class CustomerServiceRepository {

    private static final String CONVERSATION_COLUMNS = """
            conversation.id,
            conversation.agent_id,
            agent.name AS agent_name,
            conversation.channel_id,
            conversation.title,
            conversation.subject_display_name,
            conversation.service_status,
            conversation.assigned_user_id,
            conversation.updated_at
            """;

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    /**
     * 创建人工客服仓储。
     *
     * @param jdbcClient JDBC 客户端
     * @param objectMapper JSON 编解码器
     */
    public CustomerServiceRepository(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 分页查询客服会话。
     *
     * @param page 页码
     * @param size 每页数量
     * @param status 可选客服状态
     * @param assignedUserId 可选处理人主键
     * @return 客服会话分页
     */
    public ConversationPage listConversations(
            int page,
            int size,
            String status,
            Long assignedUserId) {
        long total = queryConversationCount(status, assignedUserId);
        List<ConversationState> items = jdbcClient.sql(
                        """
                        SELECT
                        """
                                + CONVERSATION_COLUMNS
                                + """
                        FROM agent_conversation conversation
                        JOIN agent_definition agent
                          ON agent.id = conversation.agent_id
                        WHERE (
                              (:status IS NULL
                               AND conversation.service_status IN (
                                   'WAITING_HUMAN', 'HUMAN'
                               ))
                              OR conversation.service_status = :status
                        )
                          AND (:assignedUserId IS NULL
                               OR conversation.assigned_user_id = :assignedUserId)
                        ORDER BY conversation.updated_at DESC,
                                 conversation.id DESC
                        LIMIT :limit OFFSET :offset
                        """)
                .param("status", status, Types.VARCHAR)
                .param("assignedUserId", assignedUserId, Types.BIGINT)
                .param("limit", size)
                .param("offset", (page - 1L) * size)
                .query(this::mapConversation)
                .list();
        return new ConversationPage(items, total);
    }

    /**
     * 查询一条客服会话。
     *
     * @param conversationId 会话主键
     * @return 会话状态
     */
    public Optional<ConversationState> findConversation(long conversationId) {
        return queryConversation(conversationId, false);
    }

    /**
     * 使用行锁查询一条客服会话。
     *
     * @param conversationId 会话主键
     * @return 已锁定的会话状态
     */
    public Optional<ConversationState> lockConversation(long conversationId) {
        return queryConversation(conversationId, true);
    }

    /**
     * 更新会话客服状态和当前处理人。
     *
     * @param conversationId 会话主键
     * @param status 新客服状态
     * @param assignedUserId 当前处理人主键
     */
    public void updateState(
            long conversationId,
            String status,
            Long assignedUserId) {
        int updated = jdbcClient.sql(
                        """
                        UPDATE agent_conversation
                        SET service_status = :status,
                            assigned_user_id = :assignedUserId,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :conversationId
                        """)
                .param("conversationId", conversationId)
                .param("status", status)
                .param("assignedUserId", assignedUserId, Types.BIGINT)
                .update();
        if (updated != 1) {
            throw new IllegalStateException("客服会话状态更新失败");
        }
    }

    /**
     * 追加一条客服动作记录。
     *
     * @param command 客服动作
     * @return 新动作记录
     */
    public ServiceRecord appendRecord(ServiceRecordCommand command) {
        return jdbcClient.sql(
                        """
                        INSERT INTO conversation_service_record (
                            conversation_id, action_type, operator_user_id,
                            from_status, to_status, note, metadata
                        )
                        VALUES (
                            :conversationId, :actionType, :operatorUserId,
                            :fromStatus, :toStatus, :note,
                            CAST(:metadata AS JSONB)
                        )
                        RETURNING id, conversation_id, action_type,
                                  operator_user_id, from_status, to_status,
                                  note, metadata::text, created_at
                        """)
                .param("conversationId", command.conversationId())
                .param("actionType", command.actionType())
                .param(
                        "operatorUserId",
                        command.operatorUserId(),
                        Types.BIGINT)
                .param("fromStatus", command.fromStatus(), Types.VARCHAR)
                .param("toStatus", command.toStatus(), Types.VARCHAR)
                .param("note", command.note(), Types.VARCHAR)
                .param("metadata", writeJson(command.metadata()))
                .query(this::mapServiceRecord)
                .single();
    }

    /**
     * 追加一条用户或人工客服消息。
     *
     * @param conversationId 会话主键
     * @param role 消息角色
     * @param content 消息正文
     * @param senderUserId 人工发送人主键
     * @return 新消息
     */
    public CustomerMessage appendMessage(
            long conversationId,
            String role,
            String content,
            Long senderUserId) {
        CustomerMessage message = jdbcClient.sql(
                        """
                        INSERT INTO agent_message (
                            conversation_id, role, content,
                            citations, sender_user_id
                        )
                        VALUES (
                            :conversationId, :role, :content,
                            '[]'::JSONB, :senderUserId
                        )
                        RETURNING id, role, content,
                                  sender_user_id, created_at
                        """)
                .param("conversationId", conversationId)
                .param("role", role)
                .param("content", content)
                .param("senderUserId", senderUserId, Types.BIGINT)
                .query(this::mapMessage)
                .single();
        jdbcClient.sql(
                        """
                        UPDATE agent_conversation
                        SET updated_at = CURRENT_TIMESTAMP
                        WHERE id = :conversationId
                        """)
                .param("conversationId", conversationId)
                .update();
        return message;
    }

    /**
     * 查询会话全部消息。
     *
     * @param conversationId 会话主键
     * @return 消息列表
     */
    public List<CustomerMessage> findMessages(long conversationId) {
        return jdbcClient.sql(
                        """
                        SELECT id, role, content, sender_user_id, created_at
                        FROM agent_message
                        WHERE conversation_id = :conversationId
                        ORDER BY id
                        """)
                .param("conversationId", conversationId)
                .query(this::mapMessage)
                .list();
    }

    /**
     * 查询会话全部客服动作记录。
     *
     * @param conversationId 会话主键
     * @return 客服动作时间线
     */
    public List<ServiceRecord> findRecords(long conversationId) {
        return jdbcClient.sql(
                        """
                        SELECT id, conversation_id, action_type,
                               operator_user_id, from_status, to_status,
                               note, metadata::text, created_at
                        FROM conversation_service_record
                        WHERE conversation_id = :conversationId
                        ORDER BY id
                        """)
                .param("conversationId", conversationId)
                .query(this::mapServiceRecord)
                .list();
    }

    /**
     * 查询推荐回答需要的模型和最近消息。
     *
     * @param conversationId 会话主键
     * @return 推荐回答上下文
     */
    public Optional<RecommendationContext> findRecommendationContext(
            long conversationId) {
        Optional<Long> modelConfigId = jdbcClient.sql(
                        """
                        SELECT agent.model_config_id
                        FROM agent_conversation conversation
                        JOIN agent_definition agent
                          ON agent.id = conversation.agent_id
                        WHERE conversation.id = :conversationId
                        """)
                .param("conversationId", conversationId)
                .query(Long.class)
                .optional();
        if (modelConfigId.isEmpty()) {
            return Optional.empty();
        }
        List<CustomerMessage> messages = jdbcClient.sql(
                        """
                        SELECT id, role, content, sender_user_id, created_at
                        FROM (
                            SELECT id, role, content,
                                   sender_user_id, created_at
                            FROM agent_message
                            WHERE conversation_id = :conversationId
                            ORDER BY id DESC
                            LIMIT 20
                        ) recent
                        ORDER BY id
                        """)
                .param("conversationId", conversationId)
                .query(this::mapMessage)
                .list();
        return Optional.of(new RecommendationContext(
                modelConfigId.get(),
                messages));
    }

    /**
     * 查询客服会话总数。
     *
     * @param status 可选客服状态
     * @param assignedUserId 可选处理人主键
     * @return 会话数量
     */
    private long queryConversationCount(
            String status,
            Long assignedUserId) {
        return jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM agent_conversation
                        WHERE (
                              (:status IS NULL
                               AND service_status IN ('WAITING_HUMAN', 'HUMAN'))
                              OR service_status = :status
                        )
                          AND (:assignedUserId IS NULL
                               OR assigned_user_id = :assignedUserId)
                        """)
                .param("status", status, Types.VARCHAR)
                .param("assignedUserId", assignedUserId, Types.BIGINT)
                .query(Long.class)
                .single();
    }

    /**
     * 查询或锁定一条客服会话。
     *
     * @param conversationId 会话主键
     * @param forUpdate 是否加行锁
     * @return 会话状态
     */
    private Optional<ConversationState> queryConversation(
            long conversationId,
            boolean forUpdate) {
        String lockClause = forUpdate ? " FOR UPDATE OF conversation" : "";
        return jdbcClient.sql(
                        """
                        SELECT
                        """
                                + CONVERSATION_COLUMNS
                                + """
                        FROM agent_conversation conversation
                        JOIN agent_definition agent
                          ON agent.id = conversation.agent_id
                        WHERE conversation.id = :conversationId
                        """
                                + lockClause)
                .param("conversationId", conversationId)
                .query(this::mapConversation)
                .optional();
    }

    /**
     * 将查询行转换为客服会话状态。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 客服会话状态
     * @throws SQLException 字段读取失败
     */
    private ConversationState mapConversation(
            ResultSet resultSet,
            int rowNumber) throws SQLException {
        return new ConversationState(
                resultSet.getLong("id"),
                resultSet.getLong("agent_id"),
                resultSet.getString("agent_name"),
                resultSet.getObject("channel_id", Long.class),
                resultSet.getString("title"),
                resultSet.getString("subject_display_name"),
                resultSet.getString("service_status"),
                resultSet.getObject("assigned_user_id", Long.class),
                resultSet.getObject("updated_at", OffsetDateTime.class));
    }

    /**
     * 将查询行转换为客服消息。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 客服消息
     * @throws SQLException 字段读取失败
     */
    private CustomerMessage mapMessage(
            ResultSet resultSet,
            int rowNumber) throws SQLException {
        return new CustomerMessage(
                resultSet.getLong("id"),
                resultSet.getString("role"),
                resultSet.getString("content"),
                resultSet.getObject("sender_user_id", Long.class),
                resultSet.getObject("created_at", OffsetDateTime.class));
    }

    /**
     * 将查询行转换为客服动作记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 客服动作记录
     * @throws SQLException 字段读取失败
     */
    private ServiceRecord mapServiceRecord(
            ResultSet resultSet,
            int rowNumber) throws SQLException {
        return new ServiceRecord(
                resultSet.getLong("id"),
                resultSet.getLong("conversation_id"),
                resultSet.getString("action_type"),
                resultSet.getObject("operator_user_id", Long.class),
                resultSet.getString("from_status"),
                resultSet.getString("to_status"),
                resultSet.getString("note"),
                readJson(resultSet.getString("metadata")),
                resultSet.getObject("created_at", OffsetDateTime.class));
    }

    /**
     * 将 JSON 转换为数据库文本。
     *
     * @param value JSON 值
     * @return JSON 文本
     */
    private String writeJson(JsonNode value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalArgumentException("客服记录元数据无效", exception);
        }
    }

    /**
     * 读取数据库 JSON 文本。
     *
     * @param value JSON 文本
     * @return JSON 值
     */
    private JsonNode readJson(String value) {
        try {
            return objectMapper.readTree(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("数据库中的客服记录元数据无效", exception);
        }
    }

    public record ConversationState(
            long id,
            long agentId,
            String agentName,
            Long channelId,
            String title,
            String subjectDisplayName,
            String serviceStatus,
            Long assignedUserId,
            OffsetDateTime updatedAt) {
    }

    public record ConversationPage(
            List<ConversationState> items,
            long total) {

        /**
         * 固化客服会话列表。
         */
        public ConversationPage {
            items = List.copyOf(items);
        }
    }

    public record ConversationDetail(
            ConversationState conversation,
            List<CustomerMessage> messages,
            List<ServiceRecord> records) {

        /**
         * 固化会话消息和客服记录列表。
         */
        public ConversationDetail {
            messages = List.copyOf(messages);
            records = List.copyOf(records);
        }
    }

    public record CustomerMessage(
            long id,
            String role,
            String content,
            Long senderUserId,
            OffsetDateTime createdAt) {
    }

    public record ServiceRecord(
            long id,
            long conversationId,
            String actionType,
            Long operatorUserId,
            String fromStatus,
            String toStatus,
            String note,
            JsonNode metadata,
            OffsetDateTime createdAt) {
    }

    public record ServiceRecordCommand(
            long conversationId,
            String actionType,
            Long operatorUserId,
            String fromStatus,
            String toStatus,
            String note,
            JsonNode metadata) {
    }

    public record RecommendationContext(
            long modelConfigId,
            List<CustomerMessage> messages) {

        /**
         * 固化推荐回答使用的消息列表。
         */
        public RecommendationContext {
            messages = List.copyOf(messages);
        }
    }
}
