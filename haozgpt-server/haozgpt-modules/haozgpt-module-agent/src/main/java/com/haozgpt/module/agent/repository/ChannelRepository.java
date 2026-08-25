package com.haozgpt.module.agent.repository;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.haozgpt.module.agent.repository.mapper.ChannelMapper;
import java.time.OffsetDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class ChannelRepository {

    private final JdbcClient jdbcClient;
    private final ChannelMapper channelMapper;
    private final TransactionTemplate transactionTemplate;

    /**
     * 创建渠道仓储。
     *
     * @param jdbcClient JDBC 客户端
     * @param channelMapper 渠道 Mapper
     * @param transactionManager 事务管理器
     */
    @Autowired
    public ChannelRepository(
            JdbcClient jdbcClient,
            ChannelMapper channelMapper,
            PlatformTransactionManager transactionManager) {
        this.jdbcClient = jdbcClient;
        this.channelMapper = channelMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * 分页查询渠道。
     *
     * @param query 查询条件
     * @return 渠道分页
     */
    public ChannelPageRecord findPage(ChannelPageQuery query) {
        QueryWrapper<ChannelEntity> wrapper = new QueryWrapper<>();
        if (query.agentId() != null) {
            wrapper.eq("agent_id", query.agentId());
        }
        if (query.channelType() != null) {
            wrapper.eq("channel_type", query.channelType());
        }
        if (query.status() != null) {
            wrapper.eq("status", query.status());
        }
        if (query.keyword() != null) {
            wrapper.like("name", query.keyword());
        }
        wrapper.orderByDesc("updated_at", "id");
        Page<ChannelEntity> page = channelMapper.selectPage(
                Page.of(query.page(), query.size()),
                wrapper);
        return new ChannelPageRecord(
                page.getRecords().stream().map(this::toRecord).toList(),
                page.getTotal());
    }

    /**
     * 按主键查询渠道。
     *
     * @param channelId 渠道主键
     * @return 渠道记录
     */
    public Optional<ChannelRecord> findById(long channelId) {
        ChannelEntity entity = channelMapper.selectById(channelId);
        return Optional.ofNullable(entity).map(this::toRecord);
    }

    /**
     * 按公开标识查询渠道。
     *
     * @param channelKey 渠道标识
     * @return 渠道记录
     */
    public Optional<ChannelRecord> findByKey(String channelKey) {
        QueryWrapper<ChannelEntity> wrapper = new QueryWrapper<>();
        wrapper.eq("channel_key", channelKey);
        return Optional.ofNullable(channelMapper.selectOne(wrapper))
                .map(this::toRecord);
    }

    /**
     * 创建渠道。
     *
     * @param channel 渠道记录
     * @return 已创建渠道
     */
    public ChannelRecord create(ChannelRecord channel) {
        ChannelEntity entity = toEntity(channel);
        channelMapper.insert(entity);
        return findById(entity.id).orElseThrow();
    }

    /**
     * 更新渠道。
     *
     * @param channel 渠道记录
     * @return 是否更新成功
     */
    public boolean update(ChannelRecord channel) {
        return channelMapper.updateById(toEntity(channel)) == 1;
    }

    /**
     * 删除渠道。
     *
     * @param channelId 渠道主键
     * @return 是否删除成功
     */
    public boolean delete(long channelId) {
        return channelMapper.deleteById(channelId) == 1;
    }

    /**
     * 替换渠道知识库子集。
     *
     * @param channelId 渠道主键
     * @param knowledgeBaseIds 知识库主键
     */
    public void replaceKnowledgeBaseIds(
            long channelId,
            Set<Long> knowledgeBaseIds) {
        jdbcClient.sql(
                        """
                        DELETE FROM agent_channel_knowledge_base
                        WHERE channel_id = :channelId
                        """)
                .param("channelId", channelId)
                .update();
        for (Long knowledgeBaseId : knowledgeBaseIds) {
            jdbcClient.sql(
                            """
                            INSERT INTO agent_channel_knowledge_base (
                                channel_id, knowledge_base_id
                            )
                            VALUES (:channelId, :knowledgeBaseId)
                            """)
                    .param("channelId", channelId)
                    .param("knowledgeBaseId", knowledgeBaseId)
                    .update();
        }
    }

    /**
     * 查询固定发布版本并校验 Agent 归属。
     *
     * @param publicationId 发布主键
     * @param agentId Agent 主键
     * @return 发布引用
     */
    public Optional<PublicationReference> findPublicationVersion(
            long publicationId,
            long agentId) {
        return jdbcClient.sql(
                        """
                        SELECT id, agent_id, version_no, status
                        FROM agent_publication
                        WHERE id = :publicationId
                          AND agent_id = :agentId
                        """)
                .param("publicationId", publicationId)
                .param("agentId", agentId)
                .query((resultSet, rowNumber) -> new PublicationReference(
                        resultSet.getLong("id"),
                        resultSet.getLong("agent_id"),
                        resultSet.getLong("version_no"),
                        resultSet.getString("status")))
                .optional();
    }

    /**
     * 原子占用渠道分钟和每日额度，并创建待补全访问日志。
     *
     * @param channelId 渠道主键
     * @param minuteLimit 每分钟上限
     * @param dailyQuota 每日上限
     * @param requestId 请求标识
     * @param now 当前时间
     * @return 是否占用成功
     */
    public boolean consumeChannelQuota(
            long channelId,
            Integer minuteLimit,
            Integer dailyQuota,
            String requestId,
            OffsetDateTime now) {
        Boolean accepted = transactionTemplate.execute(status -> {
            jdbcClient.sql(
                            """
                            SELECT id
                            FROM agent_channel
                            WHERE id = :channelId
                            FOR UPDATE
                            """)
                    .param("channelId", channelId)
                    .query(Long.class)
                    .single();
            UsageCount usage = jdbcClient.sql(
                            """
                            SELECT
                                COUNT(*) FILTER (
                                    WHERE created_at >= date_trunc(
                                        'minute', CAST(:now AS TIMESTAMPTZ)
                                    )
                                ) AS minute_count,
                                COUNT(*) FILTER (
                                    WHERE created_at >= date_trunc(
                                        'day', CAST(:now AS TIMESTAMPTZ)
                                    )
                                ) AS day_count
                            FROM sys_open_api_access_log
                            WHERE channel_id = :channelId
                              AND path_template =
                                  '/api/public/v1/channels/{channelKey}/runs'
                              AND created_at >= date_trunc(
                                  'day', CAST(:now AS TIMESTAMPTZ)
                              )
                            """)
                    .param("channelId", channelId)
                    .param("now", now)
                    .query((resultSet, rowNumber) -> new UsageCount(
                            resultSet.getLong("minute_count"),
                            resultSet.getLong("day_count")))
                    .single();
            if ((minuteLimit != null && usage.minuteCount() >= minuteLimit)
                    || (dailyQuota != null && usage.dayCount() >= dailyQuota)) {
                return false;
            }
            return jdbcClient.sql(
                            """
                            INSERT INTO sys_open_api_access_log (
                                access_type, channel_id, request_id, trace_id,
                                http_method, path_template, created_at
                            )
                            VALUES (
                                'PUBLIC', :channelId, :requestId, :requestId,
                                'POST',
                                '/api/public/v1/channels/{channelKey}/runs',
                                :now
                            )
                            ON CONFLICT (request_id) DO NOTHING
                            """)
                    .param("channelId", channelId)
                    .param("requestId", requestId)
                    .param("now", now)
                    .update() == 1;
        });
        return Boolean.TRUE.equals(accepted);
    }

    /**
     * 原子创建官方回调唯一访问事实，并在重复事件时返回已有运行。
     *
     * @param channelId 渠道主键
     * @param agentId Agent 主键
     * @param externalEventId 外部事件标识
     * @param requestId 请求标识
     * @param requestDigest 请求摘要
     * @param subjectKeyHash 主体摘要
     * @param minuteLimit 每分钟上限
     * @param dailyQuota 每日上限
     * @param now 当前时间
     * @return 回调占位结果
     */
    public CallbackReservation reserveCallbackEvent(
            long channelId,
            long agentId,
            String externalEventId,
            String requestId,
            String requestDigest,
            String subjectKeyHash,
            Integer minuteLimit,
            Integer dailyQuota,
            OffsetDateTime now) {
        return transactionTemplate.execute(status -> {
            jdbcClient.sql(
                            """
                            SELECT id
                            FROM agent_channel
                            WHERE id = :channelId
                            FOR UPDATE
                            """)
                    .param("channelId", channelId)
                    .query(Long.class)
                    .single();
            Optional<CallbackReservation> existing = jdbcClient.sql(
                            """
                            SELECT run_id, response_status
                            FROM sys_open_api_access_log
                            WHERE channel_id = :channelId
                              AND external_event_id = :externalEventId
                            """)
                    .param("channelId", channelId)
                    .param("externalEventId", externalEventId)
                    .query((resultSet, rowNumber) -> new CallbackReservation(
                            false,
                            false,
                            resultSet.getObject("run_id", Long.class),
                            resultSet.getObject(
                                    "response_status",
                                    Integer.class)))
                    .optional();
            if (existing.isPresent()) {
                return existing.get();
            }
            UsageCount usage = jdbcClient.sql(
                            """
                            SELECT
                                COUNT(*) FILTER (
                                    WHERE created_at >= date_trunc(
                                        'minute', CAST(:now AS TIMESTAMPTZ)
                                    )
                                ) AS minute_count,
                                COUNT(*) FILTER (
                                    WHERE created_at >= date_trunc(
                                        'day', CAST(:now AS TIMESTAMPTZ)
                                    )
                                ) AS day_count
                            FROM sys_open_api_access_log
                            WHERE channel_id = :channelId
                              AND access_type = 'CALLBACK'
                              AND created_at >= date_trunc(
                                  'day', CAST(:now AS TIMESTAMPTZ)
                              )
                            """)
                    .param("channelId", channelId)
                    .param("now", now)
                    .query((resultSet, rowNumber) -> new UsageCount(
                            resultSet.getLong("minute_count"),
                            resultSet.getLong("day_count")))
                    .single();
            if ((minuteLimit != null && usage.minuteCount() >= minuteLimit)
                    || (dailyQuota != null
                    && usage.dayCount() >= dailyQuota)) {
                return new CallbackReservation(
                        false,
                        true,
                        null,
                        429);
            }
            int inserted = jdbcClient.sql(
                            """
                            INSERT INTO sys_open_api_access_log (
                                access_type, channel_id, agent_id,
                                request_id, trace_id, external_event_id,
                                request_digest, http_method, path_template,
                                subject_key_hash, created_at
                            )
                            VALUES (
                                'CALLBACK', :channelId, :agentId,
                                :requestId, :requestId, :externalEventId,
                                :requestDigest, 'POST',
                                '/api/callback/v1/channels/{channelKey}',
                                :subjectKeyHash, :now
                            )
                            ON CONFLICT (
                                channel_id, external_event_id
                            ) WHERE external_event_id IS NOT NULL
                            DO NOTHING
                            """)
                    .param("channelId", channelId)
                    .param("agentId", agentId)
                    .param("requestId", requestId)
                    .param("externalEventId", externalEventId)
                    .param("requestDigest", requestDigest)
                    .param("subjectKeyHash", subjectKeyHash)
                    .param("now", now)
                    .update();
            if (inserted == 1) {
                return new CallbackReservation(
                        true,
                        false,
                        null,
                        null);
            }
            return jdbcClient.sql(
                            """
                            SELECT run_id, response_status
                            FROM sys_open_api_access_log
                            WHERE channel_id = :channelId
                              AND external_event_id = :externalEventId
                            """)
                    .param("channelId", channelId)
                    .param("externalEventId", externalEventId)
                    .query((resultSet, rowNumber) -> new CallbackReservation(
                            false,
                            false,
                            resultSet.getObject("run_id", Long.class),
                            resultSet.getObject(
                                    "response_status",
                                    Integer.class)))
                    .single();
        });
    }

    /**
     * 将官方回调访问事实关联到统一会话和 Agent 运行。
     *
     * @param requestId 请求标识
     * @param conversationId 会话主键
     * @param runId 运行主键
     * @param responseStatus 回调响应状态
     */
    public void attachCallbackRun(
            String requestId,
            long conversationId,
            long runId,
            int responseStatus) {
        jdbcClient.sql(
                        """
                        UPDATE sys_open_api_access_log
                        SET conversation_id = :conversationId,
                            run_id = :runId,
                            response_status = :responseStatus
                        WHERE request_id = :requestId
                          AND access_type = 'CALLBACK'
                        """)
                .param("requestId", requestId)
                .param("conversationId", conversationId)
                .param("runId", runId)
                .param("responseStatus", responseStatus)
                .update();
    }

    /**
     * 幂等创建旧公开地址使用的兼容 Web 渠道。
     *
     * @param agentId Agent 主键
     * @param agentName Agent 名称
     */
    public void ensureLegacyWebChannel(long agentId, String agentName) {
        jdbcClient.sql(
                        """
                        INSERT INTO agent_channel (
                            channel_key, name, channel_type, agent_id,
                            publication_mode, status, access_policy
                        )
                        VALUES (
                            :channelKey, LEFT(:agentName || ' 兼容 Web', 100),
                            'WEB', :agentId, 'CURRENT', 'ENABLED', 'ANONYMOUS'
                        )
                        ON CONFLICT (channel_key) DO NOTHING
                        """)
                .param("channelKey", "legacy-web-" + agentId)
                .param("agentName", agentName)
                .param("agentId", agentId)
                .update();
    }

    /**
     * 创建或复用渠道会话。
     *
     * @param channel 渠道记录
     * @param publicationVersion 发布版本
     * @param sessionId 会话标识
     * @param subject 主体信息
     * @return 会话主键
     */
    public long upsertConversation(
            ChannelRecord channel,
            long publicationVersion,
            String sessionId,
            ConversationSubject subject) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_conversation (
                            agent_id, workflow_source, workflow_version,
                            conversation_scope, session_id, owner_user_id, title,
                            channel_id, subject_type, subject_key_hash,
                            subject_display_name, external_conversation_id
                        )
                        VALUES (
                            :agentId, 'PUBLISHED', :publicationVersion,
                            :conversationScope, :sessionId, NULL, '新对话',
                            :channelId, :subjectType, :subjectKeyHash,
                            :subjectDisplayName, :externalConversationId
                        )
                        ON CONFLICT (
                            agent_id, workflow_source, workflow_version, session_id
                        )
                        DO UPDATE SET
                            channel_id = EXCLUDED.channel_id,
                            subject_type = EXCLUDED.subject_type,
                            subject_key_hash = EXCLUDED.subject_key_hash,
                            subject_display_name = EXCLUDED.subject_display_name,
                            external_conversation_id =
                                EXCLUDED.external_conversation_id,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE agent_conversation.owner_user_id IS NULL
                        RETURNING id
                        """)
                .param("agentId", channel.agentId())
                .param("publicationVersion", publicationVersion)
                .param("conversationScope", conversationScope(channel.channelType()))
                .param("sessionId", sessionId)
                .param("channelId", channel.id())
                .param("subjectType", subject.subjectType())
                .param("subjectKeyHash", subject.subjectKeyHash())
                .param("subjectDisplayName", subject.subjectDisplayName())
                .param("externalConversationId", subject.externalConversationId())
                .query(Long.class)
                .single();
    }

    /**
     * 创建一条由平台 API Key 独占的开放会话。
     *
     * @param agentId Agent 主键
     * @param publicationVersion 固定发布版本
     * @param sessionId 服务端会话标识
     * @param subjectKeyHash API Key 不可逆归属摘要
     * @param externalConversationId 调用方会话标识
     * @param title 会话标题
     * @return 已创建开放会话
     */
    public OpenApiConversationRecord createOpenApiConversation(
            long agentId,
            long publicationVersion,
            String sessionId,
            String subjectKeyHash,
            String externalConversationId,
            String title) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_conversation (
                            agent_id, workflow_source, workflow_version,
                            conversation_scope, session_id, owner_user_id,
                            title, subject_type, subject_key_hash,
                            external_conversation_id
                        )
                        VALUES (
                            :agentId, 'PUBLISHED', :publicationVersion,
                            'OPEN_API', :sessionId, NULL,
                            :title, 'EXTERNAL', :subjectKeyHash,
                            :externalConversationId
                        )
                        RETURNING id, agent_id, workflow_version, session_id,
                                  title, external_conversation_id,
                                  created_at, updated_at
                        """)
                .param("agentId", agentId)
                .param("publicationVersion", publicationVersion)
                .param("sessionId", sessionId)
                .param("title", title)
                .param("subjectKeyHash", subjectKeyHash)
                .param("externalConversationId", externalConversationId)
                .query((resultSet, rowNumber) -> new OpenApiConversationRecord(
                        resultSet.getLong("id"),
                        resultSet.getLong("agent_id"),
                        resultSet.getLong("workflow_version"),
                        resultSet.getString("session_id"),
                        resultSet.getString("title"),
                        resultSet.getString("external_conversation_id"),
                        resultSet.getObject("created_at", OffsetDateTime.class),
                        resultSet.getObject("updated_at", OffsetDateTime.class)))
                .single();
    }

    /**
     * 查询属于指定 API Key 的开放会话。
     *
     * @param conversationId 会话主键
     * @param subjectKeyHash API Key 不可逆归属摘要
     * @return 开放会话
     */
    public Optional<OpenApiConversationRecord> findOpenApiConversation(
            long conversationId,
            String subjectKeyHash) {
        return jdbcClient.sql(
                        """
                        SELECT id, agent_id, workflow_version, session_id,
                               title, external_conversation_id,
                               created_at, updated_at
                        FROM agent_conversation
                        WHERE id = :conversationId
                          AND workflow_source = 'PUBLISHED'
                          AND conversation_scope = 'OPEN_API'
                          AND owner_user_id IS NULL
                          AND subject_key_hash = :subjectKeyHash
                        """)
                .param("conversationId", conversationId)
                .param("subjectKeyHash", subjectKeyHash)
                .query((resultSet, rowNumber) -> new OpenApiConversationRecord(
                        resultSet.getLong("id"),
                        resultSet.getLong("agent_id"),
                        resultSet.getLong("workflow_version"),
                        resultSet.getString("session_id"),
                        resultSet.getString("title"),
                        resultSet.getString("external_conversation_id"),
                        resultSet.getObject("created_at", OffsetDateTime.class),
                        resultSet.getObject("updated_at", OffsetDateTime.class)))
                .optional();
    }

    /**
     * 按渠道、会话和服务端会话标识查询公开会话。
     *
     * @param channelId 渠道主键
     * @param conversationId 会话主键
     * @param sessionId 服务端会话标识
     * @return 公开会话
     */
    public Optional<PublicConversationRecord> findPublicConversation(
            long channelId,
            long conversationId,
            String sessionId) {
        return jdbcClient.sql(
                        """
                        SELECT conversation.id,
                               conversation.channel_id,
                               conversation.agent_id,
                               agent.name AS agent_name,
                               conversation.workflow_version,
                               conversation.session_id,
                               conversation.subject_key_hash,
                               conversation.title,
                               conversation.created_at,
                               conversation.updated_at
                        FROM agent_conversation conversation
                        JOIN agent_definition agent
                          ON agent.id = conversation.agent_id
                        WHERE conversation.id = :conversationId
                          AND conversation.channel_id = :channelId
                          AND conversation.session_id = :sessionId
                          AND conversation.owner_user_id IS NULL
                          AND conversation.workflow_source = 'PUBLISHED'
                          AND conversation.conversation_scope IN (
                              'PUBLIC', 'CHANNEL'
                          )
                        """)
                .param("channelId", channelId)
                .param("conversationId", conversationId)
                .param("sessionId", sessionId)
                .query((resultSet, rowNumber) -> new PublicConversationRecord(
                        resultSet.getLong("id"),
                        resultSet.getLong("channel_id"),
                        resultSet.getLong("agent_id"),
                        resultSet.getString("agent_name"),
                        resultSet.getLong("workflow_version"),
                        resultSet.getString("session_id"),
                        resultSet.getString("subject_key_hash"),
                        resultSet.getString("title"),
                        resultSet.getObject("created_at", OffsetDateTime.class),
                        resultSet.getObject("updated_at", OffsetDateTime.class)))
                .optional();
    }

    /**
     * 查询公开会话的可恢复消息。
     *
     * @param conversationId 会话主键
     * @return 按创建顺序排列的消息
     */
    public List<ChannelMessageRecord> findConversationMessages(
            long conversationId) {
        return jdbcClient.sql(
                        """
                        SELECT message.id,
                               message.role,
                               message.content,
                               message.created_at,
                               message.run_id,
                               message.citations::text AS citations,
                               CASE
                                   WHEN message.role = 'USER' THEN 'completed'
                                   WHEN run.status = 'RUNNING' THEN 'running'
                                   WHEN run.status = 'SUCCEEDED' THEN 'completed'
                                   WHEN run.status = 'FAILED' THEN 'failed'
                                   WHEN run.status = 'CANCELLED' THEN 'stopped'
                                   ELSE 'completed'
                               END AS status,
                               run.request_id,
                               run.duration_ms
                        FROM agent_message message
                        LEFT JOIN agent_run run
                          ON run.id = message.run_id
                        WHERE message.conversation_id = :conversationId
                        ORDER BY message.id
                        """)
                .param("conversationId", conversationId)
                .query((resultSet, rowNumber) -> new ChannelMessageRecord(
                        resultSet.getLong("id"),
                        resultSet.getString("role"),
                        resultSet.getString("content"),
                        resultSet.getObject("created_at", OffsetDateTime.class),
                        resultSet.getObject("run_id", Long.class),
                        resultSet.getString("citations"),
                        resultSet.getString("status"),
                        resultSet.getString("request_id"),
                        resultSet.getObject("duration_ms", Long.class)))
                .list();
    }

    /**
     * 判断会话是否仍有运行中的回答。
     *
     * @param conversationId 会话主键
     * @return 是否存在运行中记录
     */
    public boolean hasRunningRun(long conversationId) {
        return jdbcClient.sql(
                        """
                        SELECT EXISTS (
                            SELECT 1
                            FROM agent_run
                            WHERE conversation_id = :conversationId
                              AND status = 'RUNNING'
                        )
                        """)
                .param("conversationId", conversationId)
                .query(Boolean.class)
                .single();
    }

    /**
     * 判断运行是否属于指定会话。
     *
     * @param conversationId 会话主键
     * @param runId 运行主键
     * @return 是否属于当前会话
     */
    public boolean isRunOwnedByConversation(
            long conversationId,
            long runId) {
        return jdbcClient.sql(
                        """
                        SELECT EXISTS (
                            SELECT 1
                            FROM agent_run
                            WHERE id = :runId
                              AND conversation_id = :conversationId
                        )
                        """)
                .param("conversationId", conversationId)
                .param("runId", runId)
                .query(Boolean.class)
                .single();
    }

    /**
     * 查询助手消息之前最近一条用户问题。
     *
     * @param conversationId 会话主键
     * @param assistantMessageId 助手消息主键
     * @return 原用户问题
     */
    public Optional<String> findUserMessageBeforeAssistant(
            long conversationId,
            long assistantMessageId) {
        return jdbcClient.sql(
                        """
                        SELECT user_message.content
                        FROM agent_message assistant
                        JOIN LATERAL (
                            SELECT content
                            FROM agent_message
                            WHERE conversation_id = assistant.conversation_id
                              AND role = 'USER'
                              AND id < assistant.id
                            ORDER BY id DESC
                            LIMIT 1
                        ) user_message ON TRUE
                        WHERE assistant.id = :assistantMessageId
                          AND assistant.conversation_id = :conversationId
                          AND assistant.role = 'ASSISTANT'
                        """)
                .param("conversationId", conversationId)
                .param("assistantMessageId", assistantMessageId)
                .query(String.class)
                .optional();
    }

    /**
     * 更新渠道自检结果。
     *
     * @param channelId 渠道主键
     * @param status 自检状态
     * @param checkedAt 自检时间
     * @param errorSummary 脱敏错误
     */
    public void updateSelfCheck(
            long channelId,
            String status,
            OffsetDateTime checkedAt,
            String errorSummary) {
        jdbcClient.sql(
                        """
                        UPDATE agent_channel
                        SET self_check_status = :status,
                            last_self_checked_at = :checkedAt,
                            error_summary = :errorSummary,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :channelId
                        """)
                .param("channelId", channelId)
                .param("status", status)
                .param("checkedAt", checkedAt)
                .param("errorSummary", errorSummary)
                .update();
    }

    /**
     * 将渠道实体转换为业务记录。
     *
     * @param entity 渠道实体
     * @return 渠道记录
     */
    private ChannelRecord toRecord(ChannelEntity entity) {
        PublicationReference publication = entity.publicationId == null
                ? null
                : findPublicationVersion(entity.publicationId, entity.agentId)
                        .orElse(null);
        return new ChannelRecord(
                entity.id,
                entity.channelKey,
                entity.name,
                entity.channelType,
                entity.agentId,
                entity.publicationMode,
                entity.publicationId,
                publication == null ? null : publication.versionNo(),
                publication == null ? null : publication.status(),
                entity.status,
                entity.accessPolicy,
                entity.welcomeMessage,
                entity.fallbackMessage,
                entity.rateLimitPerMinute,
                entity.dailyQuota,
                entity.ipAllowlist,
                entity.domainAllowlist,
                entity.configSchemaVersion,
                entity.configJson,
                entity.encryptedSecret,
                entity.selfCheckStatus,
                entity.lastSelfCheckedAt,
                entity.errorSummary,
                findKnowledgeBaseIds(entity.id),
                entity.createdAt,
                entity.updatedAt);
    }

    /**
     * 将业务记录转换为渠道实体。
     *
     * @param channel 渠道记录
     * @return 渠道实体
     */
    private ChannelEntity toEntity(ChannelRecord channel) {
        ChannelEntity entity = new ChannelEntity();
        entity.id = channel.id() == 0 ? null : channel.id();
        entity.channelKey = channel.channelKey();
        entity.name = channel.name();
        entity.channelType = channel.channelType();
        entity.agentId = channel.agentId();
        entity.publicationMode = channel.publicationMode();
        entity.publicationId = channel.publicationId();
        entity.status = channel.status();
        entity.accessPolicy = channel.accessPolicy();
        entity.welcomeMessage = channel.welcomeMessage();
        entity.fallbackMessage = channel.fallbackMessage();
        entity.rateLimitPerMinute = channel.rateLimitPerMinute();
        entity.dailyQuota = channel.dailyQuota();
        entity.ipAllowlist = channel.ipAllowlistJson();
        entity.domainAllowlist = channel.domainAllowlistJson();
        entity.configSchemaVersion = channel.configSchemaVersion();
        entity.configJson = channel.configJson();
        entity.encryptedSecret = channel.encryptedSecret();
        entity.selfCheckStatus = channel.selfCheckStatus();
        entity.lastSelfCheckedAt = channel.lastSelfCheckedAt();
        entity.errorSummary = channel.errorSummary();
        return entity;
    }

    /**
     * 查询渠道知识库子集。
     *
     * @param channelId 渠道主键
     * @return 知识库主键集合
     */
    private Set<Long> findKnowledgeBaseIds(long channelId) {
        return new LinkedHashSet<>(jdbcClient.sql(
                        """
                        SELECT knowledge_base_id
                        FROM agent_channel_knowledge_base
                        WHERE channel_id = :channelId
                        ORDER BY knowledge_base_id
                        """)
                .param("channelId", channelId)
                .query(Long.class)
                .list());
    }

    /**
     * 根据渠道类型确定会话场景。
     *
     * @param channelType 渠道类型
     * @return 会话场景
     */
    private String conversationScope(String channelType) {
        return switch (channelType) {
            case "WE_COM", "DINGTALK", "WECHAT_OFFICIAL",
                    "WECHAT_MINI_PROGRAM" -> "CHANNEL";
            case "OPEN_API" -> "OPEN_API";
            default -> "PUBLIC";
        };
    }

    public record ChannelPageQuery(
            int page,
            int size,
            String keyword,
            Long agentId,
            String channelType,
            String status) {
    }

    public record ChannelPageRecord(
            List<ChannelRecord> records,
            long total) {
    }

    public record PublicationReference(
            long id,
            long agentId,
            long versionNo,
            String status) {
    }

    public record ConversationSubject(
            String subjectType,
            String subjectKeyHash,
            String subjectDisplayName,
            String externalConversationId) {
    }

    public record PublicConversationRecord(
            long id,
            long channelId,
            long agentId,
            String agentName,
            long publicationVersion,
            String sessionId,
            String subjectKeyHash,
            String title,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record OpenApiConversationRecord(
            long id,
            long agentId,
            long publicationVersion,
            String sessionId,
            String title,
            String externalConversationId,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record ChannelMessageRecord(
            long id,
            String role,
            String content,
            OffsetDateTime createdAt,
            Long runId,
            String citationsJson,
            String status,
            String requestId,
            Long durationMs) {
    }

    public record CallbackReservation(
            boolean accepted,
            boolean quotaExceeded,
            Long runId,
            Integer responseStatus) {
    }

    private record UsageCount(long minuteCount, long dayCount) {
    }

    public record ChannelRecord(
            long id,
            String channelKey,
            String name,
            String channelType,
            long agentId,
            String publicationMode,
            Long publicationId,
            Long publicationVersion,
            String publicationStatus,
            String status,
            String accessPolicy,
            String welcomeMessage,
            String fallbackMessage,
            Integer rateLimitPerMinute,
            Integer dailyQuota,
            String ipAllowlistJson,
            String domainAllowlistJson,
            int configSchemaVersion,
            String configJson,
            String encryptedSecret,
            String selfCheckStatus,
            OffsetDateTime lastSelfCheckedAt,
            String errorSummary,
            Set<Long> knowledgeBaseIds,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }
}
