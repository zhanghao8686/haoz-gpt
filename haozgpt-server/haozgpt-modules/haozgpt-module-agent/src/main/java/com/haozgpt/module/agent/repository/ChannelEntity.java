package com.haozgpt.module.agent.repository;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.haozgpt.mybatis.type.JsonbStringTypeHandler;
import java.time.OffsetDateTime;

/**
 * 渠道持久化实体，仅供 MyBatis-Plus 基础 CRUD 使用。
 */
@TableName(value = "agent_channel", autoResultMap = true)
public class ChannelEntity {

    @TableId(type = IdType.AUTO)
    Long id;

    String channelKey;

    String name;

    String channelType;

    Long agentId;

    String publicationMode;

    Long publicationId;

    String status;

    String accessPolicy;

    String welcomeMessage;

    String fallbackMessage;

    Integer rateLimitPerMinute;

    Integer dailyQuota;

    @TableField(typeHandler = JsonbStringTypeHandler.class)
    String ipAllowlist;

    @TableField(typeHandler = JsonbStringTypeHandler.class)
    String domainAllowlist;

    Integer configSchemaVersion;

    @TableField(typeHandler = JsonbStringTypeHandler.class)
    String configJson;

    String encryptedSecret;

    String selfCheckStatus;

    OffsetDateTime lastSelfCheckedAt;

    String errorSummary;

    @TableField(fill = FieldFill.INSERT)
    OffsetDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    OffsetDateTime updatedAt;
}
