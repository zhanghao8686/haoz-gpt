package com.haozgpt.module.agent.repository.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.haozgpt.mybatis.type.JsonbStringTypeHandler;
import java.time.OffsetDateTime;

@TableName(value = "agent_message", autoResultMap = true)
public class AgentMessageEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long conversationId;

    private String role;

    private String content;

    private Long runId;

    @TableField(typeHandler = JsonbStringTypeHandler.class)
    private String citations;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    /**
     * 返回消息主键。
     *
     * @return 消息主键
     */
    public Long getId() {
        return id;
    }

    /**
     * 设置消息主键。
     *
     * @param id 消息主键
     */
    public void setId(Long id) {
        this.id = id;
    }

    /**
     * 返回所属会话主键。
     *
     * @return 会话主键
     */
    public Long getConversationId() {
        return conversationId;
    }

    /**
     * 设置所属会话主键。
     *
     * @param conversationId 会话主键
     */
    public void setConversationId(Long conversationId) {
        this.conversationId = conversationId;
    }

    /**
     * 返回消息角色。
     *
     * @return 消息角色
     */
    public String getRole() {
        return role;
    }

    /**
     * 设置消息角色。
     *
     * @param role 消息角色
     */
    public void setRole(String role) {
        this.role = role;
    }

    /**
     * 返回消息正文。
     *
     * @return 消息正文
     */
    public String getContent() {
        return content;
    }

    /**
     * 设置消息正文。
     *
     * @param content 消息正文
     */
    public void setContent(String content) {
        this.content = content;
    }

    /**
     * 返回关联运行主键。
     *
     * @return 运行主键
     */
    public Long getRunId() {
        return runId;
    }

    /**
     * 设置关联运行主键。
     *
     * @param runId 运行主键
     */
    public void setRunId(Long runId) {
        this.runId = runId;
    }

    /**
     * 返回引用 JSON。
     *
     * @return 引用 JSON
     */
    public String getCitations() {
        return citations;
    }

    /**
     * 设置引用 JSON。
     *
     * @param citations 引用 JSON
     */
    public void setCitations(String citations) {
        this.citations = citations;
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
}
