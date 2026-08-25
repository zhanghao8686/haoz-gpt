package com.haozgpt.module.knowledge.repository;

import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository.ImportJob;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 知识导入批次、暂存文件和预览数据仓储。
 */
@Repository
public class KnowledgeImportRepository {

    private final JdbcClient jdbcClient;

    /**
     * 创建知识导入仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public KnowledgeImportRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 创建一个属于当前管理员的空导入批次。
     *
     * @param knowledgeBaseId 知识库主键
     * @param ownerId 管理员主键
     * @param expiresAt 过期时间
     * @return 导入批次主键
     */
    public long createBatch(long knowledgeBaseId, long ownerId, Instant expiresAt) {
        return jdbcClient.sql(
                        """
                        INSERT INTO knowledge_import_batch (
                            knowledge_base_id, created_by_user_id, expires_at
                        )
                        VALUES (:knowledgeBaseId, :ownerId, :expiresAt)
                        RETURNING id
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("ownerId", ownerId)
                .param("expiresAt", expiresAt.atOffset(ZoneOffset.UTC))
                .query(Long.class)
                .single();
    }

    /**
     * 查询管理员拥有的导入批次。
     *
     * @param batchId 批次主键
     * @param ownerId 管理员主键
     * @return 批次记录
     */
    public Optional<ImportBatchRecord> findOwnedBatch(long batchId, long ownerId) {
        return jdbcClient.sql(
                        """
                        SELECT id, knowledge_base_id, created_by_user_id, status,
                               processing_mode, chunk_strategy, processing_parameters::text,
                               qa_model_config_id, preview_generation,
                               target_index_version, error_summary, expires_at,
                               confirmed_at, created_at, updated_at,
                               parser_type, parser_service_config_id,
                               parser_fallback_policy, parser_config_snapshot::text
                        FROM knowledge_import_batch
                        WHERE id = :batchId
                          AND created_by_user_id = :ownerId
                        """)
                .param("batchId", batchId)
                .param("ownerId", ownerId)
                .query(this::mapBatch)
                .optional();
    }

    /**
     * 查询批次下的全部暂存文件。
     *
     * @param batchId 批次主键
     * @return 暂存文件
     */
    public List<ImportFileRecord> findFiles(long batchId) {
        return jdbcClient.sql(
                        """
                        SELECT id, batch_id, file_order, file_name, storage_type,
                               bucket, object_key, content_type, content_size,
                               content_hash, validation_status, preview_status,
                               preview_generation, preview_item_count, qa_pair_count,
                               confirmed_document_id, error_summary, updated_at
                        FROM knowledge_import_file
                        WHERE batch_id = :batchId
                        ORDER BY file_order, id
                        """)
                .param("batchId", batchId)
                .query(this::mapFile)
                .list();
    }

    /**
     * 查询当前仍存在的知识导入暂存文件对象引用。
     *
     * @return 暂存文件对象引用
     */
    public List<ImportFileStorageReference> findStorageReferences() {
        return jdbcClient.sql(
                        """
                        SELECT id, batch_id, storage_type, bucket,
                               object_key, content_size
                        FROM knowledge_import_file
                        WHERE storage_type = 'MINIO'
                          AND BTRIM(bucket) <> ''
                          AND BTRIM(object_key) <> ''
                        ORDER BY id
                        """)
                .query((resultSet, rowNumber) ->
                        new ImportFileStorageReference(
                                resultSet.getLong("id"),
                                resultSet.getLong("batch_id"),
                                resultSet.getString("storage_type"),
                                resultSet.getString("bucket"),
                                resultSet.getString("object_key"),
                                resultSet.getObject(
                                        "content_size",
                                        Long.class)))
                .list();
    }

    /**
     * 查询批次中的一份暂存文件。
     *
     * @param batchId 批次主键
     * @param fileId 文件主键
     * @return 暂存文件
     */
    public Optional<ImportFileRecord> findFile(long batchId, long fileId) {
        return jdbcClient.sql(
                        """
                        SELECT id, batch_id, file_order, file_name, storage_type,
                               bucket, object_key, content_type, content_size,
                               content_hash, validation_status, preview_status,
                               preview_generation, preview_item_count, qa_pair_count,
                               confirmed_document_id, error_summary, updated_at
                        FROM knowledge_import_file
                        WHERE batch_id = :batchId
                          AND id = :fileId
                        """)
                .param("batchId", batchId)
                .param("fileId", fileId)
                .query(this::mapFile)
                .optional();
    }

    /**
     * 保存暂存文件元数据。
     *
     * @param batchId 批次主键
     * @param fileOrder 文件顺序
     * @param fileName 原始文件名
     * @param storageType 存储类型
     * @param bucket 存储桶
     * @param objectKey 对象键
     * @param contentType 内容类型
     * @param contentSize 文件大小
     * @param contentHash 文件哈希
     * @return 暂存文件主键
     */
    @Transactional
    public long insertFile(
            long batchId,
            int fileOrder,
            String fileName,
            String storageType,
            String bucket,
            String objectKey,
            String contentType,
            long contentSize,
            String contentHash) {
        ImportBatchRecord batch = lockBatch(batchId);
        requireMutable(batch);
        long fileId = jdbcClient.sql(
                        """
                        INSERT INTO knowledge_import_file (
                            batch_id, file_order, file_name, storage_type, bucket,
                            object_key, content_type, content_size, content_hash,
                            validation_status
                        )
                        VALUES (
                            :batchId, :fileOrder, :fileName, :storageType, :bucket,
                            :objectKey, :contentType, :contentSize, :contentHash,
                            'VALID'
                        )
                        RETURNING id
                        """)
                .param("batchId", batchId)
                .param("fileOrder", fileOrder)
                .param("fileName", fileName)
                .param("storageType", storageType)
                .param("bucket", bucket)
                .param("objectKey", objectKey)
                .param("contentType", contentType)
                .param("contentSize", contentSize)
                .param("contentHash", contentHash)
                .query(Long.class)
                .single();
        invalidatePreviewAfterFileChange(batch);
        return fileId;
    }

    /**
     * 删除一份未确认批次中的暂存文件。
     *
     * @param batchId 批次主键
     * @param fileId 文件主键
     * @return 是否删除成功
     */
    @Transactional
    public boolean deleteFile(long batchId, long fileId) {
        ImportBatchRecord batch = lockBatch(batchId);
        requireMutable(batch);
        boolean deleted = jdbcClient.sql(
                        """
                        DELETE FROM knowledge_import_file
                        WHERE batch_id = :batchId
                          AND id = :fileId
                        """)
                .param("batchId", batchId)
                .param("fileId", fileId)
                .update() == 1;
        if (deleted) {
            invalidatePreviewAfterFileChange(batch);
        }
        return deleted;
    }

    /**
     * 保存参数并递增预览代次，同时使旧预览失效。
     *
     * @param batchId 批次主键
     * @param processingMode 处理方式
     * @param chunkStrategy 分块策略
     * @param parametersJson 参数 JSON
     * @param qaModelConfigId QA 模型主键
     * @return 更新后的批次
     */
    @Transactional
    public ImportBatchRecord updateParameters(
            long batchId,
            String processingMode,
            String chunkStrategy,
            String parametersJson,
            Long qaModelConfigId) {
        return updateParameters(
                batchId,
                processingMode,
                chunkStrategy,
                parametersJson,
                qaModelConfigId,
                "LOCAL",
                null,
                "FAIL",
                "{}");
    }

    /**
     * 保存参数和固定解析器快照，并递增预览代次。
     *
     * @param batchId 批次主键
     * @param processingMode 处理方式
     * @param chunkStrategy 分块策略
     * @param parametersJson 参数 JSON
     * @param qaModelConfigId QA 模型主键
     * @param parserType 解析器类型
     * @param parserServiceConfigId 外部解析服务配置主键
     * @param parserFallbackPolicy 解析失败回退策略
     * @param parserConfigSnapshot 非敏感解析配置快照
     * @return 更新后的批次
     */
    @Transactional
    public ImportBatchRecord updateParameters(
            long batchId,
            String processingMode,
            String chunkStrategy,
            String parametersJson,
            Long qaModelConfigId,
            String parserType,
            Long parserServiceConfigId,
            String parserFallbackPolicy,
            String parserConfigSnapshot) {
        ImportBatchRecord batch = lockBatch(batchId);
        requireMutable(batch);
        long generation = batch.previewGeneration() + 1;
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_batch
                        SET status = 'CONFIGURED',
                            processing_mode = :processingMode,
                            chunk_strategy = :chunkStrategy,
                            processing_parameters = CAST(:parametersJson AS JSONB),
                            qa_model_config_id = :qaModelConfigId,
                            parser_type = :parserType,
                            parser_service_config_id = :parserServiceConfigId,
                            parser_fallback_policy = :parserFallbackPolicy,
                            parser_config_snapshot =
                                CAST(:parserConfigSnapshot AS JSONB),
                            preview_generation = :generation,
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :batchId
                        """)
                .param("batchId", batchId)
                .param("processingMode", processingMode)
                .param("chunkStrategy", chunkStrategy)
                .param("parametersJson", parametersJson)
                .param("qaModelConfigId", qaModelConfigId)
                .param("parserType", parserType)
                .param("parserServiceConfigId", parserServiceConfigId)
                .param("parserFallbackPolicy", parserFallbackPolicy)
                .param("parserConfigSnapshot", parserConfigSnapshot)
                .param("generation", generation)
                .update();
        jdbcClient.sql(
                        """
                        DELETE FROM knowledge_import_preview_item
                        WHERE batch_id = :batchId
                        """)
                .param("batchId", batchId)
                .update();
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_job
                        SET status = 'FAILED',
                            error_summary = '预览参数已更新',
                            lease_until = NULL,
                            worker_id = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE batch_id = :batchId
                          AND job_type = 'PREVIEW'
                          AND status IN ('PENDING', 'RUNNING')
                        """)
                .param("batchId", batchId)
                .update();
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_file
                        SET preview_status = 'PENDING',
                            preview_generation = 0,
                            preview_item_count = 0,
                            qa_pair_count = 0,
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE batch_id = :batchId
                        """)
                .param("batchId", batchId)
                .update();
        return findBatch(batchId);
    }

    /**
     * 为当前参数代次幂等创建预览任务。
     *
     * @param batchId 批次主键
     * @return 当前批次
     */
    @Transactional
    public ImportBatchRecord createPreviewJobs(long batchId) {
        ImportBatchRecord batch = lockBatch(batchId);
        requireMutable(batch);
        if (batch.previewGeneration() <= 0) {
            throw new IllegalStateException("请先保存导入参数");
        }
        long validFiles = jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM knowledge_import_file
                        WHERE batch_id = :batchId
                          AND validation_status = 'VALID'
                        """)
                .param("batchId", batchId)
                .query(Long.class)
                .single();
        if (validFiles == 0) {
            throw new IllegalStateException("至少需要一份有效文件");
        }
        long exhaustedJobs = jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM knowledge_import_job
                        WHERE batch_id = :batchId
                          AND generation = :generation
                          AND job_type = 'PREVIEW'
                          AND status = 'FAILED'
                          AND attempt_count >= 3
                        """)
                .param("batchId", batchId)
                .param("generation", batch.previewGeneration())
                .query(Long.class)
                .single();
        if (exhaustedJobs > 0) {
            throw new IllegalStateException("当前预览已达到最多三次处理次数，请修改参数后重试");
        }
        jdbcClient.sql(
                        """
                        WITH retried AS (
                            UPDATE knowledge_import_job
                            SET status = 'PENDING',
                                stage = 'VALIDATING',
                                available_at = CURRENT_TIMESTAMP,
                                claimed_at = NULL,
                                lease_until = NULL,
                                heartbeat_at = NULL,
                                worker_id = NULL,
                                error_summary = NULL,
                                updated_at = CURRENT_TIMESTAMP
                            WHERE batch_id = :batchId
                              AND generation = :generation
                              AND job_type = 'PREVIEW'
                              AND status = 'FAILED'
                              AND attempt_count < 3
                            RETURNING file_id
                        )
                        UPDATE knowledge_import_file file
                        SET preview_status = 'PENDING',
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        FROM retried
                        WHERE file.id = retried.file_id
                          AND file.batch_id = :batchId
                        """)
                .param("batchId", batchId)
                .param("generation", batch.previewGeneration())
                .update();
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_batch
                        SET status = 'PREVIEWING',
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :batchId
                        """)
                .param("batchId", batchId)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_import_job (
                            batch_id, file_id, generation, job_type, stage
                        )
                        SELECT batch.id, file.id, batch.preview_generation,
                               'PREVIEW', 'VALIDATING'
                        FROM knowledge_import_batch batch
                        JOIN knowledge_import_file file ON file.batch_id = batch.id
                        WHERE batch.id = :batchId
                          AND file.validation_status = 'VALID'
                        ON CONFLICT (batch_id, file_id, generation, job_type)
                            WHERE job_type = 'PREVIEW'
                        DO NOTHING
                        """)
                .param("batchId", batchId)
                .update();
        return findBatch(batchId);
    }

    /**
     * 文件集合变化后递增预览代次，并清理所有旧预览状态。
     *
     * @param batch 已锁定的导入批次
     */
    private void invalidatePreviewAfterFileChange(ImportBatchRecord batch) {
        if (batch.previewGeneration() <= 0 || "DRAFT".equals(batch.status())) {
            return;
        }
        long generation = batch.previewGeneration() + 1;
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_batch
                        SET status = 'CONFIGURED',
                            preview_generation = :generation,
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :batchId
                        """)
                .param("batchId", batch.id())
                .param("generation", generation)
                .update();
        jdbcClient.sql(
                        """
                        DELETE FROM knowledge_import_preview_item
                        WHERE batch_id = :batchId
                        """)
                .param("batchId", batch.id())
                .update();
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_job
                        SET status = 'FAILED',
                            lease_until = NULL,
                            heartbeat_at = NULL,
                            worker_id = NULL,
                            error_summary = '导入文件已更新',
                            updated_at = CURRENT_TIMESTAMP
                        WHERE batch_id = :batchId
                          AND job_type = 'PREVIEW'
                          AND status IN ('PENDING', 'RUNNING')
                        """)
                .param("batchId", batch.id())
                .update();
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_file
                        SET preview_status = 'PENDING',
                            preview_generation = 0,
                            preview_item_count = 0,
                            qa_pair_count = 0,
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE batch_id = :batchId
                        """)
                .param("batchId", batch.id())
                .update();
    }

    /**
     * 标记预览文件正在处理。
     *
     * @param job 当前预览任务
     */
    public void markFileProcessing(ImportJob job) {
        int updated = jdbcClient.sql(
                        """
                        UPDATE knowledge_import_file
                        SET preview_status = 'PROCESSING',
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :fileId
                          AND batch_id = :batchId
                          AND EXISTS (
                              SELECT 1
                              FROM knowledge_import_batch batch
                              WHERE batch.id = :batchId
                                AND batch.preview_generation = :generation
                                AND batch.status IN (
                                    'PREVIEWING', 'PREVIEW_FAILED'
                                )
                          )
                        """)
                .param("fileId", job.fileId())
                .param("batchId", job.batchId())
                .param("generation", job.generation())
                .update();
        if (updated != 1) {
            throw new CancellationException("预览代次已失效");
        }
    }

    /**
     * 写入当前文件的预览项，旧代次不能覆盖新参数结果。
     *
     * @param job 当前预览任务
     * @param items 预览项
     */
    @Transactional
    public void savePreviewItems(ImportJob job, List<PreviewItemDraft> items) {
        boolean current = jdbcClient.sql(
                        """
                        SELECT 1
                        FROM knowledge_import_batch
                        WHERE id = :batchId
                          AND preview_generation = :generation
                          AND status IN ('PREVIEWING', 'PREVIEW_FAILED')
                        FOR UPDATE
                        """)
                .param("batchId", job.batchId())
                .param("generation", job.generation())
                .query(Integer.class)
                .optional()
                .isPresent();
        if (!current) {
            throw new CancellationException("预览代次已失效");
        }
        jdbcClient.sql(
                        """
                        DELETE FROM knowledge_import_preview_item
                        WHERE batch_id = :batchId
                          AND file_id = :fileId
                          AND generation = :generation
                        """)
                .param("batchId", job.batchId())
                .param("fileId", job.fileId())
                .param("generation", job.generation())
                .update();
        for (PreviewItemDraft item : items) {
            jdbcClient.sql(
                            """
                            INSERT INTO knowledge_import_preview_item (
                                batch_id, file_id, generation, item_type,
                                item_number, source_chunk_number, heading_path,
                                page_number, token_count, content, question,
                                answer, source_excerpt, validation_status,
                                error_summary
                            )
                            VALUES (
                                :batchId, :fileId, :generation, :itemType,
                                :itemNumber, :sourceChunkNumber, :headingPath,
                                :pageNumber, :tokenCount, :content, :question,
                                :answer, :sourceExcerpt, :validationStatus,
                                :errorSummary
                            )
                            """)
                    .param("batchId", job.batchId())
                    .param("fileId", job.fileId())
                    .param("generation", job.generation())
                    .param("itemType", item.itemType())
                    .param("itemNumber", item.itemNumber())
                    .param("sourceChunkNumber", item.sourceChunkNumber())
                    .param("headingPath", item.headingPath())
                    .param("pageNumber", item.pageNumber())
                    .param("tokenCount", item.tokenCount())
                    .param("content", item.content())
                    .param("question", item.question())
                    .param("answer", item.answer())
                    .param("sourceExcerpt", item.sourceExcerpt())
                    .param("validationStatus", item.validationStatus())
                    .param("errorSummary", item.errorSummary())
                    .update();
        }
    }

    /**
     * 完成一个文件预览并根据所有文件状态推进批次。
     *
     * @param job 当前预览任务
     * @param itemCount 预览项数量
     * @param qaPairCount 有效 QA 数量
     */
    @Transactional
    public void completePreviewFile(
            ImportJob job,
            int itemCount,
            int qaPairCount) {
        int updated = jdbcClient.sql(
                        """
                        UPDATE knowledge_import_file
                        SET preview_status = 'SUCCEEDED',
                            preview_generation = :generation,
                            preview_item_count = :itemCount,
                            qa_pair_count = :qaPairCount,
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :fileId
                          AND batch_id = :batchId
                          AND EXISTS (
                              SELECT 1
                              FROM knowledge_import_batch batch
                              WHERE batch.id = :batchId
                                AND batch.preview_generation = :generation
                                AND batch.status IN (
                                    'PREVIEWING', 'PREVIEW_FAILED'
                                )
                          )
                          AND EXISTS (
                              SELECT 1
                              FROM knowledge_import_job importJob
                              WHERE importJob.id = :jobId
                                AND importJob.batch_id = :batchId
                                AND importJob.file_id = :fileId
                                AND importJob.generation = :generation
                                AND importJob.status = 'RUNNING'
                                AND importJob.worker_id = :workerId
                                AND importJob.attempt_count = :attemptCount
                                AND importJob.lease_until >= CURRENT_TIMESTAMP
                          )
                        """)
                .param("fileId", job.fileId())
                .param("batchId", job.batchId())
                .param("generation", job.generation())
                .param("jobId", job.id())
                .param("workerId", job.workerId())
                .param("attemptCount", job.attemptCount())
                .param("itemCount", itemCount)
                .param("qaPairCount", qaPairCount)
                .update();
        if (updated != 1) {
            throw new CancellationException("预览任务已失效");
        }
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_batch batch
                        SET status = CASE
                                WHEN EXISTS (
                                    SELECT 1
                                    FROM knowledge_import_file file
                                    WHERE file.batch_id = batch.id
                                      AND file.preview_status = 'FAILED'
                                ) THEN 'PREVIEW_FAILED'
                                WHEN NOT EXISTS (
                                    SELECT 1
                                    FROM knowledge_import_file file
                                    WHERE file.batch_id = batch.id
                                      AND file.preview_status <> 'SUCCEEDED'
                                ) THEN 'READY'
                                ELSE 'PREVIEWING'
                            END,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE batch.id = :batchId
                          AND batch.preview_generation = :generation
                        """)
                .param("batchId", job.batchId())
                .param("generation", job.generation())
                .update();
    }

    /**
     * 标记当前文件预览失败。
     *
     * @param job 当前预览任务
     * @param stage 失败阶段
     * @param summary 脱敏错误摘要
     */
    @Transactional
    public void failPreviewFile(ImportJob job, String stage, String summary) {
        int updated = jdbcClient.sql(
                        """
                        UPDATE knowledge_import_file
                        SET preview_status = 'FAILED',
                            error_summary = :summary,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :fileId
                          AND batch_id = :batchId
                          AND EXISTS (
                              SELECT 1
                              FROM knowledge_import_batch batch
                              WHERE batch.id = :batchId
                                AND batch.preview_generation = :generation
                                AND batch.status IN (
                                    'PREVIEWING', 'PREVIEW_FAILED'
                                )
                          )
                          AND EXISTS (
                              SELECT 1
                              FROM knowledge_import_job importJob
                              WHERE importJob.id = :jobId
                                AND importJob.batch_id = :batchId
                                AND importJob.file_id = :fileId
                                AND importJob.generation = :generation
                                AND importJob.status = 'RUNNING'
                                AND importJob.worker_id = :workerId
                                AND importJob.attempt_count = :attemptCount
                                AND importJob.lease_until >= CURRENT_TIMESTAMP
                          )
                        """)
                .param("fileId", job.fileId())
                .param("batchId", job.batchId())
                .param("generation", job.generation())
                .param("jobId", job.id())
                .param("workerId", job.workerId())
                .param("attemptCount", job.attemptCount())
                .param("summary", summary)
                .update();
        if (updated != 1) {
            throw new CancellationException("预览任务已失效");
        }
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_batch
                        SET status = 'PREVIEW_FAILED',
                            error_summary = :summary,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :batchId
                          AND preview_generation = :generation
                        """)
                .param("batchId", job.batchId())
                .param("generation", job.generation())
                .param("summary", "%s：%s".formatted(stage, summary))
                .update();
    }

    /**
     * 分页读取当前批次的预览项。
     *
     * @param batchId 批次主键
     * @param fileId 文件主键，可为空
     * @param page 页码，从 1 开始
     * @param size 每页数量
     * @return 预览页
     */
    public PreviewPage findPreview(
            long batchId,
            Long fileId,
            long generation,
            int page,
            int size) {
        int offset = (page - 1) * size;
        String fileCondition = fileId == null ? "" : " AND item.file_id = :fileId ";
        var query = jdbcClient.sql(
                        """
                        SELECT item.id, item.batch_id, item.file_id, item.generation,
                               item.item_type, item.item_number,
                               item.source_chunk_number, item.heading_path,
                               item.page_number, item.token_count, item.content,
                               item.question, item.answer, item.source_excerpt,
                               item.validation_status, item.error_summary
                        FROM knowledge_import_preview_item item
                        WHERE item.batch_id = :batchId
                          AND item.generation = :generation
                        """
                                + fileCondition
                                + """
                        ORDER BY item.file_id, item.item_type, item.item_number
                        LIMIT :size OFFSET :offset
                        """)
                .param("batchId", batchId)
                .param("generation", generation)
                .param("size", size)
                .param("offset", offset);
        if (fileId != null) {
            query = query.param("fileId", fileId);
        }
        List<PreviewItemRecord> items = query.query(this::mapPreviewItem).list();
        var countQuery = jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM knowledge_import_preview_item item
                        WHERE item.batch_id = :batchId
                          AND item.generation = :generation
                        """
                                + fileCondition);
        countQuery = countQuery
                .param("batchId", batchId)
                .param("generation", generation);
        if (fileId != null) {
            countQuery = countQuery.param("fileId", fileId);
        }
        long total = countQuery.query(Long.class).single();
        return new PreviewPage(items, total, page, size);
    }

    /**
     * 幂等确认当前成功预览，并创建正式文档和一条整批构建任务。
     *
     * @param batchId 批次主键
     * @param ownerId 当前管理员主键
     * @param idempotencyKey 确认幂等键
     * @param now 当前时间
     * @return 确认结果
     */
    @Transactional
    public ConfirmationRecord confirmBatch(
            long batchId,
            long ownerId,
            String idempotencyKey,
            Instant now) {
        ConfirmBatchState batch = lockOwnedBatchForConfirm(batchId, ownerId);
        if ("CONFIRMED".equals(batch.status())) {
            if (!idempotencyKey.equals(batch.idempotencyKey())) {
                throw new IllegalStateException("导入批次已经使用其他幂等键确认");
            }
            requeueFailedConfirmJob(batchId);
            return findConfirmation(batchId);
        }
        if (batch.expiresAt().isBefore(now)) {
            throw new IllegalStateException("导入批次已经过期");
        }
        if (!"READY".equals(batch.status())) {
            throw new IllegalStateException("只有预览完成的批次才能确认上传");
        }
        List<ImportFileRecord> files = findFiles(batchId);
        if (files.isEmpty()
                || files.stream().anyMatch(file ->
                        !"VALID".equals(file.validationStatus())
                                || !"SUCCEEDED".equals(file.previewStatus())
                                || file.previewGeneration() != batch.previewGeneration())) {
            throw new IllegalStateException("当前预览代次尚未全部成功");
        }
        long invalidPreviewCount = jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM knowledge_import_preview_item
                        WHERE batch_id = :batchId
                          AND generation = :generation
                          AND validation_status = 'FAILED'
                        """)
                .param("batchId", batchId)
                .param("generation", batch.previewGeneration())
                .query(Long.class)
                .single();
        long previewedFileCount = jdbcClient.sql(
                        """
                        SELECT COUNT(DISTINCT file_id)
                        FROM knowledge_import_preview_item
                        WHERE batch_id = :batchId
                          AND generation = :generation
                          AND validation_status IN ('VALID', 'EMPTY_QA')
                        """)
                .param("batchId", batchId)
                .param("generation", batch.previewGeneration())
                .query(Long.class)
                .single();
        if (invalidPreviewCount > 0 || previewedFileCount != files.size()) {
            throw new IllegalStateException("当前预览包含失败项或缺少文件结果");
        }

        long targetIndexVersion = reserveIndexVersion(batch.knowledgeBaseId());
        List<Long> documentIds = new ArrayList<>(files.size());
        for (ImportFileRecord file : files) {
            long documentId = jdbcClient.sql(
                            """
                            INSERT INTO knowledge_document (
                                knowledge_base_id, file_name, storage_type, bucket,
                                object_key, content_type, content_size, content_hash,
                                processing_status, processing_mode, chunk_strategy,
                                processing_parameters, import_batch_id, qa_pair_count,
                                parser_type, parser_service_config_id,
                                parser_config_snapshot
                            )
                            VALUES (
                                :knowledgeBaseId, :fileName, :storageType, :bucket,
                                :objectKey, :contentType, :contentSize, :contentHash,
                                'PENDING', :processingMode, :chunkStrategy,
                                CAST(:processingParameters AS JSONB), :batchId,
                                :qaPairCount, :parserType, :parserServiceConfigId,
                                CAST(:parserConfigSnapshot AS JSONB)
                            )
                            RETURNING id
                            """)
                    .param("knowledgeBaseId", batch.knowledgeBaseId())
                    .param("fileName", file.fileName())
                    .param("storageType", file.storageType())
                    .param("bucket", file.bucket())
                    .param("objectKey", file.objectKey())
                    .param("contentType", file.contentType())
                    .param("contentSize", file.contentSize())
                    .param("contentHash", file.contentHash())
                    .param("processingMode", batch.processingMode())
                    .param("chunkStrategy", batch.chunkStrategy())
                    .param("processingParameters", batch.processingParameters())
                    .param("batchId", batchId)
                    .param("qaPairCount", file.qaPairCount())
                    .param("parserType", batch.parserType())
                    .param(
                            "parserServiceConfigId",
                            batch.parserServiceConfigId())
                    .param(
                            "parserConfigSnapshot",
                            batch.parserConfigSnapshot())
                    .query(Long.class)
                    .single();
            documentIds.add(documentId);
            jdbcClient.sql(
                            """
                            UPDATE knowledge_import_file
                            SET confirmed_document_id = :documentId,
                                updated_at = CURRENT_TIMESTAMP
                            WHERE id = :fileId
                              AND batch_id = :batchId
                            """)
                    .param("documentId", documentId)
                    .param("fileId", file.id())
                    .param("batchId", batchId)
                    .update();
        }
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_import_job (
                            batch_id, generation, job_type, stage
                        )
                        VALUES (
                            :batchId, :generation, 'CONFIRM_BUILD', 'WRITING'
                        )
                        """)
                .param("batchId", batchId)
                .param("generation", batch.previewGeneration())
                .update();
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_batch
                        SET status = 'CONFIRMED',
                            target_index_version = :targetIndexVersion,
                            idempotency_key = :idempotencyKey,
                            confirmed_at = :confirmedAt,
                            error_summary = NULL,
                            updated_at = :confirmedAt
                        WHERE id = :batchId
                        """)
                .param("batchId", batchId)
                .param("targetIndexVersion", targetIndexVersion)
                .param("idempotencyKey", idempotencyKey)
                .param("confirmedAt", now.atOffset(ZoneOffset.UTC))
                .update();
        return new ConfirmationRecord(
                batchId,
                batch.knowledgeBaseId(),
                targetIndexVersion,
                List.copyOf(documentIds),
                now);
    }

    /**
     * 将确认批次的当前预览物化为正式来源分片、问答对和检索索引。
     *
     * @param job 当前确认构建任务
     * @return 整批构建上下文
     */
    @Transactional
    public ConfirmedBuild materializeConfirmedBatch(ImportJob job) {
        lockOwnedJob(job);
        ImportBatchRecord batch = lockBatch(job.batchId());
        if (!"CONFIRM_BUILD".equals(job.jobType())
                || !"CONFIRMED".equals(batch.status())
                || batch.previewGeneration() != job.generation()
                || batch.targetIndexVersion() == null) {
            throw new CancellationException("确认构建任务已失效");
        }
        long targetIndexVersion = batch.targetIndexVersion();
        boolean alreadyActivated = jdbcClient.sql(
                        """
                        SELECT EXISTS (
                            SELECT 1
                            FROM knowledge_base base
                            WHERE base.id = :knowledgeBaseId
                              AND base.active_index_version = :targetIndexVersion
                              AND NOT EXISTS (
                                  SELECT 1
                                  FROM knowledge_document document
                                  WHERE document.import_batch_id = :batchId
                                    AND (
                                        document.processing_status <> 'AVAILABLE'
                                        OR document.active_index_version <>
                                            :targetIndexVersion
                                    )
                              )
                        )
                        """)
                .param("knowledgeBaseId", batch.knowledgeBaseId())
                .param("batchId", batch.id())
                .param("targetIndexVersion", targetIndexVersion)
                .query(Boolean.class)
                .single();
        if (alreadyActivated) {
            return new ConfirmedBuild(
                    batch.id(),
                    batch.knowledgeBaseId(),
                    targetIndexVersion,
                    true);
        }

        jdbcClient.sql(
                        """
                        DELETE FROM knowledge_chunk chunk
                        USING knowledge_document document
                        WHERE chunk.document_id = document.id
                          AND document.import_batch_id = :batchId
                          AND chunk.index_version = :targetIndexVersion
                        """)
                .param("batchId", batch.id())
                .param("targetIndexVersion", targetIndexVersion)
                .update();
        int sourceChunkCount = jdbcClient.sql(
                        """
                        WITH sources AS (
                            SELECT DISTINCT ON (
                                item.file_id, item.source_chunk_number
                            )
                                file.confirmed_document_id AS document_id,
                                item.source_chunk_number,
                                item.heading_path,
                                item.page_number,
                                item.token_count,
                                item.content
                            FROM knowledge_import_preview_item item
                            JOIN knowledge_import_file file
                              ON file.id = item.file_id
                             AND file.batch_id = item.batch_id
                            WHERE item.batch_id = :batchId
                              AND item.generation = :generation
                              AND item.validation_status IN ('VALID', 'EMPTY_QA')
                              AND item.content IS NOT NULL
                              AND LENGTH(BTRIM(item.content)) > 0
                              AND item.token_count > 0
                              AND file.confirmed_document_id IS NOT NULL
                            ORDER BY item.file_id, item.source_chunk_number,
                                     item.item_number
                        )
                        INSERT INTO knowledge_chunk (
                            document_id, index_version, heading_path, page_number,
                            content, position, token_count, content_hash
                        )
                        SELECT document_id, :targetIndexVersion, heading_path,
                               page_number, content, source_chunk_number - 1,
                               token_count,
                               ENCODE(
                                   SHA256(CONVERT_TO(content, 'UTF8')),
                                   'hex'
                               )
                        FROM sources
                        """)
                .param("batchId", batch.id())
                .param("generation", batch.previewGeneration())
                .param("targetIndexVersion", targetIndexVersion)
                .update();
        if (sourceChunkCount == 0) {
            throw new IllegalStateException("确认预览没有可物化的来源分片");
        }
        long embeddingModelConfigId = jdbcClient.sql(
                        """
                        SELECT embedding_model_config_id
                        FROM knowledge_base
                        WHERE id = :knowledgeBaseId
                        """)
                .param("knowledgeBaseId", batch.knowledgeBaseId())
                .query(Long.class)
                .single();
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_chunk_index (
                            chunk_id, index_type, index_text,
                            embedding_model_config_id, index_version, text_hash
                        )
                        SELECT chunk.id, 'CONTENT', chunk.content,
                               :embeddingModelConfigId, :targetIndexVersion,
                               ENCODE(
                                   SHA256(CONVERT_TO(chunk.content, 'UTF8')),
                                   'hex'
                               )
                        FROM knowledge_chunk chunk
                        JOIN knowledge_document document
                          ON document.id = chunk.document_id
                        WHERE document.import_batch_id = :batchId
                          AND chunk.index_version = :targetIndexVersion
                        """)
                .param("embeddingModelConfigId", embeddingModelConfigId)
                .param("targetIndexVersion", targetIndexVersion)
                .param("batchId", batch.id())
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_chunk_index (
                            chunk_id, index_type, index_text,
                            embedding_model_config_id, index_version, text_hash
                        )
                        SELECT chunk.id, 'TITLE', chunk.heading_path,
                               :embeddingModelConfigId, :targetIndexVersion,
                               ENCODE(
                                   SHA256(CONVERT_TO(chunk.heading_path, 'UTF8')),
                                   'hex'
                               )
                        FROM knowledge_chunk chunk
                        JOIN knowledge_document document
                          ON document.id = chunk.document_id
                        WHERE document.import_batch_id = :batchId
                          AND chunk.index_version = :targetIndexVersion
                          AND chunk.heading_path IS NOT NULL
                          AND LENGTH(BTRIM(chunk.heading_path)) > 0
                        """)
                .param("embeddingModelConfigId", embeddingModelConfigId)
                .param("targetIndexVersion", targetIndexVersion)
                .param("batchId", batch.id())
                .update();
        if ("QA".equals(batch.processingMode())) {
            jdbcClient.sql(
                            """
                            WITH qa_items AS (
                                SELECT item.file_id, item.source_chunk_number,
                                       item.question, item.answer,
                                       ROW_NUMBER() OVER (
                                           PARTITION BY item.file_id,
                                                        item.source_chunk_number
                                           ORDER BY item.item_number
                                       ) - 1 AS qa_position
                                FROM knowledge_import_preview_item item
                                WHERE item.batch_id = :batchId
                                  AND item.generation = :generation
                                  AND item.item_type = 'QA'
                                  AND item.validation_status = 'VALID'
                            )
                            INSERT INTO knowledge_qa_pair (
                                document_id, source_chunk_id, index_version,
                                position, question, answer,
                                extraction_model_config_id
                            )
                            SELECT document.id, chunk.id, :targetIndexVersion,
                                   qa_items.qa_position, qa_items.question,
                                   qa_items.answer, :qaModelConfigId
                            FROM qa_items
                            JOIN knowledge_import_file file
                              ON file.id = qa_items.file_id
                             AND file.batch_id = :batchId
                            JOIN knowledge_document document
                              ON document.id = file.confirmed_document_id
                            JOIN knowledge_chunk chunk
                              ON chunk.document_id = document.id
                             AND chunk.index_version = :targetIndexVersion
                             AND chunk.position =
                                 qa_items.source_chunk_number - 1
                            """)
                    .param("batchId", batch.id())
                    .param("generation", batch.previewGeneration())
                    .param("targetIndexVersion", targetIndexVersion)
                    .param("qaModelConfigId", batch.qaModelConfigId())
                    .update();
            createQaIndexes(
                    batch.id(),
                    targetIndexVersion,
                    embeddingModelConfigId,
                    "QUESTION",
                    "question");
            createQaIndexes(
                    batch.id(),
                    targetIndexVersion,
                    embeddingModelConfigId,
                    "ANSWER",
                    "answer");
        }
        jdbcClient.sql(
                        """
                        UPDATE knowledge_document document
                        SET processing_status = 'INDEXING',
                            qa_pair_count = (
                                SELECT COUNT(*)
                                FROM knowledge_qa_pair pair
                                WHERE pair.document_id = document.id
                                  AND pair.index_version = :targetIndexVersion
                            ),
                            failed_stage = NULL,
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE document.import_batch_id = :batchId
                        """)
                .param("targetIndexVersion", targetIndexVersion)
                .param("batchId", batch.id())
                .update();
        return new ConfirmedBuild(
                batch.id(),
                batch.knowledgeBaseId(),
                targetIndexVersion,
                false);
    }

    /**
     * 记录整批确认构建失败，保留旧活动索引。
     *
     * @param job 当前确认构建任务
     * @param stage 失败阶段
     * @param summary 脱敏错误摘要
     */
    @Transactional
    public void failConfirmedBatch(
            ImportJob job,
            String stage,
            String summary) {
        lockOwnedJob(job);
        ImportBatchRecord batch = lockBatch(job.batchId());
        jdbcClient.sql(
                        """
                        UPDATE knowledge_document
                        SET processing_status = 'FAILED',
                            failed_stage = :stage,
                            error_summary = :summary,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE import_batch_id = :batchId
                          AND active_index_version IS DISTINCT FROM
                              :targetIndexVersion
                        """)
                .param("batchId", batch.id())
                .param("targetIndexVersion", batch.targetIndexVersion())
                .param("stage", stage)
                .param("summary", summary)
                .update();
        jdbcClient.sql(
                        """
                        UPDATE knowledge_index_version
                        SET status = 'FAILED',
                            error_summary = :summary
                        WHERE knowledge_base_id = :knowledgeBaseId
                          AND version = :targetIndexVersion
                          AND status = 'BUILDING'
                        """)
                .param("knowledgeBaseId", batch.knowledgeBaseId())
                .param("targetIndexVersion", batch.targetIndexVersion())
                .param("summary", summary)
                .update();
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_batch
                        SET error_summary = :summary,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :batchId
                        """)
                .param("batchId", batch.id())
                .param("summary", "%s：%s".formatted(stage, summary))
                .update();
    }

    /**
     * 创建一类 QA 检索索引。
     *
     * @param batchId 导入批次主键
     * @param targetIndexVersion 目标索引版本
     * @param embeddingModelConfigId 嵌入模型配置主键
     * @param indexType 索引类型
     * @param sourceColumn QA 文本列
     */
    private void createQaIndexes(
            long batchId,
            long targetIndexVersion,
            long embeddingModelConfigId,
            String indexType,
            String sourceColumn) {
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_chunk_index (
                            chunk_id, qa_pair_id, index_type, index_text,
                            embedding_model_config_id, index_version, text_hash
                        )
                        SELECT chunk.id, pair.id, :indexType, pair.%s,
                               :embeddingModelConfigId, :targetIndexVersion,
                               ENCODE(
                                   SHA256(CONVERT_TO(pair.%s, 'UTF8')),
                                   'hex'
                               )
                        FROM knowledge_qa_pair pair
                        JOIN knowledge_chunk chunk
                          ON chunk.id = pair.source_chunk_id
                        JOIN knowledge_document document
                          ON document.id = pair.document_id
                        WHERE document.import_batch_id = :batchId
                          AND pair.index_version = :targetIndexVersion
                        """
                                .formatted(sourceColumn, sourceColumn))
                .param("indexType", indexType)
                .param("embeddingModelConfigId", embeddingModelConfigId)
                .param("targetIndexVersion", targetIndexVersion)
                .param("batchId", batchId)
                .update();
    }

    /**
     * 锁定确认任务并校验当前工作线程仍持有租约。
     *
     * @param job 当前确认构建任务
     */
    private void lockOwnedJob(ImportJob job) {
        boolean owned = jdbcClient.sql(
                        """
                        SELECT 1
                        FROM knowledge_import_job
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
                .query(Integer.class)
                .optional()
                .isPresent();
        if (!owned) {
            throw new CancellationException("知识导入任务租约已失效");
        }
    }

    /**
     * 锁定管理员拥有的确认批次。
     *
     * @param batchId 批次主键
     * @param ownerId 管理员主键
     * @return 确认状态
     */
    private ConfirmBatchState lockOwnedBatchForConfirm(long batchId, long ownerId) {
        return jdbcClient.sql(
                        """
                        SELECT id, knowledge_base_id, status, processing_mode,
                               chunk_strategy, processing_parameters::text,
                               qa_model_config_id, preview_generation,
                               idempotency_key, expires_at,
                               parser_type, parser_service_config_id,
                               parser_fallback_policy,
                               parser_config_snapshot::text
                        FROM knowledge_import_batch
                        WHERE id = :batchId
                          AND created_by_user_id = :ownerId
                        FOR UPDATE
                        """)
                .param("batchId", batchId)
                .param("ownerId", ownerId)
                .query((resultSet, rowNumber) -> new ConfirmBatchState(
                        resultSet.getLong("id"),
                        resultSet.getLong("knowledge_base_id"),
                        resultSet.getString("status"),
                        resultSet.getString("processing_mode"),
                        resultSet.getString("chunk_strategy"),
                        resultSet.getString("processing_parameters"),
                        resultSet.getObject("qa_model_config_id", Long.class),
                        resultSet.getLong("preview_generation"),
                        resultSet.getString("idempotency_key"),
                        readInstant(resultSet, "expires_at"),
                        resultSet.getString("parser_type"),
                        resultSet.getObject("parser_service_config_id", Long.class),
                        resultSet.getString("parser_fallback_policy"),
                        resultSet.getString("parser_config_snapshot")))
                .optional()
                .orElseThrow(() -> new IllegalArgumentException("导入批次不存在"));
    }

    /**
     * 锁定知识库并预留下一个未使用的索引版本。
     *
     * @param knowledgeBaseId 知识库主键
     * @return 目标索引版本
     */
    private long reserveIndexVersion(long knowledgeBaseId) {
        boolean active = jdbcClient.sql(
                        """
                        SELECT 1
                        FROM knowledge_base
                        WHERE id = :knowledgeBaseId
                          AND status = 'ACTIVE'
                        FOR UPDATE
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .query(Integer.class)
                .optional()
                .isPresent();
        if (!active) {
            throw new IllegalStateException("知识库不存在或已归档");
        }
        return jdbcClient.sql(
                        """
                        SELECT GREATEST(
                            COALESCE((
                                SELECT active_index_version
                                FROM knowledge_base
                                WHERE id = :knowledgeBaseId
                            ), 0),
                            COALESCE((
                                SELECT MAX(version)
                                FROM knowledge_index_version
                                WHERE knowledge_base_id = :knowledgeBaseId
                            ), 0),
                            COALESCE((
                                SELECT MAX(job.index_version)
                                FROM knowledge_job job
                                JOIN knowledge_document document
                                  ON document.id = job.document_id
                                WHERE document.knowledge_base_id =
                                    :knowledgeBaseId
                            ), 0),
                            COALESCE((
                                SELECT MAX(target_index_version)
                                FROM knowledge_import_batch
                                WHERE knowledge_base_id = :knowledgeBaseId
                            ), 0)
                        ) + 1
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .query(Long.class)
                .single();
    }

    /**
     * 查询已经确认的文档和目标版本。
     *
     * @param batchId 批次主键
     * @return 原确认结果
     */
    private ConfirmationRecord findConfirmation(long batchId) {
        return jdbcClient.sql(
                        """
                        SELECT batch.id, batch.knowledge_base_id,
                               batch.target_index_version, batch.confirmed_at,
                               ARRAY_AGG(file.confirmed_document_id
                                   ORDER BY file.file_order, file.id) AS document_ids
                        FROM knowledge_import_batch batch
                        JOIN knowledge_import_file file
                          ON file.batch_id = batch.id
                        WHERE batch.id = :batchId
                          AND file.confirmed_document_id IS NOT NULL
                        GROUP BY batch.id
                        """)
                .param("batchId", batchId)
                .query((resultSet, rowNumber) -> {
                    Long[] ids = (Long[]) resultSet.getArray("document_ids").getArray();
                    return new ConfirmationRecord(
                            resultSet.getLong("id"),
                            resultSet.getLong("knowledge_base_id"),
                            resultSet.getLong("target_index_version"),
                            List.of(ids),
                            readInstant(resultSet, "confirmed_at"));
                })
                .single();
    }

    /**
     * 重复确认时重新排队尚未耗尽次数的失败构建任务。
     *
     * @param batchId 批次主键
     */
    private void requeueFailedConfirmJob(long batchId) {
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_job
                        SET status = 'PENDING',
                            stage = 'WRITING',
                            available_at = CURRENT_TIMESTAMP,
                            claimed_at = NULL,
                            lease_until = NULL,
                            heartbeat_at = NULL,
                            worker_id = NULL,
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE batch_id = :batchId
                          AND job_type = 'CONFIRM_BUILD'
                          AND status = 'FAILED'
                          AND attempt_count < 3
                        """)
                .param("batchId", batchId)
                .update();
    }

    /**
     * 放弃未确认的导入批次并清理预览数据。
     *
     * @param batchId 批次主键
     */
    @Transactional
    public void abandonBatch(long batchId) {
        ImportBatchRecord batch = lockBatch(batchId);
        requireMutable(batch);
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_batch
                        SET status = 'ABANDONED',
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :batchId
                        """)
                .param("batchId", batchId)
                .update();
        jdbcClient.sql(
                        """
                        DELETE FROM knowledge_import_preview_item
                        WHERE batch_id = :batchId
                        """)
                .param("batchId", batchId)
                .update();
        jdbcClient.sql(
                        """
                        DELETE FROM knowledge_import_job
                        WHERE batch_id = :batchId
                        """)
                .param("batchId", batchId)
                .update();
        jdbcClient.sql(
                        """
                        DELETE FROM knowledge_import_file
                        WHERE batch_id = :batchId
                        """)
                .param("batchId", batchId)
                .update();
    }

    /**
     * 查询已过期且尚未确认的批次。
     *
     * @param now 当前时间
     * @return 过期批次及其文件
     */
    public List<ExpiredBatch> findExpiredBatches(Instant now) {
        return jdbcClient.sql(
                        """
                        SELECT batch.id, file.bucket, file.object_key
                        FROM knowledge_import_batch batch
                        LEFT JOIN knowledge_import_file file ON file.batch_id = batch.id
                        WHERE batch.expires_at < :now
                          AND batch.status IN (
                              'DRAFT', 'CONFIGURED', 'PREVIEWING',
                              'PREVIEW_FAILED', 'READY'
                          )
                        ORDER BY batch.id
                        FOR UPDATE OF batch
                        """)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .query((resultSet, rowNumber) -> new ExpiredBatch(
                        resultSet.getLong("id"),
                        resultSet.getString("bucket"),
                        resultSet.getString("object_key")))
                .list();
    }

    /**
     * 将过期批次置为终态并删除其数据库暂存数据。
     *
     * @param batchId 批次主键
     */
    @Transactional
    public void markExpired(long batchId) {
        int updated = jdbcClient.sql(
                        """
                        UPDATE knowledge_import_batch
                        SET status = 'EXPIRED',
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :batchId
                          AND status IN (
                              'DRAFT', 'CONFIGURED', 'PREVIEWING',
                              'PREVIEW_FAILED', 'READY'
                          )
                        """)
                .param("batchId", batchId)
                .update();
        if (updated == 1) {
            jdbcClient.sql(
                            """
                            DELETE FROM knowledge_import_preview_item
                            WHERE batch_id = :batchId
                            """)
                    .param("batchId", batchId)
                    .update();
            jdbcClient.sql(
                            """
                            DELETE FROM knowledge_import_job
                            WHERE batch_id = :batchId
                            """)
                    .param("batchId", batchId)
                    .update();
            jdbcClient.sql(
                            """
                            DELETE FROM knowledge_import_file
                            WHERE batch_id = :batchId
                            """)
                    .param("batchId", batchId)
                    .update();
        }
    }

    /**
     * 查询批次，不检查所有者。
     *
     * @param batchId 批次主键
     * @return 批次记录
     */
    public ImportBatchRecord findBatch(long batchId) {
        return jdbcClient.sql(
                        """
                        SELECT id, knowledge_base_id, created_by_user_id, status,
                               processing_mode, chunk_strategy, processing_parameters::text,
                               qa_model_config_id, preview_generation,
                               target_index_version, error_summary, expires_at,
                               confirmed_at, created_at, updated_at,
                               parser_type, parser_service_config_id,
                               parser_fallback_policy, parser_config_snapshot::text
                        FROM knowledge_import_batch
                        WHERE id = :batchId
                        """)
                .param("batchId", batchId)
                .query(this::mapBatch)
                .optional()
                .orElseThrow(() -> new IllegalArgumentException("导入批次不存在"));
    }

    /**
     * 查询并锁定批次。
     *
     * @param batchId 批次主键
     * @return 批次记录
     */
    private ImportBatchRecord lockBatch(long batchId) {
        return jdbcClient.sql(
                        """
                        SELECT id, knowledge_base_id, created_by_user_id, status,
                               processing_mode, chunk_strategy, processing_parameters::text,
                               qa_model_config_id, preview_generation,
                               target_index_version, error_summary, expires_at,
                               confirmed_at, created_at, updated_at,
                               parser_type, parser_service_config_id,
                               parser_fallback_policy, parser_config_snapshot::text
                        FROM knowledge_import_batch
                        WHERE id = :batchId
                        FOR UPDATE
                        """)
                .param("batchId", batchId)
                .query(this::mapBatch)
                .optional()
                .orElseThrow(() -> new IllegalArgumentException("导入批次不存在"));
    }

    /**
     * 校验批次仍允许编辑。
     *
     * @param batch 批次记录
     */
    private void requireMutable(ImportBatchRecord batch) {
        if (!List.of("DRAFT", "CONFIGURED", "PREVIEW_FAILED", "READY")
                .contains(batch.status())) {
            throw new IllegalStateException("当前批次状态不允许修改");
        }
    }

    /**
     * 将批次行映射为记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 批次记录
     */
    private ImportBatchRecord mapBatch(ResultSet resultSet, int rowNumber)
            throws SQLException {
        return new ImportBatchRecord(
                resultSet.getLong("id"),
                resultSet.getLong("knowledge_base_id"),
                resultSet.getLong("created_by_user_id"),
                resultSet.getString("status"),
                resultSet.getString("processing_mode"),
                resultSet.getString("chunk_strategy"),
                resultSet.getString("processing_parameters"),
                resultSet.getObject("qa_model_config_id", Long.class),
                resultSet.getLong("preview_generation"),
                resultSet.getObject("target_index_version", Long.class),
                resultSet.getString("error_summary"),
                readInstant(resultSet, "expires_at"),
                readInstant(resultSet, "confirmed_at"),
                readInstant(resultSet, "created_at"),
                readInstant(resultSet, "updated_at"),
                resultSet.getString("parser_type"),
                resultSet.getObject("parser_service_config_id", Long.class),
                resultSet.getString("parser_fallback_policy"),
                resultSet.getString("parser_config_snapshot"));
    }

    /**
     * 将暂存文件行映射为记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 文件记录
     */
    private ImportFileRecord mapFile(ResultSet resultSet, int rowNumber)
            throws SQLException {
        return new ImportFileRecord(
                resultSet.getLong("id"),
                resultSet.getLong("batch_id"),
                resultSet.getInt("file_order"),
                resultSet.getString("file_name"),
                resultSet.getString("storage_type"),
                resultSet.getString("bucket"),
                resultSet.getString("object_key"),
                resultSet.getString("content_type"),
                resultSet.getLong("content_size"),
                resultSet.getString("content_hash"),
                resultSet.getString("validation_status"),
                resultSet.getString("preview_status"),
                resultSet.getLong("preview_generation"),
                resultSet.getInt("preview_item_count"),
                resultSet.getInt("qa_pair_count"),
                resultSet.getObject("confirmed_document_id", Long.class),
                resultSet.getString("error_summary"),
                readInstant(resultSet, "updated_at"));
    }

    /**
     * 将预览项行映射为记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 预览项记录
     */
    private PreviewItemRecord mapPreviewItem(ResultSet resultSet, int rowNumber)
            throws SQLException {
        return new PreviewItemRecord(
                resultSet.getLong("id"),
                resultSet.getLong("batch_id"),
                resultSet.getLong("file_id"),
                resultSet.getLong("generation"),
                resultSet.getString("item_type"),
                resultSet.getInt("item_number"),
                resultSet.getInt("source_chunk_number"),
                resultSet.getString("heading_path"),
                resultSet.getObject("page_number", Integer.class),
                resultSet.getObject("token_count", Integer.class),
                resultSet.getString("content"),
                resultSet.getString("question"),
                resultSet.getString("answer"),
                resultSet.getString("source_excerpt"),
                resultSet.getString("validation_status"),
                resultSet.getString("error_summary"));
    }

    /**
     * 读取数据库时间。
     *
     * @param resultSet 查询结果
     * @param columnName 列名
     * @return 时间
     */
    private Instant readInstant(ResultSet resultSet, String columnName)
            throws SQLException {
        OffsetDateTime value = resultSet.getObject(columnName, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    public record ImportBatchRecord(
            long id,
            long knowledgeBaseId,
            long ownerId,
            String status,
            String processingMode,
            String chunkStrategy,
            String processingParameters,
            Long qaModelConfigId,
            long previewGeneration,
            Long targetIndexVersion,
            String errorSummary,
            Instant expiresAt,
            Instant confirmedAt,
            Instant createdAt,
            Instant updatedAt,
            String parserType,
            Long parserServiceConfigId,
            String parserFallbackPolicy,
            String parserConfigSnapshot) {

        /**
         * 为旧调用方保留本地解析器默认构造方式。
         *
         * @param id 批次主键
         * @param knowledgeBaseId 知识库主键
         * @param ownerId 管理员主键
         * @param status 批次状态
         * @param processingMode 处理方式
         * @param chunkStrategy 分块策略
         * @param processingParameters 处理参数 JSON
         * @param qaModelConfigId QA 模型主键
         * @param previewGeneration 预览代次
         * @param targetIndexVersion 目标索引版本
         * @param errorSummary 错误摘要
         * @param expiresAt 过期时间
         * @param confirmedAt 确认时间
         * @param createdAt 创建时间
         * @param updatedAt 更新时间
         */
        public ImportBatchRecord(
                long id,
                long knowledgeBaseId,
                long ownerId,
                String status,
                String processingMode,
                String chunkStrategy,
                String processingParameters,
                Long qaModelConfigId,
                long previewGeneration,
                Long targetIndexVersion,
                String errorSummary,
                Instant expiresAt,
                Instant confirmedAt,
                Instant createdAt,
                Instant updatedAt) {
            this(
                    id,
                    knowledgeBaseId,
                    ownerId,
                    status,
                    processingMode,
                    chunkStrategy,
                    processingParameters,
                    qaModelConfigId,
                    previewGeneration,
                    targetIndexVersion,
                    errorSummary,
                    expiresAt,
                    confirmedAt,
                    createdAt,
                    updatedAt,
                    "LOCAL",
                    null,
                    "FAIL",
                    "{}");
        }
    }

    public record ImportFileRecord(
            long id,
            long batchId,
            int fileOrder,
            String fileName,
            String storageType,
            String bucket,
            String objectKey,
            String contentType,
            long contentSize,
            String contentHash,
            String validationStatus,
            String previewStatus,
            long previewGeneration,
            int previewItemCount,
            int qaPairCount,
            Long confirmedDocumentId,
            String errorSummary,
            Instant updatedAt) {
    }

    public record ImportFileStorageReference(
            long fileId,
            long batchId,
            String storageType,
            String bucket,
            String objectKey,
            Long contentSize) {
    }

    public record PreviewItemDraft(
            String itemType,
            int itemNumber,
            int sourceChunkNumber,
            String headingPath,
            Integer pageNumber,
            Integer tokenCount,
            String content,
            String question,
            String answer,
            String sourceExcerpt,
            String validationStatus,
            String errorSummary) {
    }

    public record PreviewItemRecord(
            long id,
            long batchId,
            long fileId,
            long generation,
            String itemType,
            int itemNumber,
            int sourceChunkNumber,
            String headingPath,
            Integer pageNumber,
            Integer tokenCount,
            String content,
            String question,
            String answer,
            String sourceExcerpt,
            String validationStatus,
            String errorSummary) {
    }

    public record PreviewPage(
            List<PreviewItemRecord> items,
            long total,
            int page,
            int size) {
    }

    public record ExpiredBatch(
            long batchId,
            String bucket,
            String objectKey) {
    }

    public record ConfirmationRecord(
            long batchId,
            long knowledgeBaseId,
            long targetIndexVersion,
            List<Long> documentIds,
            Instant confirmedAt) {
    }

    public record ConfirmedBuild(
            long batchId,
            long knowledgeBaseId,
            long targetIndexVersion,
            boolean alreadyActivated) {
    }

    private record ConfirmBatchState(
            long id,
            long knowledgeBaseId,
            String status,
            String processingMode,
            String chunkStrategy,
            String processingParameters,
            Long qaModelConfigId,
            long previewGeneration,
            String idempotencyKey,
            Instant expiresAt,
            String parserType,
            Long parserServiceConfigId,
            String parserFallbackPolicy,
            String parserConfigSnapshot) {
    }
}
