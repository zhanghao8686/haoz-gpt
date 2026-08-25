package com.haozgpt.module.agent.repository;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;

/**
 * 消息反馈持久化实体，仅供 MyBatis-Plus 基础 CRUD 使用。
 */
@TableName("agent_message_feedback")
public class FeedbackEntity {

    @TableId(type = IdType.AUTO)
    Long id;

    Long messageId;

    Long conversationId;

    Long agentId;

    Long channelId;

    String subjectKeyHash;

    String feedbackType;

    String category;

    String content;

    String handlingStatus;

    String handlingNote;

    String optimizationStatus;

    String optimizationNote;

    Long handledByUserId;

    OffsetDateTime handledAt;

    @TableField(fill = FieldFill.INSERT)
    OffsetDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    OffsetDateTime updatedAt;
}
