package com.haozgpt.module.agent.repository.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;

@TableName("agent_conversation")
public class AgentConversationEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long agentId;

    private String workflowSource;

    private Long workflowVersion;

    private String conversationScope;

    private String sessionId;

    private Long ownerUserId;

    private String title;

    private Long channelId;

    private String subjectType;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;

    /**
     * 返回会话主键。
     *
     * @return 会话主键
     */
    public Long getId() {
        return id;
    }

    /**
     * 设置会话主键。
     *
     * @param id 会话主键
     */
    public void setId(Long id) {
        this.id = id;
    }

    /**
     * 返回所属 Agent 主键。
     *
     * @return Agent 主键
     */
    public Long getAgentId() {
        return agentId;
    }

    /**
     * 设置所属 Agent 主键。
     *
     * @param agentId Agent 主键
     */
    public void setAgentId(Long agentId) {
        this.agentId = agentId;
    }

    /**
     * 返回工作流来源。
     *
     * @return 工作流来源
     */
    public String getWorkflowSource() {
        return workflowSource;
    }

    /**
     * 设置工作流来源。
     *
     * @param workflowSource 工作流来源
     */
    public void setWorkflowSource(String workflowSource) {
        this.workflowSource = workflowSource;
    }

    /**
     * 返回工作流或发布版本。
     *
     * @return 工作流或发布版本
     */
    public Long getWorkflowVersion() {
        return workflowVersion;
    }

    /**
     * 设置工作流或发布版本。
     *
     * @param workflowVersion 工作流或发布版本
     */
    public void setWorkflowVersion(Long workflowVersion) {
        this.workflowVersion = workflowVersion;
    }

    /**
     * 返回会话场景。
     *
     * @return DEBUG、PORTAL、PUBLIC 或 OPEN_API
     */
    public String getConversationScope() {
        return conversationScope;
    }

    /**
     * 设置会话场景。
     *
     * @param conversationScope 会话场景
     */
    public void setConversationScope(String conversationScope) {
        this.conversationScope = conversationScope;
    }

    /**
     * 返回调用方会话标识。
     *
     * @return 调用方会话标识
     */
    public String getSessionId() {
        return sessionId;
    }

    /**
     * 设置调用方会话标识。
     *
     * @param sessionId 调用方会话标识
     */
    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    /**
     * 返回门户会话所属管理员主键。
     *
     * @return 管理员主键，公开匿名会话为空
     */
    public Long getOwnerUserId() {
        return ownerUserId;
    }

    /**
     * 设置门户会话所属管理员主键。
     *
     * @param ownerUserId 管理员主键，公开匿名会话为空
     */
    public void setOwnerUserId(Long ownerUserId) {
        this.ownerUserId = ownerUserId;
    }

    /**
     * 返回会话标题。
     *
     * @return 会话标题
     */
    public String getTitle() {
        return title;
    }

    /**
     * 设置会话标题。
     *
     * @param title 会话标题
     */
    public void setTitle(String title) {
        this.title = title;
    }

    /**
     * 返回会话来源渠道主键。
     *
     * @return 渠道主键
     */
    public Long getChannelId() {
        return channelId;
    }

    /**
     * 设置会话来源渠道主键。
     *
     * @param channelId 渠道主键
     */
    public void setChannelId(Long channelId) {
        this.channelId = channelId;
    }

    /**
     * 返回会话访问主体类型。
     *
     * @return 访问主体类型
     */
    public String getSubjectType() {
        return subjectType;
    }

    /**
     * 设置会话访问主体类型。
     *
     * @param subjectType 访问主体类型
     */
    public void setSubjectType(String subjectType) {
        this.subjectType = subjectType;
    }

    /**
     * 返回创建时间。
     *
     * @return 创建时间
     */
    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    /**
     * 设置创建时间。
     *
     * @param createdAt 创建时间
     */
    public void setCreatedAt(OffsetDateTime createdAt) {
        this.createdAt = createdAt;
    }

    /**
     * 返回更新时间。
     *
     * @return 更新时间
     */
    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }

    /**
     * 设置更新时间。
     *
     * @param updatedAt 更新时间
     */
    public void setUpdatedAt(OffsetDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
