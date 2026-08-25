package com.haozgpt.module.knowledge.repository;

import com.haozgpt.module.knowledge.document.DocumentChunk;
import com.haozgpt.module.knowledge.repository.KnowledgeJobRepository.KnowledgeJob;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class KnowledgeRepository {

    private final JdbcClient jdbcClient;

    /**
     * 创建知识库仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public KnowledgeRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 查询全部知识库。
     *
     * @return 知识库记录
     */
    public List<KnowledgeBaseRecord> findAllKnowledgeBases() {
        return jdbcClient.sql(
                        """
                        SELECT id, name, description, embedding_model_config_id,
                               status, active_index_version,
                               pending_embedding_model_config_id,
                               embedding_rebuild_status,
                               embedding_rebuild_error_summary
                        FROM knowledge_base
                        ORDER BY id
                        """)
                .query(this::mapKnowledgeBase)
                .list();
    }

    /**
     * 按主键查询知识库。
     *
     * @param knowledgeBaseId 知识库主键
     * @return 知识库记录
     */
    public Optional<KnowledgeBaseRecord> findKnowledgeBase(long knowledgeBaseId) {
        return jdbcClient.sql(
                        """
                        SELECT id, name, description, embedding_model_config_id,
                               status, active_index_version,
                               pending_embedding_model_config_id,
                               embedding_rebuild_status,
                               embedding_rebuild_error_summary
                        FROM knowledge_base
                        WHERE id = :knowledgeBaseId
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .query(this::mapKnowledgeBase)
                .optional();
    }

    /**
     * 查询当前仍有效的正式文档对象引用。
     *
     * @return 正式文档对象引用
     */
    public List<DocumentStorageReference> findStorageReferences() {
        return jdbcClient.sql(
                        """
                        SELECT id, storage_type, bucket, object_key, content_size
                        FROM knowledge_document
                        WHERE processing_status <> 'DELETED'
                          AND storage_type = 'MINIO'
                          AND BTRIM(bucket) <> ''
                          AND BTRIM(object_key) <> ''
                        ORDER BY id
                        """)
                .query((resultSet, rowNumber) -> new DocumentStorageReference(
                        resultSet.getLong("id"),
                        resultSet.getString("storage_type"),
                        resultSet.getString("bucket"),
                        resultSet.getString("object_key"),
                        resultSet.getObject("content_size", Long.class)))
                .list();
    }

    /**
     * 查询给定主键中仍处于可用状态的知识库。
     *
     * @param knowledgeBaseIds 待检查知识库主键
     * @return 可用知识库主键
     */
    public Set<Long> findAvailableKnowledgeBaseIds(Set<Long> knowledgeBaseIds) {
        if (knowledgeBaseIds.isEmpty()) {
            return Set.of();
        }
        return jdbcClient.sql(
                        """
                        SELECT id
                        FROM knowledge_base
                        WHERE id IN (:knowledgeBaseIds)
                          AND status = 'ACTIVE'
                        """)
                .param("knowledgeBaseIds", knowledgeBaseIds)
                .query(Long.class)
                .list()
                .stream()
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 创建知识库。
     *
     * @param name 知识库名称
     * @param description 知识库说明
     * @param embeddingModelConfigId 嵌入模型配置主键
     * @return 新知识库主键
     */
    public long createKnowledgeBase(
            String name,
            String description,
            long embeddingModelConfigId) {
        return jdbcClient.sql(
                        """
                        INSERT INTO knowledge_base (
                            name, description, embedding_model_config_id
                        )
                        VALUES (:name, :description, :embeddingModelConfigId)
                        RETURNING id
                        """)
                .param("name", name)
                .param("description", description)
                .param("embeddingModelConfigId", embeddingModelConfigId)
                .query(Long.class)
                .single();
    }

    /**
     * 更新知识库基本信息，不在本任务切换嵌入模型和索引版本。
     *
     * @param knowledgeBaseId 知识库主键
     * @param name 知识库名称
     * @param description 知识库说明
     * @param status 知识库状态
     */
    public void updateKnowledgeBase(
            long knowledgeBaseId,
            String name,
            String description,
            String status) {
        jdbcClient.sql(
                        """
                        UPDATE knowledge_base
                        SET name = :name,
                            description = :description,
                            status = :status,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :knowledgeBaseId
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("name", name)
                .param("description", description)
                .param("status", status)
                .update();
    }

    /**
     * 在没有活动索引时直接切换知识库嵌入模型。
     *
     * @param knowledgeBaseId 知识库主键
     * @param embeddingModelConfigId 目标嵌入模型配置主键
     */
    public void switchEmbeddingModelImmediately(
            long knowledgeBaseId,
            long embeddingModelConfigId) {
        jdbcClient.sql(
                        """
                        UPDATE knowledge_base
                        SET embedding_model_config_id = :embeddingModelConfigId,
                            pending_embedding_model_config_id = NULL,
                            embedding_rebuild_status = 'IDLE',
                            embedding_rebuild_error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :knowledgeBaseId
                          AND active_index_version IS NULL
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("embeddingModelConfigId", embeddingModelConfigId)
                .update();
    }

    /**
     * 标记待切换模型并创建一条使用现有任务租约的索引重建任务。
     *
     * @param knowledgeBaseId 知识库主键
     * @param targetModelConfigId 目标嵌入模型配置主键
     * @param indexVersion 新索引版本
     * @return 是否创建成功
     */
    @Transactional
    public boolean createEmbeddingRebuildJob(
            long knowledgeBaseId,
            long targetModelConfigId,
            long indexVersion) {
        int updated = jdbcClient.sql(
                        """
                        UPDATE knowledge_base
                        SET pending_embedding_model_config_id = :targetModelConfigId,
                            embedding_rebuild_status = 'PENDING',
                            embedding_rebuild_error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :knowledgeBaseId
                          AND active_index_version IS NOT NULL
                          AND embedding_rebuild_status IN ('IDLE', 'FAILED')
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("targetModelConfigId", targetModelConfigId)
                .update();
        if (updated != 1) {
            return false;
        }
        int inserted = jdbcClient.sql(
                        """
                        INSERT INTO knowledge_job (
                            document_id, job_type, status, stage, index_version,
                            target_embedding_model_config_id
                        )
                        SELECT document.id, 'REBUILD_INDEX', 'PENDING', 'INDEXING',
                               :indexVersion, :targetModelConfigId
                        FROM knowledge_document document
                        WHERE document.knowledge_base_id = :knowledgeBaseId
                          AND document.active_index_version IS NOT NULL
                        ORDER BY document.id
                        LIMIT 1
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("targetModelConfigId", targetModelConfigId)
                .param("indexVersion", indexVersion)
                .update();
        if (inserted != 1) {
            throw new IllegalStateException("知识库没有可用于重建的活动文档");
        }
        return true;
    }

    /**
     * 将待领取的模型重建状态更新为运行中。
     *
     * @param knowledgeBaseId 知识库主键
     * @param targetModelConfigId 目标嵌入模型配置主键
     */
    public void markEmbeddingRebuildRunning(
            long knowledgeBaseId,
            long targetModelConfigId) {
        markEmbeddingRebuildRunningUnchecked(
                knowledgeBaseId,
                targetModelConfigId);
    }

    /**
     * 校验任务领取权后将模型重建状态更新为运行中。
     *
     * @param job 当前任务租约
     * @param knowledgeBaseId 知识库主键
     * @param targetModelConfigId 目标嵌入模型配置主键
     */
    @Transactional
    public void markEmbeddingRebuildRunning(
            KnowledgeJob job,
            long knowledgeBaseId,
            long targetModelConfigId) {
        lockOwnedJob(job);
        markEmbeddingRebuildRunningUnchecked(
                knowledgeBaseId,
                targetModelConfigId);
    }

    /**
     * 将模型重建状态更新为运行中。
     *
     * @param knowledgeBaseId 知识库主键
     * @param targetModelConfigId 目标嵌入模型配置主键
     */
    private void markEmbeddingRebuildRunningUnchecked(
            long knowledgeBaseId,
            long targetModelConfigId) {
        int updated = jdbcClient.sql(
                        """
                        UPDATE knowledge_base
                        SET embedding_rebuild_status = 'RUNNING',
                            embedding_rebuild_error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :knowledgeBaseId
                          AND pending_embedding_model_config_id = :targetModelConfigId
                          AND embedding_rebuild_status IN ('PENDING', 'RUNNING')
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("targetModelConfigId", targetModelConfigId)
                .update();
        if (updated != 1) {
            throw new IllegalStateException("知识库嵌入模型重建状态已失效");
        }
    }

    /**
     * 记录模型重建失败，保留当前模型和活动索引。
     *
     * @param knowledgeBaseId 知识库主键
     * @param targetModelConfigId 目标嵌入模型配置主键
     * @param errorSummary 脱敏失败摘要
     */
    public void markEmbeddingRebuildFailed(
            long knowledgeBaseId,
            long targetModelConfigId,
            String errorSummary) {
        jdbcClient.sql(
                        """
                        UPDATE knowledge_base
                        SET embedding_rebuild_status = 'FAILED',
                            embedding_rebuild_error_summary = :errorSummary,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :knowledgeBaseId
                          AND pending_embedding_model_config_id = :targetModelConfigId
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("targetModelConfigId", targetModelConfigId)
                .param("errorSummary", errorSummary)
                .update();
    }

    /**
     * 查询知识库下的文档。
     *
     * @param knowledgeBaseId 知识库主键
     * @return 文档记录
     */
    public List<DocumentRecord> findDocuments(long knowledgeBaseId) {
        return jdbcClient.sql(
                        """
                        SELECT document.id, document.knowledge_base_id,
                               document.file_name, document.storage_type,
                               document.bucket, document.object_key,
                               document.content_type, document.content_size,
                               document.content_hash, document.processing_status,
                               document.failed_stage, document.error_summary,
                               document.active_index_version,
                               document.processing_mode,
                               document.chunk_strategy,
                               document.qa_pair_count,
                               document.updated_at,
                               document.parser_type,
                               document.parser_service_config_id,
                               COALESCE(
                                   import_batch.parser_fallback_policy,
                                   'FAIL'
                               ) AS parser_fallback_policy,
                               document.parser_config_snapshot::text,
                               document.parser_fallback_applied,
                               COALESCE((
                                   SELECT job.attempt_count
                                   FROM knowledge_job job
                                   WHERE job.document_id = document.id
                                     AND job.job_type = CASE
                                         WHEN document.processing_status IN (
                                             'DELETING', 'DELETE_FAILED'
                                         )
                                         THEN 'DELETE_DOCUMENT'
                                         ELSE 'PROCESS_DOCUMENT'
                                     END
                                   ORDER BY job.id DESC
                                   LIMIT 1
                               ), 0) AS attempt_count,
                               (
                                   SELECT COUNT(*)
                                   FROM knowledge_chunk chunk
                                   WHERE chunk.document_id = document.id
                                     AND chunk.index_version =
                                         document.active_index_version
                               ) AS chunk_count
                        FROM knowledge_document document
                        LEFT JOIN knowledge_import_batch import_batch
                          ON import_batch.id = document.import_batch_id
                        WHERE document.knowledge_base_id = :knowledgeBaseId
                          AND document.processing_status <> 'DELETED'
                        ORDER BY document.id DESC
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .query(this::mapDocument)
                .list();
    }

    /**
     * 创建上传中的文档记录，临时对象键会在主键生成后替换。
     *
     * @param knowledgeBaseId 知识库主键
     * @param fileName 原始文件名
     * @param contentType 内容类型
     * @param contentSize 内容字节数
     * @param temporaryObjectKey 临时唯一对象键
     * @return 文档主键
     */
    public long createUploadingDocument(
            long knowledgeBaseId,
            String fileName,
            String contentType,
            long contentSize,
            String temporaryObjectKey) {
        return jdbcClient.sql(
                        """
                        INSERT INTO knowledge_document (
                            knowledge_base_id, file_name, storage_type, bucket,
                            object_key, content_type, content_size, processing_status
                        )
                        VALUES (
                            :knowledgeBaseId, :fileName, 'MINIO', 'pending',
                            :objectKey, :contentType, :contentSize, 'UPLOADING'
                        )
                        RETURNING id
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("fileName", fileName)
                .param("objectKey", temporaryObjectKey)
                .param("contentType", contentType)
                .param("contentSize", contentSize)
                .query(Long.class)
                .single();
    }

    /**
     * 将服务端生成的正式对象键登记到上传中记录。
     *
     * @param documentId 文档主键
     * @param objectKey 正式对象键
     */
    public void assignObjectKey(long documentId, String objectKey) {
        jdbcClient.sql(
                        """
                        UPDATE knowledge_document
                        SET object_key = :objectKey,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :documentId
                        """)
                .param("documentId", documentId)
                .param("objectKey", objectKey)
                .update();
    }

    /**
     * 登记对象元数据并将文档置为待处理。
     *
     * @param documentId 文档主键
     * @param storageType 存储类型
     * @param bucket 存储桶
     * @param objectKey 对象键
     * @param contentType 内容类型
     * @param contentSize 内容字节数
     * @param contentHash 内容哈希
     */
    public void completeUpload(
            long documentId,
            String storageType,
            String bucket,
            String objectKey,
            String contentType,
            long contentSize,
            String contentHash) {
        jdbcClient.sql(
                        """
                        UPDATE knowledge_document
                        SET storage_type = :storageType,
                            bucket = :bucket,
                            object_key = :objectKey,
                            content_type = :contentType,
                            content_size = :contentSize,
                            content_hash = :contentHash,
                            processing_status = 'PENDING',
                            failed_stage = NULL,
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :documentId
                        """)
                .param("documentId", documentId)
                .param("storageType", storageType)
                .param("bucket", bucket)
                .param("objectKey", objectKey)
                .param("contentType", contentType)
                .param("contentSize", contentSize)
                .param("contentHash", contentHash)
                .update();
    }

    /**
     * 计算知识库下一个索引版本。
     *
     * @param knowledgeBaseId 知识库主键
     * @return 下一个索引版本
     */
    public long nextIndexVersion(long knowledgeBaseId) {
        return jdbcClient.sql(
                        """
                        SELECT COALESCE(MAX(job.index_version), 0) + 1
                        FROM knowledge_job job
                        JOIN knowledge_document document ON document.id = job.document_id
                        WHERE document.knowledge_base_id = :knowledgeBaseId
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .query(Long.class)
                .single();
    }

    /**
     * 创建文档处理任务。
     *
     * @param documentId 文档主键
     * @param indexVersion 索引版本
     */
    public void createProcessingJob(long documentId, long indexVersion) {
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_job (
                            document_id, job_type, status, stage, index_version
                        )
                        VALUES (
                            :documentId, 'PROCESS_DOCUMENT', 'PENDING', 'PARSING', :indexVersion
                        )
                        """)
                .param("documentId", documentId)
                .param("indexVersion", indexVersion)
                .update();
    }

    /**
     * 原子标记文档删除中并创建一条异步清理任务。
     *
     * @param documentId 文档主键
     * @return 是否成功进入删除状态
     */
    @Transactional
    public boolean queueDocumentDeletion(long documentId) {
        int updated = jdbcClient.sql(
                        """
                        UPDATE knowledge_document
                        SET processing_status = 'DELETING',
                            failed_stage = NULL,
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :documentId
                          AND processing_status IN ('AVAILABLE', 'FAILED')
                        """)
                .param("documentId", documentId)
                .update();
        if (updated != 1) {
            return false;
        }
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_job (
                            document_id, job_type, status, stage, index_version
                        )
                        SELECT id, 'DELETE_DOCUMENT', 'PENDING',
                               'CLEANING_VECTOR', COALESCE(active_index_version, 0)
                        FROM knowledge_document
                        WHERE id = :documentId
                        """)
                .param("documentId", documentId)
                .update();
        return true;
    }

    /**
     * 查询文档记录。
     *
     * @param documentId 文档主键
     * @return 文档记录，不存在时抛出异常
     */
    public DocumentRecord findDocument(long documentId) {
        return jdbcClient.sql(
                        """
                        SELECT document.id, document.knowledge_base_id,
                               document.file_name, document.storage_type,
                               document.bucket, document.object_key,
                               document.content_type, document.content_size,
                               document.content_hash, document.processing_status,
                               document.failed_stage, document.error_summary,
                               document.active_index_version,
                               document.processing_mode,
                               document.chunk_strategy,
                               document.qa_pair_count,
                               document.updated_at,
                               document.parser_type,
                               document.parser_service_config_id,
                               COALESCE(
                                   import_batch.parser_fallback_policy,
                                   'FAIL'
                               ) AS parser_fallback_policy,
                               document.parser_config_snapshot::text,
                               document.parser_fallback_applied,
                               COALESCE((
                                   SELECT job.attempt_count
                                   FROM knowledge_job job
                                   WHERE job.document_id = document.id
                                     AND job.job_type = CASE
                                         WHEN document.processing_status IN (
                                             'DELETING', 'DELETE_FAILED'
                                         )
                                         THEN 'DELETE_DOCUMENT'
                                         ELSE 'PROCESS_DOCUMENT'
                                     END
                                   ORDER BY job.id DESC
                                   LIMIT 1
                               ), 0) AS attempt_count,
                               (
                                   SELECT COUNT(*)
                                   FROM knowledge_chunk chunk
                                   WHERE chunk.document_id = document.id
                                     AND chunk.index_version =
                                         document.active_index_version
                               ) AS chunk_count
                        FROM knowledge_document document
                        LEFT JOIN knowledge_import_batch import_batch
                          ON import_batch.id = document.import_batch_id
                        WHERE document.id = :documentId
                        """)
                .param("documentId", documentId)
                .query(this::mapDocument)
                .optional()
                .orElseThrow(() -> new IllegalArgumentException("知识文档不存在"));
    }

    /**
     * 查询开放 API 使用的一条知识处理任务。
     *
     * @param jobId 任务主键
     * @return 任务记录
     */
    public Optional<OpenKnowledgeJobRecord> findOpenKnowledgeJob(long jobId) {
        return jdbcClient.sql(
                        """
                        SELECT job.id,
                               document.knowledge_base_id,
                               job.document_id,
                               job.job_type,
                               job.status,
                               job.stage,
                               job.attempt_count,
                               job.error_summary,
                               job.updated_at
                        FROM knowledge_job job
                        JOIN knowledge_document document
                          ON document.id = job.document_id
                        WHERE job.id = :jobId
                        """)
                .param("jobId", jobId)
                .query((resultSet, rowNumber) -> new OpenKnowledgeJobRecord(
                        resultSet.getLong("id"),
                        resultSet.getLong("knowledge_base_id"),
                        resultSet.getLong("document_id"),
                        resultSet.getString("job_type"),
                        resultSet.getString("status"),
                        resultSet.getString("stage"),
                        resultSet.getInt("attempt_count"),
                        resultSet.getString("error_summary"),
                        resultSet.getObject("updated_at", OffsetDateTime.class)
                                .toInstant()))
                .optional();
    }

    /**
     * 查询文档当前活动版本的分片。
     *
     * @param documentId 文档主键
     * @return 活动分片
     */
    public List<ActiveChunkRecord> findActiveChunks(long documentId) {
        return jdbcClient.sql(
                        """
                        SELECT chunk.id,
                               chunk.document_id,
                               chunk.index_version,
                               chunk.position,
                               chunk.heading_path,
                               chunk.page_number,
                               chunk.content,
                               chunk.token_count
                        FROM knowledge_chunk chunk
                        JOIN knowledge_document document
                          ON document.id = chunk.document_id
                         AND document.active_index_version = chunk.index_version
                        WHERE chunk.document_id = :documentId
                        ORDER BY chunk.position, chunk.id
                        """)
                .param("documentId", documentId)
                .query((resultSet, rowNumber) -> new ActiveChunkRecord(
                        resultSet.getLong("id"),
                        resultSet.getLong("document_id"),
                        resultSet.getLong("index_version"),
                        resultSet.getInt("position"),
                        resultSet.getString("heading_path"),
                        resultSet.getObject("page_number", Integer.class),
                        resultSet.getString("content"),
                        resultSet.getInt("token_count")))
                .list();
    }

    /**
     * 查询文档活动版本的向量记录主键。
     *
     * @param documentId 文档主键
     * @return 向量记录主键
     */
    public List<Long> findActiveDocumentVectorRecordIds(long documentId) {
        return jdbcClient.sql(
                        """
                        SELECT chunk_index.id
                        FROM knowledge_chunk_index chunk_index
                        JOIN knowledge_chunk chunk
                          ON chunk.id = chunk_index.chunk_id
                        JOIN knowledge_document document
                          ON document.id = chunk.document_id
                         AND document.active_index_version = chunk.index_version
                        WHERE document.id = :documentId
                        ORDER BY chunk_index.id
                        """)
                .param("documentId", documentId)
                .query(Long.class)
                .list();
    }

    /**
     * 查询文档活动版本需要写入向量存储的索引文本。
     *
     * @param documentId 文档主键
     * @return 索引输入
     */
    public List<ActiveChunkIndexInput> findActiveChunkIndexInputs(long documentId) {
        return jdbcClient.sql(
                        """
                        SELECT chunk_index.id,
                               chunk_index.index_text,
                               chunk_index.embedding_model_config_id,
                               chunk_index.index_version
                        FROM knowledge_chunk_index chunk_index
                        JOIN knowledge_chunk chunk
                          ON chunk.id = chunk_index.chunk_id
                        JOIN knowledge_document document
                          ON document.id = chunk.document_id
                         AND document.active_index_version = chunk.index_version
                        WHERE document.id = :documentId
                        ORDER BY chunk_index.id
                        """)
                .param("documentId", documentId)
                .query((resultSet, rowNumber) -> new ActiveChunkIndexInput(
                        resultSet.getLong("id"),
                        resultSet.getString("index_text"),
                        resultSet.getLong("embedding_model_config_id"),
                        resultSet.getLong("index_version")))
                .list();
    }

    /**
     * 删除文档当前活动版本的全部分片和检索索引。
     *
     * @param documentId 文档主键
     */
    public void deleteActiveChunks(long documentId) {
        jdbcClient.sql(
                        """
                        DELETE FROM knowledge_chunk chunk
                        USING knowledge_document document
                        WHERE chunk.document_id = document.id
                          AND chunk.index_version = document.active_index_version
                          AND document.id = :documentId
                        """)
                .param("documentId", documentId)
                .update();
    }

    /**
     * 更新文档处理状态。
     *
     * @param documentId 文档主键
     * @param status 处理状态
     */
    public void updateDocumentStatus(long documentId, String status) {
        updateDocumentStatusUnchecked(documentId, status);
    }

    /**
     * 校验任务领取权后更新文档处理状态。
     *
     * @param job 当前任务租约
     * @param documentId 文档主键
     * @param status 处理状态
     */
    @Transactional
    public void updateDocumentStatus(
            KnowledgeJob job,
            long documentId,
            String status) {
        lockOwnedJob(job);
        updateDocumentStatusUnchecked(documentId, status);
    }

    /**
     * 校验任务领取权后记录 MinerU 已回退本地解析。
     *
     * @param job 当前任务租约
     * @param documentId 文档主键
     */
    @Transactional
    public void markParserFallbackApplied(
            KnowledgeJob job,
            long documentId) {
        lockOwnedJob(job);
        int updated = jdbcClient.sql(
                        """
                        UPDATE knowledge_document
                        SET parser_fallback_applied = TRUE,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :documentId
                          AND id = :jobDocumentId
                          AND parser_type = 'MINERU'
                        """)
                .param("documentId", documentId)
                .param("jobDocumentId", job.documentId())
                .update();
        if (updated != 1) {
            throw new IllegalStateException("文档解析器回退状态已失效");
        }
    }

    /**
     * 校验任务领取权后更新删除任务阶段。
     *
     * @param job 当前删除任务租约
     * @param stage 删除阶段
     */
    @Transactional
    public void updateDeletionStage(KnowledgeJob job, String stage) {
        lockOwnedJob(job);
        int updated = jdbcClient.sql(
                        """
                        UPDATE knowledge_job
                        SET stage = :stage,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :jobId
                          AND job_type = 'DELETE_DOCUMENT'
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND attempt_count = :attemptCount
                        """)
                .param("jobId", job.id())
                .param("workerId", job.workerId())
                .param("attemptCount", job.attemptCount())
                .param("stage", stage)
                .update();
        if (updated != 1) {
            throw new CancellationException("知识任务租约已失效");
        }
    }

    /**
     * 查询一份文档跨版本生成的全部向量记录主键。
     *
     * @param documentId 文档主键
     * @return 向量记录主键
     */
    public List<Long> findDocumentVectorRecordIds(long documentId) {
        return jdbcClient.sql(
                        """
                        SELECT chunk_index.id
                        FROM knowledge_chunk_index chunk_index
                        JOIN knowledge_chunk chunk ON chunk.id = chunk_index.chunk_id
                        WHERE chunk.document_id = :documentId
                        ORDER BY chunk_index.id
                        """)
                .param("documentId", documentId)
                .query(Long.class)
                .list();
    }

    /**
     * 校验任务领取权后删除分片并保留最小文档墓碑。
     *
     * @param job 当前删除任务租约
     * @param documentId 文档主键
     */
    @Transactional
    public void completeDocumentDeletion(KnowledgeJob job, long documentId) {
        lockOwnedJob(job);
        jdbcClient.sql(
                        """
                        DELETE FROM knowledge_chunk
                        WHERE document_id = :documentId
                        """)
                .param("documentId", documentId)
                .update();
        int updated = jdbcClient.sql(
                        """
                        UPDATE knowledge_document
                        SET processing_status = 'DELETED',
                            active_index_version = NULL,
                            failed_stage = NULL,
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :documentId
                          AND processing_status IN ('DELETING', 'DELETE_FAILED')
                        """)
                .param("documentId", documentId)
                .update();
        if (updated != 1) {
            throw new CancellationException("知识文档删除状态已失效");
        }
        completeOwnedJob(job);
    }

    /**
     * 更新文档处理状态。
     *
     * @param documentId 文档主键
     * @param status 处理状态
     */
    private void updateDocumentStatusUnchecked(long documentId, String status) {
        jdbcClient.sql(
                        """
                        UPDATE knowledge_document
                        SET processing_status = :status,
                            failed_stage = NULL,
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :documentId
                        """)
                .param("documentId", documentId)
                .param("status", status)
                .update();
    }

    /**
     * 原子替换文档指定版本的分片和多索引记录。
     *
     * @param documentId 文档主键
     * @param indexVersion 索引版本
     * @param chunks 分片列表
     */
    @Transactional
    public void replaceChunks(
            long documentId,
            long indexVersion,
            List<DocumentChunk> chunks) {
        replaceChunksUnchecked(documentId, indexVersion, chunks);
    }

    /**
     * 校验任务领取权后幂等替换文档分片和多索引记录。
     *
     * @param job 当前任务租约
     * @param documentId 文档主键
     * @param indexVersion 索引版本
     * @param chunks 分片列表
     */
    @Transactional
    public void replaceChunks(
            KnowledgeJob job,
            long documentId,
            long indexVersion,
            List<DocumentChunk> chunks) {
        lockOwnedJob(job);
        replaceChunksUnchecked(documentId, indexVersion, chunks);
    }

    /**
     * 幂等替换文档分片，保留相同位置的分片和检索索引主键。
     *
     * @param documentId 文档主键
     * @param indexVersion 索引版本
     * @param chunks 分片列表
     */
    private void replaceChunksUnchecked(
            long documentId,
            long indexVersion,
            List<DocumentChunk> chunks) {
        long embeddingModelConfigId = jdbcClient.sql(
                        """
                        SELECT base.embedding_model_config_id
                        FROM knowledge_document document
                        JOIN knowledge_base base ON base.id = document.knowledge_base_id
                        WHERE document.id = :documentId
                        """)
                .param("documentId", documentId)
                .query(Long.class)
                .single();

        for (DocumentChunk chunk : chunks) {
            long chunkId = jdbcClient.sql(
                            """
                            INSERT INTO knowledge_chunk (
                                document_id, index_version, heading_path, page_number,
                                content, position, token_count, content_hash
                            )
                            VALUES (
                                :documentId, :indexVersion, :headingPath, :pageNumber,
                                :content, :position, :tokenCount, :contentHash
                            )
                            ON CONFLICT (document_id, index_version, position)
                            DO UPDATE SET
                                heading_path = EXCLUDED.heading_path,
                                page_number = EXCLUDED.page_number,
                                content = EXCLUDED.content,
                                token_count = EXCLUDED.token_count,
                                content_hash = EXCLUDED.content_hash
                            RETURNING id
                            """)
                    .param("documentId", documentId)
                    .param("indexVersion", indexVersion)
                    .param("headingPath", blankToNull(chunk.headingPath()))
                    .param("pageNumber", chunk.pageNumber())
                    .param("content", chunk.content())
                    .param("position", chunk.position())
                    .param("tokenCount", chunk.tokenCount())
                    .param("contentHash", chunk.contentHash())
                    .query(Long.class)
                    .single();
            createChunkIndex(
                    chunkId,
                    "CONTENT",
                        chunk.content(),
                        embeddingModelConfigId,
                        indexVersion);
            if (chunk.headingPath() != null && !chunk.headingPath().isBlank()) {
                createChunkIndex(
                        chunkId,
                        "TITLE",
                        chunk.headingPath(),
                        embeddingModelConfigId,
                        indexVersion);
            } else {
                deleteChunkIndex(chunkId, "TITLE");
            }
        }
        jdbcClient.sql(
                        """
                        DELETE FROM knowledge_chunk
                        WHERE document_id = :documentId
                          AND index_version = :indexVersion
                          AND position >= :chunkCount
                        """)
                .param("documentId", documentId)
                .param("indexVersion", indexVersion)
                .param("chunkCount", chunks.size())
                .update();
    }

    /**
     * 将当前领取的任务标记为成功完成。
     *
     * @param job 已领取任务
     * @return 是否由当前领取者完成
     */
    public boolean completeJob(KnowledgeJob job) {
        return jdbcClient.sql(
                        """
                        UPDATE knowledge_job
                        SET status = 'SUCCEEDED',
                            stage = 'COMPLETED',
                            lease_until = NULL,
                            heartbeat_at = CURRENT_TIMESTAMP,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :jobId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND attempt_count = :attemptCount
                          AND lease_until >= CURRENT_TIMESTAMP
                        """)
                .param("jobId", job.id())
                .param("workerId", job.workerId())
                .param("attemptCount", job.attemptCount())
                .update() == 1;
    }

    /**
     * 记录文档失败阶段和脱敏摘要。
     *
     * @param documentId 文档主键
     * @param failedStage 失败阶段
     * @param errorSummary 脱敏错误摘要
     */
    public void markDocumentFailed(
            long documentId,
            String failedStage,
            String errorSummary) {
        jdbcClient.sql(
                        """
                        UPDATE knowledge_document
                        SET processing_status = 'FAILED',
                            failed_stage = :failedStage,
                            error_summary = :errorSummary,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :documentId
                        """)
                .param("documentId", documentId)
                .param("failedStage", failedStage)
                .param("errorSummary", errorSummary)
                .update();
    }

    /**
     * 记录任务失败阶段和脱敏摘要。
     *
     * @param job 已领取任务
     * @param failedStage 失败阶段
     * @param errorSummary 脱敏错误摘要
     * @return 是否由当前领取者记录失败
     */
    @Transactional
    public boolean failJob(
            KnowledgeJob job,
            String failedStage,
            String errorSummary) {
        int updated = jdbcClient.sql(
                        """
                        UPDATE knowledge_job
                        SET status = 'FAILED',
                            stage = :failedStage,
                            lease_until = NULL,
                            error_summary = :errorSummary,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :jobId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND attempt_count = :attemptCount
                          AND lease_until >= CURRENT_TIMESTAMP
                        """)
                .param("jobId", job.id())
                .param("workerId", job.workerId())
                .param("attemptCount", job.attemptCount())
                .param("failedStage", failedStage)
                .param("errorSummary", errorSummary)
                .update();
        if (updated != 1) {
            return false;
        }
        if (!"DELETE_DOCUMENT".equals(job.jobType())) {
            jdbcClient.sql(
                            """
                            UPDATE knowledge_index_version version
                            SET status = 'FAILED',
                                error_summary = :errorSummary
                            FROM knowledge_document document
                            WHERE document.id = :documentId
                              AND version.knowledge_base_id = document.knowledge_base_id
                              AND version.version = :indexVersion
                              AND version.status = 'BUILDING'
                            """)
                    .param("documentId", job.documentId())
                    .param("indexVersion", job.indexVersion())
                    .param("errorSummary", errorSummary)
                    .update();
        }
        if ("REBUILD_INDEX".equals(job.jobType())
                && job.targetEmbeddingModelConfigId() != null) {
            jdbcClient.sql(
                            """
                            UPDATE knowledge_base base
                            SET embedding_rebuild_status = 'FAILED',
                                embedding_rebuild_error_summary = :errorSummary,
                                updated_at = CURRENT_TIMESTAMP
                            FROM knowledge_document document
                            WHERE document.id = :documentId
                              AND base.id = document.knowledge_base_id
                              AND base.pending_embedding_model_config_id =
                                  :targetEmbeddingModelConfigId
                            """)
                    .param("documentId", job.documentId())
                    .param(
                            "targetEmbeddingModelConfigId",
                            job.targetEmbeddingModelConfigId())
                    .param("errorSummary", errorSummary)
                    .update();
        } else if ("DELETE_DOCUMENT".equals(job.jobType())) {
            markDocumentDeleteFailed(
                    job.documentId(),
                    failedStage,
                    errorSummary);
        } else {
            markDocumentFailed(
                    job.documentId(),
                    failedStage,
                    errorSummary);
        }
        return true;
    }

    /**
     * 将文档最近一次且未达上限的失败任务重新置为待处理。
     *
     * @param documentId 文档主键
     * @return 更新记录数
     */
    public int retryLatestJob(long documentId) {
        return jdbcClient.sql(
                        """
                        UPDATE knowledge_job
                        SET status = 'PENDING',
                            available_at = CURRENT_TIMESTAMP,
                            claimed_at = NULL,
                            lease_until = NULL,
                            heartbeat_at = NULL,
                            worker_id = NULL,
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = (
                            SELECT id
                            FROM knowledge_job
                            WHERE document_id = :documentId
                              AND job_type = 'PROCESS_DOCUMENT'
                              AND status = 'FAILED'
                              AND attempt_count < 3
                            ORDER BY id DESC
                            LIMIT 1
                        )
                        """)
                .param("documentId", documentId)
                .update();
    }

    /**
     * 将最近一次未达上限的删除失败任务重新置为待处理。
     *
     * @param documentId 文档主键
     * @return 更新记录数
     */
    public int retryLatestDeletionJob(long documentId) {
        return jdbcClient.sql(
                        """
                        UPDATE knowledge_job
                        SET status = 'PENDING',
                            stage = 'CLEANING_VECTOR',
                            available_at = CURRENT_TIMESTAMP,
                            claimed_at = NULL,
                            lease_until = NULL,
                            heartbeat_at = NULL,
                            worker_id = NULL,
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = (
                            SELECT id
                            FROM knowledge_job
                            WHERE document_id = :documentId
                              AND job_type = 'DELETE_DOCUMENT'
                              AND status = 'FAILED'
                              AND attempt_count < 3
                            ORDER BY id DESC
                            LIMIT 1
                        )
                        """)
                .param("documentId", documentId)
                .update();
    }

    /**
     * 将文档标记为可重试的删除失败。
     *
     * @param documentId 文档主键
     * @param failedStage 失败阶段
     * @param errorSummary 脱敏错误摘要
     */
    private void markDocumentDeleteFailed(
            long documentId,
            String failedStage,
            String errorSummary) {
        jdbcClient.sql(
                        """
                        UPDATE knowledge_document
                        SET processing_status = 'DELETE_FAILED',
                            failed_stage = :failedStage,
                            error_summary = :errorSummary,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :documentId
                        """)
                .param("documentId", documentId)
                .param("failedStage", failedStage)
                .param("errorSummary", errorSummary)
                .update();
    }

    /**
     * 创建一条分片检索索引。
     *
     * @param chunkId 分片主键
     * @param indexType 索引类型
     * @param indexText 索引文本
     * @param embeddingModelConfigId 嵌入模型配置主键
     * @param indexVersion 索引版本
     */
    private void createChunkIndex(
            long chunkId,
            String indexType,
            String indexText,
            long embeddingModelConfigId,
            long indexVersion) {
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_chunk_index (
                            chunk_id, index_type, index_text, embedding_model_config_id,
                            index_version, text_hash
                        )
                        VALUES (
                            :chunkId, :indexType, :indexText, :embeddingModelConfigId,
                            :indexVersion, :textHash
                        )
                        ON CONFLICT (chunk_id, index_type)
                            WHERE qa_pair_id IS NULL
                        DO UPDATE SET
                            index_text = EXCLUDED.index_text,
                            embedding_model_config_id =
                                EXCLUDED.embedding_model_config_id,
                            index_version = EXCLUDED.index_version,
                            text_hash = EXCLUDED.text_hash
                        """)
                .param("chunkId", chunkId)
                .param("indexType", indexType)
                .param("indexText", indexText)
                .param("embeddingModelConfigId", embeddingModelConfigId)
                .param("indexVersion", indexVersion)
                .param("textHash", sha256(indexText))
                .update();
    }

    /**
     * 删除分片不再需要的指定类型检索索引。
     *
     * @param chunkId 分片主键
     * @param indexType 索引类型
     */
    private void deleteChunkIndex(long chunkId, String indexType) {
        jdbcClient.sql(
                        """
                        DELETE FROM knowledge_chunk_index
                        WHERE chunk_id = :chunkId
                          AND index_type = :indexType
                        """)
                .param("chunkId", chunkId)
                .param("indexType", indexType)
                .update();
    }

    /**
     * 锁定并校验当前任务领取者，防止过期工作线程修改业务状态。
     *
     * @param job 当前任务租约
     */
    private void lockOwnedJob(KnowledgeJob job) {
        boolean owned = jdbcClient.sql(
                        """
                        SELECT id
                        FROM knowledge_job
                        WHERE id = :jobId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND attempt_count = :attemptCount
                          AND lease_until >= CURRENT_TIMESTAMP
                        FOR UPDATE
                        """)
                .param("jobId", job.id())
                .param("workerId", job.workerId())
                .param("attemptCount", job.attemptCount())
                .query(Long.class)
                .optional()
                .isPresent();
        if (!owned) {
            throw new CancellationException("知识任务租约已失效");
        }
    }

    /**
     * 在当前事务中完成已校验的任务。
     *
     * @param job 当前任务租约
     */
    private void completeOwnedJob(KnowledgeJob job) {
        int updated = jdbcClient.sql(
                        """
                        UPDATE knowledge_job
                        SET status = 'SUCCEEDED',
                            stage = 'COMPLETED',
                            lease_until = NULL,
                            heartbeat_at = CURRENT_TIMESTAMP,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :jobId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND attempt_count = :attemptCount
                        """)
                .param("jobId", job.id())
                .param("workerId", job.workerId())
                .param("attemptCount", job.attemptCount())
                .update();
        if (updated != 1) {
            throw new CancellationException("知识任务租约已失效");
        }
    }

    /**
     * 使用 Java 标准库计算文本 SHA-256。
     *
     * @param text 待计算文本
     * @return 小写十六进制哈希
     */
    private String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前 Java 运行时不支持 SHA-256", exception);
        }
    }

    /**
     * 将空白文本转换为空值。
     *
     * @param value 输入文本
     * @return 非空文本或空值
     */
    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /**
     * 映射知识库查询结果。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 知识库记录
     */
    private KnowledgeBaseRecord mapKnowledgeBase(ResultSet resultSet, int rowNumber)
            throws SQLException {
        return new KnowledgeBaseRecord(
                resultSet.getLong("id"),
                resultSet.getString("name"),
                resultSet.getString("description"),
                resultSet.getLong("embedding_model_config_id"),
                resultSet.getString("status"),
                resultSet.getObject("active_index_version", Long.class),
                resultSet.getObject("pending_embedding_model_config_id", Long.class),
                resultSet.getString("embedding_rebuild_status"),
                resultSet.getString("embedding_rebuild_error_summary"));
    }

    /**
     * 映射文档查询结果。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 文档记录
     */
    private DocumentRecord mapDocument(ResultSet resultSet, int rowNumber) throws SQLException {
        return new DocumentRecord(
                resultSet.getLong("id"),
                resultSet.getLong("knowledge_base_id"),
                resultSet.getString("file_name"),
                resultSet.getString("storage_type"),
                resultSet.getString("bucket"),
                resultSet.getString("object_key"),
                resultSet.getString("content_type"),
                resultSet.getLong("content_size"),
                resultSet.getString("content_hash"),
                resultSet.getString("processing_status"),
                resultSet.getString("failed_stage"),
                resultSet.getString("error_summary"),
                resultSet.getObject("active_index_version", Long.class),
                resultSet.getString("processing_mode"),
                resultSet.getString("chunk_strategy"),
                resultSet.getInt("qa_pair_count"),
                resultSet.getInt("chunk_count"),
                resultSet.getObject("updated_at", OffsetDateTime.class).toInstant(),
                resultSet.getInt("attempt_count"),
                resultSet.getString("parser_type"),
                resultSet.getObject("parser_service_config_id", Long.class),
                resultSet.getString("parser_fallback_policy"),
                resultSet.getString("parser_config_snapshot"),
                resultSet.getBoolean("parser_fallback_applied"));
    }

    public record KnowledgeBaseRecord(
            long id,
            String name,
            String description,
            long embeddingModelConfigId,
            String status,
            Long activeIndexVersion,
            Long pendingEmbeddingModelConfigId,
            String embeddingRebuildStatus,
            String embeddingRebuildErrorSummary) {
    }

    public record DocumentRecord(
            long id,
            long knowledgeBaseId,
            String fileName,
            String storageType,
            String bucket,
            String objectKey,
            String contentType,
            long contentSize,
            String contentHash,
            String processingStatus,
            String failedStage,
            String errorSummary,
            Long activeIndexVersion,
            String processingMode,
            String chunkStrategy,
            int qaPairCount,
            int chunkCount,
            Instant updatedAt,
            int attemptCount,
            String parserType,
            Long parserServiceConfigId,
            String parserFallbackPolicy,
            String parserConfigSnapshot,
            boolean parserFallbackApplied) {

        /**
         * 为不包含解析器字段的旧完整调用方保留兼容构造方式。
         *
         * @param id 文档主键
         * @param knowledgeBaseId 知识库主键
         * @param fileName 文件名
         * @param storageType 存储类型
         * @param bucket 存储桶
         * @param objectKey 对象键
         * @param contentType 内容类型
         * @param contentSize 内容大小
         * @param contentHash 内容哈希
         * @param processingStatus 处理状态
         * @param failedStage 失败阶段
         * @param errorSummary 错误摘要
         * @param activeIndexVersion 活动索引版本
         * @param processingMode 处理方式
         * @param chunkStrategy 分块策略
         * @param qaPairCount 问答对数量
         * @param chunkCount 分片数量
         * @param updatedAt 更新时间
         * @param attemptCount 已尝试次数
         */
        public DocumentRecord(
                long id,
                long knowledgeBaseId,
                String fileName,
                String storageType,
                String bucket,
                String objectKey,
                String contentType,
                long contentSize,
                String contentHash,
                String processingStatus,
                String failedStage,
                String errorSummary,
                Long activeIndexVersion,
                String processingMode,
                String chunkStrategy,
                int qaPairCount,
                int chunkCount,
                Instant updatedAt,
                int attemptCount) {
            this(
                    id,
                    knowledgeBaseId,
                    fileName,
                    storageType,
                    bucket,
                    objectKey,
                    contentType,
                    contentSize,
                    contentHash,
                    processingStatus,
                    failedStage,
                    errorSummary,
                    activeIndexVersion,
                    processingMode,
                    chunkStrategy,
                    qaPairCount,
                    chunkCount,
                    updatedAt,
                    attemptCount,
                    "LOCAL",
                    null,
                    "FAIL",
                    "{}",
                    false);
        }

        /**
         * 为仍使用旧展示字段的调用方保留兼容构造方式。
         *
         * @param id 文档主键
         * @param knowledgeBaseId 知识库主键
         * @param fileName 文件名
         * @param storageType 存储类型
         * @param bucket 存储桶
         * @param objectKey 对象键
         * @param contentType 内容类型
         * @param contentSize 内容大小
         * @param contentHash 内容哈希
         * @param processingStatus 处理状态
         * @param failedStage 失败阶段
         * @param errorSummary 错误摘要
         * @param activeIndexVersion 活动索引版本
         * @param chunkCount 分片数量
         * @param updatedAt 更新时间
         * @param attemptCount 已尝试次数
         */
        public DocumentRecord(
                long id,
                long knowledgeBaseId,
                String fileName,
                String storageType,
                String bucket,
                String objectKey,
                String contentType,
                long contentSize,
                String contentHash,
                String processingStatus,
                String failedStage,
                String errorSummary,
                Long activeIndexVersion,
                int chunkCount,
                Instant updatedAt,
                int attemptCount) {
            this(
                    id,
                    knowledgeBaseId,
                    fileName,
                    storageType,
                    bucket,
                    objectKey,
                    contentType,
                    contentSize,
                    contentHash,
                    processingStatus,
                    failedStage,
                    errorSummary,
                    activeIndexVersion,
                    "CHUNK",
                    "LEGACY_DEFAULT",
                    0,
                    chunkCount,
                    updatedAt,
                    attemptCount,
                    "LOCAL",
                    null,
                    "FAIL",
                    "{}",
                    false);
        }

        /**
         * 为不关注展示字段的单元测试保留精简构造方式。
         *
         * @param id 文档主键
         * @param knowledgeBaseId 知识库主键
         * @param fileName 文件名
         * @param storageType 存储类型
         * @param bucket 存储桶
         * @param objectKey 对象键
         * @param contentType 内容类型
         * @param contentSize 内容大小
         * @param contentHash 内容哈希
         * @param processingStatus 处理状态
         * @param failedStage 失败阶段
         * @param errorSummary 错误摘要
         * @param activeIndexVersion 活动索引版本
         */
        public DocumentRecord(
                long id,
                long knowledgeBaseId,
                String fileName,
                String storageType,
                String bucket,
                String objectKey,
                String contentType,
                long contentSize,
                String contentHash,
                String processingStatus,
                String failedStage,
                String errorSummary,
                Long activeIndexVersion) {
            this(
                    id,
                    knowledgeBaseId,
                    fileName,
                    storageType,
                    bucket,
                    objectKey,
                    contentType,
                    contentSize,
                    contentHash,
                    processingStatus,
                    failedStage,
                    errorSummary,
                    activeIndexVersion,
                    "CHUNK",
                    "LEGACY_DEFAULT",
                    0,
                    0,
                    null,
                    0,
                    "LOCAL",
                    null,
                    "FAIL",
                    "{}",
                    false);
        }
    }

    public record OpenKnowledgeJobRecord(
            long id,
            long knowledgeBaseId,
            long documentId,
            String jobType,
            String status,
            String stage,
            int attemptCount,
            String errorSummary,
            Instant updatedAt) {
    }

    public record ActiveChunkRecord(
            long id,
            long documentId,
            long indexVersion,
            int position,
            String headingPath,
            Integer pageNumber,
            String content,
            int tokenCount) {
    }

    public record ActiveChunkIndexInput(
            long recordId,
            String text,
            long modelConfigId,
            long indexVersion) {
    }

    public record DocumentStorageReference(
            long documentId,
            String storageType,
            String bucket,
            String objectKey,
            Long contentSize) {
    }
}
