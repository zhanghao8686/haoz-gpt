package com.haozgpt.module.system.service;

import com.haozgpt.module.system.api.ArchiveReferenceGuardApi;
import com.haozgpt.storage.core.port.ObjectStorage;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 检查热存储和已校验冷存储中的跨资源引用。
 */
@Service
public class SystemArchiveReferenceGuard
        implements ArchiveReferenceGuardApi {

    private final JdbcClient jdbcClient;
    private final ObjectStorage objectStorage;
    private final ObjectMapper objectMapper;

    /**
     * 创建归档跨模块引用守卫。
     *
     * @param jdbcClient JDBC 客户端
     * @param objectStorage 对象存储
     * @param objectMapper JSON 编解码器
     */
    public SystemArchiveReferenceGuard(
            JdbcClient jdbcClient,
            ObjectStorage objectStorage,
            ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectStorage = objectStorage;
        this.objectMapper = objectMapper;
    }

    /**
     * 检查指定父资源是否仍被热数据或已校验归档对象引用。
     *
     * @param resourceType 资源类型
     * @param resourceId 资源主键
     * @return 是否存在 System 引用
     */
    @Override
    public boolean hasExternalReferences(
            String resourceType,
            String resourceId) {
        long id = parseId(resourceId);
        return switch (resourceType) {
            case "AGENT_RUN" -> hasOpenApiRunReference(id)
                    || hasArchivedReference(resourceType, resourceId);
            case "AGENT_CONVERSATION", "WEBHOOK_SUBSCRIPTION" ->
                    hasArchivedReference(resourceType, resourceId);
            default -> throw new IllegalArgumentException(
                    "不支持的跨模块归档引用类型");
        };
    }

    /**
     * 检查开放访问日志热表是否引用 Agent 运行。
     *
     * @param runId 运行主键
     * @return 是否存在引用
     */
    private boolean hasOpenApiRunReference(long runId) {
        return jdbcClient.sql(
                        """
                        SELECT EXISTS (
                            SELECT 1
                            FROM sys_open_api_access_log
                            WHERE run_id = :runId
                        )
                        """)
                .param("runId", runId)
                .query(Boolean.class)
                .single();
    }

    /**
     * 扫描可能引用父资源的已校验归档对象。
     *
     * @param parentType 父资源类型
     * @param parentId 父资源主键
     * @return 是否存在引用
     */
    private boolean hasArchivedReference(
            String parentType,
            String parentId) {
        for (ArchivedReferenceObject archivedObject
                : findArchivedReferenceObjects(parentType)) {
            try {
                if (referencesParent(
                        archivedObject,
                        parentType,
                        parentId)) {
                    return true;
                }
            } catch (RuntimeException exception) {
                return true;
            }
        }
        return false;
    }

    /**
     * 查询可能包含指定父引用的已校验归档对象。
     *
     * @param parentType 父资源类型
     * @return 归档对象定位
     */
    private List<ArchivedReferenceObject> findArchivedReferenceObjects(
            String parentType) {
        String childCondition = switch (parentType) {
            case "AGENT_RUN" ->
                    "item.resource_type = 'OPEN_API_ACCESS_LOG'";
            case "AGENT_CONVERSATION" ->
                    """
                    item.resource_type IN (
                        'AGENT_MESSAGE',
                        'AGENT_RUN',
                        'AGENT_TOOL_CALL',
                        'OPEN_API_ACCESS_LOG'
                    )
                    """;
            case "WEBHOOK_SUBSCRIPTION" ->
                    "item.resource_type = 'WEBHOOK_DELIVERY'";
            default -> throw new IllegalArgumentException(
                    "不支持的跨模块归档引用类型");
        };
        return jdbcClient.sql(
                        """
                        SELECT item.resource_type,
                               item.resource_id,
                               item.archive_object_key,
                               item.payload_hash,
                               item.payload_size,
                               policy.archive_bucket
                        FROM sys_archive_item item
                        JOIN sys_archive_batch batch
                          ON batch.id = item.batch_id
                        JOIN sys_archive_policy policy
                          ON policy.id = batch.policy_id
                        WHERE %s
                          AND batch.status IN (
                              'VERIFIED', 'PURGING',
                              'SUCCEEDED', 'FAILED'
                          )
                          AND batch.verified_at IS NOT NULL
                          AND batch.manifest_bucket IS NOT NULL
                          AND batch.manifest_object_key IS NOT NULL
                          AND batch.manifest_hash IS NOT NULL
                        ORDER BY item.id
                        """.formatted(childCondition))
                .query((resultSet, rowNumber) ->
                        new ArchivedReferenceObject(
                                resultSet.getString("resource_type"),
                                resultSet.getString("resource_id"),
                                resultSet.getString("archive_bucket"),
                                resultSet.getString("archive_object_key"),
                                resultSet.getString("payload_hash"),
                                resultSet.getLong("payload_size")))
                .list();
    }

    /**
     * 校验并解析归档 Envelope 中的父资源标识。
     *
     * @param archivedObject 归档对象定位
     * @param parentType 父资源类型
     * @param parentId 父资源主键
     * @return 是否引用目标父资源
     */
    private boolean referencesParent(
            ArchivedReferenceObject archivedObject,
            String parentType,
            String parentId) {
        byte[] body;
        try (InputStream inputStream = objectStorage.open(
                archivedObject.bucket(),
                archivedObject.objectKey())) {
            body = inputStream.readAllBytes();
        } catch (IOException exception) {
            throw new IllegalStateException(
                    "读取归档引用对象失败",
                    exception);
        }
        if (body.length != archivedObject.payloadSize()
                || !archivedObject.payloadHash().equals(sha256(body))) {
            throw new IllegalStateException("归档引用对象校验失败");
        }
        try {
            JsonNode envelope = objectMapper.readTree(body);
            if (envelope.path("formatVersion").asInt() != 1
                    || !archivedObject.resourceType().equals(
                    envelope.path("resourceType").asText())
                    || !archivedObject.resourceId().equals(
                    envelope.path("resourceId").asText())) {
                throw new IllegalStateException("归档引用对象标识不一致");
            }
            JsonNode payload = objectMapper.readTree(
                    envelope.path("payloadJson").asText());
            String referencedId = referencedParentId(
                    archivedObject.resourceType(),
                    parentType,
                    payload);
            return parentId.equals(referencedId);
        } catch (JacksonException exception) {
            throw new IllegalStateException(
                    "归档引用对象格式无效",
                    exception);
        }
    }

    /**
     * 按父子资源类型读取父资源标识。
     *
     * @param childType 子资源类型
     * @param parentType 父资源类型
     * @param payload 子资源负载
     * @return 父资源标识
     */
    private String referencedParentId(
            String childType,
            String parentType,
            JsonNode payload) {
        JsonNode reference = switch (parentType) {
            case "AGENT_RUN" -> payload.path("run_id");
            case "AGENT_CONVERSATION" ->
                    "AGENT_RUN".equals(childType)
                            ? payload.path("run").path("conversation_id")
                            : payload.path("conversation_id");
            case "WEBHOOK_SUBSCRIPTION" ->
                    payload.path("subscription_id");
            default -> throw new IllegalArgumentException(
                    "不支持的跨模块归档引用类型");
        };
        return reference.isMissingNode() || reference.isNull()
                ? null
                : reference.asText();
    }

    /**
     * 计算对象 SHA-256 摘要。
     *
     * @param body 对象字节
     * @return 小写十六进制摘要
     */
    private String sha256(byte[] body) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(
                    "运行环境缺少 SHA-256",
                    exception);
        }
    }

    /**
     * 将资源标识转换为数据库主键。
     *
     * @param resourceId 资源标识
     * @return 数据库主键
     */
    private long parseId(String resourceId) {
        try {
            return Long.parseLong(resourceId);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("归档资源主键格式无效", exception);
        }
    }

    private record ArchivedReferenceObject(
            String resourceType,
            String resourceId,
            String bucket,
            String objectKey,
            String payloadHash,
            long payloadSize) {
    }
}
