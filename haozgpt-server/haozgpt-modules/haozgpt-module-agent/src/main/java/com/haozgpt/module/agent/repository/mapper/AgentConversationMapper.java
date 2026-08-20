package com.haozgpt.module.agent.repository.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.haozgpt.module.agent.repository.entity.AgentConversationEntity;
import java.time.OffsetDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface AgentConversationMapper extends BaseMapper<AgentConversationEntity> {

    /**
     * 分页查询当前管理员拥有的门户会话。
     *
     * @param page 分页参数
     * @param ownerUserId 管理员主键
     * @return 门户会话分页
     */
    @Select("""
            SELECT conversation.id,
                   conversation.title,
                   conversation.agent_id AS agentId,
                   agent.name AS agentName,
                   conversation.workflow_version AS publicationVersion,
                   conversation.session_id AS sessionId,
                   conversation.created_at AS createdAt,
                   conversation.updated_at AS updatedAt
            FROM agent_conversation conversation
            JOIN agent_definition agent
              ON agent.id = conversation.agent_id
            WHERE conversation.owner_user_id = #{ownerUserId}
              AND conversation.workflow_source = 'PUBLISHED'
            ORDER BY conversation.updated_at DESC, conversation.id DESC
            """)
    IPage<PortalConversationRow> selectPortalPage(
            Page<PortalConversationRow> page,
            @Param("ownerUserId") long ownerUserId);

    /**
     * 查询当前管理员拥有的一条门户会话。
     *
     * @param conversationId 会话主键
     * @param ownerUserId 管理员主键
     * @return 门户会话或空值
     */
    @Select("""
            SELECT conversation.id,
                   conversation.title,
                   conversation.agent_id AS agentId,
                   agent.name AS agentName,
                   conversation.workflow_version AS publicationVersion,
                   conversation.session_id AS sessionId,
                   conversation.created_at AS createdAt,
                   conversation.updated_at AS updatedAt
            FROM agent_conversation conversation
            JOIN agent_definition agent
              ON agent.id = conversation.agent_id
            WHERE conversation.id = #{conversationId}
              AND conversation.owner_user_id = #{ownerUserId}
              AND conversation.workflow_source = 'PUBLISHED'
            """)
    PortalConversationRow selectOwnedPortalConversation(
            @Param("conversationId") long conversationId,
            @Param("ownerUserId") long ownerUserId);

    /**
     * 锁定当前管理员拥有的一条门户会话。
     *
     * @param conversationId 会话主键
     * @param ownerUserId 管理员主键
     * @return 门户会话或空值
     */
    @Select("""
            SELECT conversation.id,
                   conversation.title,
                   conversation.agent_id AS agentId,
                   agent.name AS agentName,
                   conversation.workflow_version AS publicationVersion,
                   conversation.session_id AS sessionId,
                   conversation.created_at AS createdAt,
                   conversation.updated_at AS updatedAt
            FROM agent_conversation conversation
            JOIN agent_definition agent
              ON agent.id = conversation.agent_id
            WHERE conversation.id = #{conversationId}
              AND conversation.owner_user_id = #{ownerUserId}
              AND conversation.workflow_source = 'PUBLISHED'
            FOR UPDATE OF conversation
            """)
    PortalConversationRow selectOwnedPortalConversationForUpdate(
            @Param("conversationId") long conversationId,
            @Param("ownerUserId") long ownerUserId);

    /**
     * 检查门户会话固定执行维度是否已有运行中记录。
     *
     * @param conversationId 会话主键
     * @return 是否存在运行中记录
     */
    @Select("""
            SELECT EXISTS (
                SELECT 1
                FROM agent_conversation conversation
                JOIN agent_run run
                  ON run.conversation_id = conversation.id
                  OR (
                      run.conversation_id IS NULL
                      AND run.agent_id = conversation.agent_id
                      AND run.workflow_source = conversation.workflow_source
                      AND run.workflow_version = conversation.workflow_version
                      AND run.session_id = conversation.session_id
                  )
                WHERE conversation.id = #{conversationId}
                  AND run.status = 'RUNNING'
            )
            """)
    boolean hasRunningRun(@Param("conversationId") long conversationId);

    /**
     * 查询当前管理员拥有的调试会话。
     *
     * @param agentId Agent 主键
     * @param conversationId 会话主键
     * @param ownerUserId 管理员主键
     * @return 调试会话或空值
     */
    @Select("""
            SELECT conversation.id,
                   conversation.title,
                   conversation.agent_id AS agentId,
                   agent.name AS agentName,
                   conversation.workflow_version AS draftVersion,
                   conversation.session_id AS sessionId,
                   conversation.owner_user_id AS ownerUserId,
                   conversation.conversation_scope AS conversationScope,
                   conversation.created_at AS createdAt,
                   conversation.updated_at AS updatedAt
            FROM agent_conversation conversation
            JOIN agent_definition agent
              ON agent.id = conversation.agent_id
            WHERE conversation.id = #{conversationId}
              AND conversation.agent_id = #{agentId}
              AND conversation.owner_user_id = #{ownerUserId}
              AND conversation.conversation_scope = 'DEBUG'
            """)
    DebugConversationRow selectOwnedDebugConversation(
            @Param("agentId") long agentId,
            @Param("conversationId") long conversationId,
            @Param("ownerUserId") long ownerUserId);

    /**
     * 锁定当前管理员拥有的调试会话。
     *
     * @param agentId Agent 主键
     * @param conversationId 会话主键
     * @param ownerUserId 管理员主键
     * @return 调试会话或空值
     */
    @Select("""
            SELECT conversation.id,
                   conversation.title,
                   conversation.agent_id AS agentId,
                   agent.name AS agentName,
                   conversation.workflow_version AS draftVersion,
                   conversation.session_id AS sessionId,
                   conversation.owner_user_id AS ownerUserId,
                   conversation.conversation_scope AS conversationScope,
                   conversation.created_at AS createdAt,
                   conversation.updated_at AS updatedAt
            FROM agent_conversation conversation
            JOIN agent_definition agent
              ON agent.id = conversation.agent_id
            WHERE conversation.id = #{conversationId}
              AND conversation.agent_id = #{agentId}
              AND conversation.owner_user_id = #{ownerUserId}
              AND conversation.conversation_scope = 'DEBUG'
            FOR UPDATE OF conversation
            """)
    DebugConversationRow selectOwnedDebugConversationForUpdate(
            @Param("agentId") long agentId,
            @Param("conversationId") long conversationId,
            @Param("ownerUserId") long ownerUserId);

    /**
     * 更新调试会话使用的最新草稿版本。
     *
     * @param conversationId 会话主键
     * @param draftVersion 草稿版本
     * @return 更新行数
     */
    @Update("""
            UPDATE agent_conversation
            SET workflow_version = #{draftVersion},
                updated_at = CURRENT_TIMESTAMP
            WHERE id = #{conversationId}
              AND conversation_scope = 'DEBUG'
            """)
    int updateDebugDraftVersion(
            @Param("conversationId") long conversationId,
            @Param("draftVersion") long draftVersion);

    /**
     * 创建或复用公开、调试场景的匿名会话。
     *
     * @param agentId Agent 主键
     * @param workflowSource 工作流来源
     * @param workflowVersion 工作流版本
     * @param sessionId 会话标识
     * @return 匿名会话主键
     */
    @Select("""
            INSERT INTO agent_conversation (
                agent_id, workflow_source, workflow_version,
                session_id, owner_user_id, title
            )
            VALUES (
                #{agentId}, #{workflowSource}, #{workflowVersion},
                #{sessionId}, NULL, '新对话'
            )
            ON CONFLICT (
                agent_id, workflow_source, workflow_version, session_id
            )
            DO UPDATE SET updated_at = CURRENT_TIMESTAMP
            WHERE agent_conversation.owner_user_id IS NULL
            RETURNING id
            """)
    Long upsertAnonymousConversation(
            @Param("agentId") long agentId,
            @Param("workflowSource") String workflowSource,
            @Param("workflowVersion") long workflowVersion,
            @Param("sessionId") String sessionId);

    /**
     * 刷新会话最近活动时间。
     *
     * @param conversationId 会话主键
     * @return 更新行数
     */
    @Update("""
            UPDATE agent_conversation
            SET updated_at = CURRENT_TIMESTAMP
            WHERE id = #{conversationId}
            """)
    int touchConversation(@Param("conversationId") long conversationId);

    record PortalConversationRow(
            long id,
            String title,
            long agentId,
            String agentName,
            long publicationVersion,
            String sessionId,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    /**
     * 调试会话查询投影。
     *
     * @param id 会话主键
     * @param title 会话标题
     * @param agentId Agent 主键
     * @param agentName Agent 名称
     * @param draftVersion 当前使用的草稿版本
     * @param sessionId 会话标识
     * @param ownerUserId 所有者主键
     * @param conversationScope 会话场景
     * @param createdAt 创建时间
     * @param updatedAt 更新时间
     */
    record DebugConversationRow(
            long id,
            String title,
            long agentId,
            String agentName,
            long draftVersion,
            String sessionId,
            long ownerUserId,
            String conversationScope,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }
}
