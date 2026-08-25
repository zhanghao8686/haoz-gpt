package com.haozgpt.module.system.repository;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.haozgpt.mybatis.type.JsonbStringTypeHandler;
import java.time.OffsetDateTime;

/**
 * 平台 API Key 持久化实体，仅供 MyBatis-Plus 基础 CRUD 使用。
 */
@TableName(value = "sys_api_key", autoResultMap = true)
public class OpenApiKeyEntity {

    @TableId(type = IdType.AUTO)
    Long id;

    String name;

    String keyPrefix;

    String keyDigest;

    @TableField(
            typeHandler = JsonbStringTypeHandler.class,
            updateStrategy = FieldStrategy.ALWAYS)
    String scopes;

    @TableField(
            typeHandler = JsonbStringTypeHandler.class,
            updateStrategy = FieldStrategy.ALWAYS)
    String resourceScope;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    Integer rateLimitPerMinute;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    Integer dailyQuota;

    @TableField(
            typeHandler = JsonbStringTypeHandler.class,
            updateStrategy = FieldStrategy.ALWAYS)
    String ipAllowlist;

    String status;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    OffsetDateTime expiresAt;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    OffsetDateTime lastUsedAt;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    Long legacyAgentTokenId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    Long createdByUserId;

    @TableField(fill = FieldFill.INSERT)
    OffsetDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    OffsetDateTime updatedAt;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    OffsetDateTime revokedAt;
}
