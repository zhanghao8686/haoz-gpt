package com.haozgpt.module.knowledge.service;

import com.haozgpt.module.system.api.ArchiveResourceContributor;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 显式归档 Knowledge 模块已经终止的文档处理任务。
 */
@Service
public class KnowledgeArchiveResourceContributor
        implements ArchiveResourceContributor {

    private static final String RESOURCE_TYPE = "KNOWLEDGE_JOB";

    private final JdbcClient jdbcClient;

    /**
     * 创建知识任务归档器。
     *
     * @param jdbcClient JDBC 客户端
     */
    public KnowledgeArchiveResourceContributor(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 返回知识模块固定注册的归档资源类型。
     *
     * @return 资源类型集合
     */
    @Override
    public Set<String> supportedResourceTypes() {
        return Set.of(RESOURCE_TYPE);
    }

    /**
     * 导出截止时间前已经终止的知识处理任务。
     *
     * @param selection 归档选择条件
     * @return 待归档负载
     */
    @Override
    public List<ArchivePayload> export(ArchiveSelection selection) {
        requireSupported(selection.resourceType());
        return jdbcClient.sql(
                        """
                        SELECT job.id::TEXT AS resource_id,
                               job.updated_at AS occurred_at,
                               TO_JSONB(job)::TEXT AS payload_json
                        FROM knowledge_job job
                        WHERE job.updated_at < :cutoff
                          AND job.status IN (
                              'SUCCEEDED', 'FAILED', 'CANCELLED'
                          )
                        ORDER BY job.updated_at, job.id
                        LIMIT :limit
                        """)
                .param(
                        "cutoff",
                        selection.cutoff().atOffset(ZoneOffset.UTC))
                .param("limit", selection.limit())
                .query((resultSet, rowNumber) -> new ArchivePayload(
                        RESOURCE_TYPE,
                        resultSet.getString("resource_id"),
                        60,
                        resultSet.getObject(
                                        "occurred_at",
                                        OffsetDateTime.class)
                                .toInstant(),
                        resultSet.getString("payload_json")))
                .list();
    }

    /**
     * 仅在任务内容未变化时删除热数据。
     *
     * @param resourceType 资源类型
     * @param resourceId 资源主键
     * @param payloadJson 已导出的规范 JSON
     * @return 清理结果
     */
    @Override
    @Transactional
    public PurgeResult purge(
            String resourceType,
            String resourceId,
            String payloadJson) {
        requireSupported(resourceType);
        Optional<String> current = currentPayload(resourceId);
        if (current.isEmpty()) {
            return PurgeResult.ALREADY_ABSENT;
        }
        if (!current.orElseThrow().equals(payloadJson)) {
            return PurgeResult.CONFLICT;
        }
        int deleted = jdbcClient.sql(
                        """
                        DELETE FROM knowledge_job
                        WHERE id = :id
                        """)
                .param("id", parseId(resourceId))
                .update();
        return deleted == 1
                ? PurgeResult.PURGED
                : PurgeResult.ALREADY_ABSENT;
    }

    /**
     * 恢复不存在的知识任务，相同内容视为幂等成功。
     *
     * @param resourceType 资源类型
     * @param resourceId 资源主键
     * @param payloadJson 已校验的归档 JSON
     * @return 恢复结果
     */
    @Override
    @Transactional
    public RestoreResult restore(
            String resourceType,
            String resourceId,
            String payloadJson) {
        requireSupported(resourceType);
        validatePayloadId(resourceId, payloadJson);
        Optional<String> current = currentPayload(resourceId);
        if (current.isPresent()) {
            return current.orElseThrow().equals(payloadJson)
                    ? RestoreResult.IDEMPOTENT
                    : RestoreResult.CONFLICT;
        }
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_job
                        OVERRIDING SYSTEM VALUE
                        SELECT (
                            JSONB_POPULATE_RECORD(
                                NULL::knowledge_job,
                                CAST(:payloadJson AS JSONB)
                            )
                        ).*
                        """)
                .param("payloadJson", payloadJson)
                .update();
        return RestoreResult.RESTORED;
    }

    /**
     * 锁定并读取知识任务的规范 JSON。
     *
     * @param resourceId 资源主键
     * @return 当前负载
     */
    private Optional<String> currentPayload(String resourceId) {
        return jdbcClient.sql(
                        """
                        SELECT TO_JSONB(job)::TEXT
                        FROM knowledge_job job
                        WHERE job.id = :id
                        FOR UPDATE
                        """)
                .param("id", parseId(resourceId))
                .query(String.class)
                .optional();
    }

    /**
     * 校验资源类型由当前归档器显式支持。
     *
     * @param resourceType 资源类型
     */
    private void requireSupported(String resourceType) {
        if (!RESOURCE_TYPE.equals(resourceType)) {
            throw new IllegalArgumentException(
                    "不支持的 Knowledge 归档资源类型");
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

    /**
     * 校验归档清单主键与负载主键一致。
     *
     * @param resourceId 清单资源主键
     * @param payloadJson 归档负载
     */
    private void validatePayloadId(
            String resourceId,
            String payloadJson) {
        String payloadId = jdbcClient.sql(
                        """
                        SELECT CAST(:payloadJson AS JSONB) ->> 'id'
                        """)
                .param("payloadJson", payloadJson)
                .query(String.class)
                .single();
        if (!resourceId.equals(payloadId)) {
            throw new IllegalArgumentException("归档资源主键与负载不一致");
        }
    }
}
