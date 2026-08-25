package com.haozgpt.module.knowledge.repository;

import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository.ImportJob;
import com.haozgpt.module.knowledge.repository.KnowledgeJobRepository.KnowledgeJob;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class KnowledgeIndexRepository {

    private static final Set<String> DELETION_STATUSES =
            Set.of("DELETING", "DELETE_FAILED", "DELETED");

    private final JdbcClient jdbcClient;

    /**
     * 创建知识索引仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public KnowledgeIndexRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 登记构建版本并读取新文档及当前活动文档的全部检索索引。
     *
     * @param knowledgeBaseId 知识库主键
     * @param documentId 当前处理文档主键
     * @param indexVersion 新索引版本
     * @param vectorDimension 部署级向量维度
     * @return 待向量化索引
     */
    @Transactional
    public List<IndexInput> prepareVersion(
            long knowledgeBaseId,
            long documentId,
            long indexVersion,
            int vectorDimension) {
        long modelConfigId = jdbcClient.sql(
                        """
                        SELECT embedding_model_config_id
                        FROM knowledge_base
                        WHERE id = :knowledgeBaseId
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .query(Long.class)
                .single();
        int documentCount = jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM knowledge_document
                        WHERE knowledge_base_id = :knowledgeBaseId
                          AND (
                              (
                                  processing_status = 'AVAILABLE'
                                  AND active_index_version IS NOT NULL
                              )
                              OR id = :documentId
                          )
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("documentId", documentId)
                .query(Integer.class)
                .single();
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_index_version (
                            knowledge_base_id, version, embedding_model_config_id,
                            vector_store_type, vector_dimension, status,
                            expected_document_count
                        )
                        VALUES (
                            :knowledgeBaseId, :version, :modelConfigId,
                            'PGVECTOR', :vectorDimension, 'BUILDING', :documentCount
                        )
                        ON CONFLICT (knowledge_base_id, version)
                        DO UPDATE SET
                            status = 'BUILDING',
                            error_summary = NULL
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("version", indexVersion)
                .param("modelConfigId", modelConfigId)
                .param("vectorDimension", vectorDimension)
                .param("documentCount", documentCount)
                .update();

        // ponytail: 首版上传会重嵌入当前活动分片；知识库规模上来后改为批量增量构建。
        return jdbcClient.sql(
                        """
                        SELECT chunk_index.id, chunk_index.index_text,
                               base.embedding_model_config_id
                        FROM knowledge_chunk_index chunk_index
                        JOIN knowledge_chunk chunk ON chunk.id = chunk_index.chunk_id
                        JOIN knowledge_document document ON document.id = chunk.document_id
                        JOIN knowledge_base base ON base.id = document.knowledge_base_id
                        WHERE document.knowledge_base_id = :knowledgeBaseId
                          AND (
                              (document.id = :documentId
                               AND chunk.index_version = :indexVersion)
                              OR
                              (document.id <> :documentId
                               AND document.processing_status = 'AVAILABLE'
                               AND chunk.index_version = document.active_index_version)
                          )
                        ORDER BY chunk_index.id
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("documentId", documentId)
                .param("indexVersion", indexVersion)
                .query((resultSet, rowNumber) -> new IndexInput(
                        resultSet.getLong("id"),
                        resultSet.getString("index_text"),
                        resultSet.getLong("embedding_model_config_id")))
                .list();
    }

    /**
     * 校验任务领取权后登记构建版本并读取待向量化索引。
     *
     * @param job 当前任务租约
     * @param knowledgeBaseId 知识库主键
     * @param documentId 当前处理文档主键
     * @param indexVersion 新索引版本
     * @param vectorDimension 部署级向量维度
     * @return 待向量化索引
     */
    @Transactional
    public List<IndexInput> prepareVersion(
            KnowledgeJob job,
            long knowledgeBaseId,
            long documentId,
            long indexVersion,
            int vectorDimension) {
        lockOwnedJob(job);
        return prepareVersion(
                knowledgeBaseId,
                documentId,
                indexVersion,
                vectorDimension);
    }

    /**
     * 登记整批导入版本并读取新批次和当前活动文档的全部检索索引。
     *
     * @param job 当前导入任务租约
     * @param batchId 导入批次主键
     * @param knowledgeBaseId 知识库主键
     * @param indexVersion 目标索引版本
     * @param vectorDimension 部署级向量维度
     * @return 待向量化索引
     */
    @Transactional
    public List<IndexInput> prepareImportVersion(
            ImportJob job,
            long batchId,
            long knowledgeBaseId,
            long indexVersion,
            int vectorDimension) {
        lockOwnedImportJob(job);
        long modelConfigId = jdbcClient.sql(
                        """
                        SELECT embedding_model_config_id
                        FROM knowledge_base
                        WHERE id = :knowledgeBaseId
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .query(Long.class)
                .single();
        int documentCount = jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM knowledge_document
                        WHERE knowledge_base_id = :knowledgeBaseId
                          AND (
                              import_batch_id = :batchId
                              OR (
                                  import_batch_id IS DISTINCT FROM :batchId
                                  AND processing_status = 'AVAILABLE'
                                  AND active_index_version IS NOT NULL
                              )
                          )
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("batchId", batchId)
                .query(Integer.class)
                .single();
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_index_version (
                            knowledge_base_id, version, embedding_model_config_id,
                            vector_store_type, vector_dimension, status,
                            expected_document_count
                        )
                        VALUES (
                            :knowledgeBaseId, :version, :modelConfigId,
                            'PGVECTOR', :vectorDimension, 'BUILDING',
                            :documentCount
                        )
                        ON CONFLICT (knowledge_base_id, version)
                        DO UPDATE SET
                            embedding_model_config_id = EXCLUDED.embedding_model_config_id,
                            vector_dimension = EXCLUDED.vector_dimension,
                            expected_document_count = EXCLUDED.expected_document_count,
                            status = 'BUILDING',
                            error_summary = NULL,
                            activated_at = NULL
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("version", indexVersion)
                .param("modelConfigId", modelConfigId)
                .param("vectorDimension", vectorDimension)
                .param("documentCount", documentCount)
                .update();
        return jdbcClient.sql(
                        """
                        SELECT chunk_index.id, chunk_index.index_text,
                               :modelConfigId AS embedding_model_config_id
                        FROM knowledge_chunk_index chunk_index
                        JOIN knowledge_chunk chunk
                          ON chunk.id = chunk_index.chunk_id
                        JOIN knowledge_document document
                          ON document.id = chunk.document_id
                        WHERE document.knowledge_base_id = :knowledgeBaseId
                          AND (
                              (
                                  document.import_batch_id = :batchId
                                  AND chunk.index_version = :version
                              )
                              OR (
                                  document.import_batch_id IS DISTINCT FROM :batchId
                                  AND document.processing_status = 'AVAILABLE'
                                  AND chunk.index_version =
                                      document.active_index_version
                              )
                          )
                        ORDER BY chunk_index.id
                        """)
                .param("modelConfigId", modelConfigId)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("batchId", batchId)
                .param("version", indexVersion)
                .query((resultSet, rowNumber) -> new IndexInput(
                        resultSet.getLong("id"),
                        resultSet.getString("index_text"),
                        resultSet.getLong("embedding_model_config_id")))
                .list();
    }

    /**
     * 登记模型重建版本并读取当前活动文档的全部检索索引。
     *
     * @param knowledgeBaseId 知识库主键
     * @param indexVersion 新索引版本
     * @param targetModelConfigId 目标嵌入模型配置主键
     * @param vectorDimension 部署级向量维度
     * @return 待使用目标模型向量化的索引
     */
    @Transactional
    public List<IndexInput> prepareRebuildVersion(
            long knowledgeBaseId,
            long indexVersion,
            long targetModelConfigId,
            int vectorDimension) {
        int documentCount = jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM knowledge_document
                        WHERE knowledge_base_id = :knowledgeBaseId
                          AND processing_status = 'AVAILABLE'
                          AND active_index_version IS NOT NULL
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .query(Integer.class)
                .single();
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_index_version (
                            knowledge_base_id, version, embedding_model_config_id,
                            vector_store_type, vector_dimension, status,
                            expected_document_count
                        )
                        VALUES (
                            :knowledgeBaseId, :version, :targetModelConfigId,
                            'PGVECTOR', :vectorDimension, 'BUILDING', :documentCount
                        )
                        ON CONFLICT (knowledge_base_id, version)
                        DO UPDATE SET
                            embedding_model_config_id = :targetModelConfigId,
                            status = 'BUILDING',
                            error_summary = NULL
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("version", indexVersion)
                .param("targetModelConfigId", targetModelConfigId)
                .param("vectorDimension", vectorDimension)
                .param("documentCount", documentCount)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_chunk (
                            document_id, index_version, heading_path, content,
                            position, token_count, content_hash
                        )
                        SELECT source.document_id, :version, source.heading_path,
                               source.content, source.position, source.token_count,
                               source.content_hash
                        FROM knowledge_chunk source
                        JOIN knowledge_document document
                          ON document.id = source.document_id
                        WHERE document.knowledge_base_id = :knowledgeBaseId
                          AND document.processing_status = 'AVAILABLE'
                          AND source.index_version = document.active_index_version
                        ON CONFLICT (document_id, index_version, position)
                        DO UPDATE SET
                            heading_path = EXCLUDED.heading_path,
                            content = EXCLUDED.content,
                            token_count = EXCLUDED.token_count,
                            content_hash = EXCLUDED.content_hash
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("version", indexVersion)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_chunk_index (
                            chunk_id, index_type, index_text,
                            embedding_model_config_id, index_version, text_hash
                        )
                        SELECT rebuilt.id, source_index.index_type,
                               source_index.index_text, :targetModelConfigId,
                               :version, source_index.text_hash
                        FROM knowledge_chunk source
                        JOIN knowledge_document document
                          ON document.id = source.document_id
                        JOIN knowledge_chunk_index source_index
                          ON source_index.chunk_id = source.id
                        JOIN knowledge_chunk rebuilt
                          ON rebuilt.document_id = source.document_id
                         AND rebuilt.position = source.position
                         AND rebuilt.index_version = :version
                        WHERE document.knowledge_base_id = :knowledgeBaseId
                          AND document.processing_status = 'AVAILABLE'
                          AND source.index_version = document.active_index_version
                          AND source_index.qa_pair_id IS NULL
                        ON CONFLICT (chunk_id, index_type)
                            WHERE qa_pair_id IS NULL
                        DO UPDATE SET
                            index_text = EXCLUDED.index_text,
                            embedding_model_config_id =
                                EXCLUDED.embedding_model_config_id,
                            index_version = EXCLUDED.index_version,
                            text_hash = EXCLUDED.text_hash
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("version", indexVersion)
                .param("targetModelConfigId", targetModelConfigId)
                .update();
        jdbcClient.sql(
                        """
                        DELETE FROM knowledge_chunk rebuilt
                        USING knowledge_document document
                        WHERE rebuilt.document_id = document.id
                          AND rebuilt.index_version = :version
                          AND document.knowledge_base_id = :knowledgeBaseId
                          AND document.processing_status <> 'AVAILABLE'
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("version", indexVersion)
                .update();
        return jdbcClient.sql(
                        """
                        SELECT chunk_index.id, chunk_index.index_text
                        FROM knowledge_chunk_index chunk_index
                        JOIN knowledge_chunk chunk ON chunk.id = chunk_index.chunk_id
                        JOIN knowledge_document document ON document.id = chunk.document_id
                        WHERE document.knowledge_base_id = :knowledgeBaseId
                          AND chunk.index_version = :version
                          AND document.processing_status = 'AVAILABLE'
                        ORDER BY chunk_index.id
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("version", indexVersion)
                .query((resultSet, rowNumber) -> new IndexInput(
                        resultSet.getLong("id"),
                        resultSet.getString("index_text"),
                        targetModelConfigId))
                .list();
    }

    /**
     * 校验任务领取权后登记模型重建版本并读取待向量化索引。
     *
     * @param job 当前任务租约
     * @param knowledgeBaseId 知识库主键
     * @param indexVersion 新索引版本
     * @param targetModelConfigId 目标嵌入模型配置主键
     * @param vectorDimension 部署级向量维度
     * @return 待使用目标模型向量化的索引
     */
    @Transactional
    public List<IndexInput> prepareRebuildVersion(
            KnowledgeJob job,
            long knowledgeBaseId,
            long indexVersion,
            long targetModelConfigId,
            int vectorDimension) {
        lockOwnedJob(job);
        return prepareRebuildVersion(
                knowledgeBaseId,
                indexVersion,
                targetModelConfigId,
                vectorDimension);
    }

    /**
     * 校验任务租约并锁定向量对应文档后执行写入，避免删除状态提交后重新产生向量。
     *
     * @param job 当前任务租约
     * @param recordIds 待写入的检索索引主键
     * @param action 向量存储写入动作
     */
    @Transactional
    public void executeVectorWrite(
            KnowledgeJob job,
            List<Long> recordIds,
            Runnable action) {
        lockOwnedJob(job);
        if (recordIds.isEmpty()) {
            throw new CancellationException("知识索引记录已失效");
        }
        List<VectorWriteState> states = jdbcClient.sql(
                        """
                        SELECT chunk_index.id, document.processing_status
                        FROM knowledge_chunk_index chunk_index
                        JOIN knowledge_chunk chunk ON chunk.id = chunk_index.chunk_id
                        JOIN knowledge_document document ON document.id = chunk.document_id
                        WHERE chunk_index.id IN (:recordIds)
                        ORDER BY chunk_index.id
                        FOR SHARE OF document
                        """)
                .param("recordIds", recordIds)
                .query((resultSet, rowNumber) -> new VectorWriteState(
                        resultSet.getLong("id"),
                        resultSet.getString("processing_status")))
                .list();
        Set<Long> expectedRecordIds = Set.copyOf(recordIds);
        Set<Long> actualRecordIds = states.stream()
                .map(VectorWriteState::recordId)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        boolean deleting = states.stream()
                .map(VectorWriteState::processingStatus)
                .anyMatch(DELETION_STATUSES::contains);
        if (recordIds.size() != expectedRecordIds.size()
                || !actualRecordIds.equals(expectedRecordIds)
                || deleting) {
            throw new CancellationException("知识文档状态已不允许写入向量");
        }
        action.run();
    }

    /**
     * 校验导入任务租约和文档状态后执行整批向量写入。
     *
     * @param job 当前导入任务租约
     * @param recordIds 待写入的检索索引主键
     * @param action 向量存储写入动作
     */
    @Transactional
    public void executeImportVectorWrite(
            ImportJob job,
            List<Long> recordIds,
            Runnable action) {
        lockOwnedImportJob(job);
        if (recordIds.isEmpty()) {
            throw new CancellationException("知识索引记录已失效");
        }
        List<VectorWriteState> states = jdbcClient.sql(
                        """
                        SELECT chunk_index.id, document.processing_status
                        FROM knowledge_chunk_index chunk_index
                        JOIN knowledge_chunk chunk
                          ON chunk.id = chunk_index.chunk_id
                        JOIN knowledge_document document
                          ON document.id = chunk.document_id
                        WHERE chunk_index.id IN (:recordIds)
                        ORDER BY chunk_index.id
                        FOR SHARE OF document
                        """)
                .param("recordIds", recordIds)
                .query((resultSet, rowNumber) -> new VectorWriteState(
                        resultSet.getLong("id"),
                        resultSet.getString("processing_status")))
                .list();
        Set<Long> expectedRecordIds = Set.copyOf(recordIds);
        Set<Long> actualRecordIds = states.stream()
                .map(VectorWriteState::recordId)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        boolean deleting = states.stream()
                .map(VectorWriteState::processingStatus)
                .anyMatch(DELETION_STATUSES::contains);
        if (recordIds.size() != expectedRecordIds.size()
                || !actualRecordIds.equals(expectedRecordIds)
                || deleting) {
            throw new CancellationException("知识文档状态已不允许写入向量");
        }
        action.run();
    }

    /**
     * 原子切换知识库活动索引，并仅激活本版本新生成的文档分片。
     *
     * @param knowledgeBaseId 知识库主键
     * @param indexVersion 索引版本
     */
    @Transactional
    public void activateVersion(long knowledgeBaseId, long indexVersion) {
        activateVersionUnchecked(knowledgeBaseId, indexVersion);
    }

    /**
     * 校验任务领取权后原子切换知识库活动索引。
     *
     * @param knowledgeBaseId 知识库主键
     * @param indexVersion 索引版本
     * @param job 当前任务租约
     */
    @Transactional
    public void activateVersion(
            long knowledgeBaseId,
            long indexVersion,
            KnowledgeJob job) {
        lockOwnedJob(job);
        activateVersionUnchecked(knowledgeBaseId, indexVersion);
        completeOwnedJob(job);
    }

    /**
     * 校验导入任务租约后原子激活整批索引版本。
     *
     * @param knowledgeBaseId 知识库主键
     * @param indexVersion 目标索引版本
     * @param job 当前导入任务租约
     */
    @Transactional
    public void activateImportVersion(
            long knowledgeBaseId,
            long indexVersion,
            ImportJob job) {
        lockOwnedImportJob(job);
        activateVersionUnchecked(knowledgeBaseId, indexVersion);
    }

    /**
     * 执行知识库活动索引切换。
     *
     * @param knowledgeBaseId 知识库主键
     * @param indexVersion 索引版本
     */
    private void activateVersionUnchecked(long knowledgeBaseId, long indexVersion) {
        jdbcClient.sql(
                        """
                        UPDATE knowledge_index_version
                        SET status = 'SUPERSEDED'
                        WHERE knowledge_base_id = :knowledgeBaseId
                          AND status = 'ACTIVE'
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .update();
        int activated = jdbcClient.sql(
                        """
                        UPDATE knowledge_index_version
                        SET status = 'ACTIVE',
                            activated_at = CURRENT_TIMESTAMP,
                            error_summary = NULL
                        WHERE knowledge_base_id = :knowledgeBaseId
                          AND version = :version
                          AND status = 'BUILDING'
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("version", indexVersion)
                .update();
        if (activated != 1) {
            throw new IllegalStateException("知识索引版本无法激活");
        }
        jdbcClient.sql(
                        """
                        UPDATE knowledge_base
                        SET active_index_version = :version,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :knowledgeBaseId
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("version", indexVersion)
                .update();
        jdbcClient.sql(
                        """
                        UPDATE knowledge_document document
                        SET processing_status = 'AVAILABLE',
                            active_index_version = :version,
                            failed_stage = NULL,
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE document.knowledge_base_id = :knowledgeBaseId
                          AND document.processing_status NOT IN (
                              'DELETING', 'DELETE_FAILED', 'DELETED'
                          )
                          AND EXISTS (
                              SELECT 1
                              FROM knowledge_chunk chunk
                              WHERE chunk.document_id = document.id
                                AND chunk.index_version = :version
                          )
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("version", indexVersion)
                .update();
    }

    /**
     * 原子激活模型重建版本，并在成功后切换知识库模型绑定。
     *
     * @param knowledgeBaseId 知识库主键
     * @param indexVersion 新索引版本
     * @param targetModelConfigId 目标嵌入模型配置主键
     */
    @Transactional
    public void activateRebuildVersion(
            long knowledgeBaseId,
            long indexVersion,
            long targetModelConfigId) {
        activateRebuildVersionUnchecked(
                knowledgeBaseId,
                indexVersion,
                targetModelConfigId);
    }

    /**
     * 校验任务领取权后原子激活模型重建版本。
     *
     * @param knowledgeBaseId 知识库主键
     * @param indexVersion 新索引版本
     * @param targetModelConfigId 目标嵌入模型配置主键
     * @param job 当前任务租约
     */
    @Transactional
    public void activateRebuildVersion(
            long knowledgeBaseId,
            long indexVersion,
            long targetModelConfigId,
            KnowledgeJob job) {
        lockOwnedJob(job);
        activateRebuildVersionUnchecked(
                knowledgeBaseId,
                indexVersion,
                targetModelConfigId);
        completeOwnedJob(job);
    }

    /**
     * 执行模型重建版本激活和模型切换。
     *
     * @param knowledgeBaseId 知识库主键
     * @param indexVersion 新索引版本
     * @param targetModelConfigId 目标嵌入模型配置主键
     */
    private void activateRebuildVersionUnchecked(
            long knowledgeBaseId,
            long indexVersion,
            long targetModelConfigId) {
        jdbcClient.sql(
                        """
                        UPDATE knowledge_index_version
                        SET status = 'SUPERSEDED'
                        WHERE knowledge_base_id = :knowledgeBaseId
                          AND status = 'ACTIVE'
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .update();
        int activated = jdbcClient.sql(
                        """
                        UPDATE knowledge_index_version
                        SET status = 'ACTIVE',
                            activated_at = CURRENT_TIMESTAMP,
                            error_summary = NULL
                        WHERE knowledge_base_id = :knowledgeBaseId
                          AND version = :version
                          AND embedding_model_config_id = :targetModelConfigId
                          AND status = 'BUILDING'
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("version", indexVersion)
                .param("targetModelConfigId", targetModelConfigId)
                .update();
        if (activated != 1) {
            throw new IllegalStateException("知识索引重建版本无法激活");
        }
        int switched = jdbcClient.sql(
                        """
                        UPDATE knowledge_base
                        SET embedding_model_config_id = :targetModelConfigId,
                            active_index_version = :version,
                            pending_embedding_model_config_id = NULL,
                            embedding_rebuild_status = 'IDLE',
                            embedding_rebuild_error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :knowledgeBaseId
                          AND pending_embedding_model_config_id = :targetModelConfigId
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("version", indexVersion)
                .param("targetModelConfigId", targetModelConfigId)
                .update();
        if (switched != 1) {
            throw new IllegalStateException("知识库嵌入模型绑定无法切换");
        }
        jdbcClient.sql(
                        """
                        UPDATE knowledge_document
                        SET active_index_version = :version,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE knowledge_base_id = :knowledgeBaseId
                          AND processing_status = 'AVAILABLE'
                          AND active_index_version IS NOT NULL
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("version", indexVersion)
                .update();
    }

    /**
     * 锁定并校验当前任务领取者，防止过期工作线程提交索引切换。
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
     * 锁定并校验当前导入任务领取者。
     *
     * @param job 当前导入任务租约
     */
    private void lockOwnedImportJob(ImportJob job) {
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
     * 在索引切换事务中同步完成当前任务。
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
     * 查询多个知识库已激活且可检索的索引版本。
     *
     * @param knowledgeBaseIds 知识库主键
     * @return 活动索引
     */
    public List<ActiveIndex> findActiveIndexes(List<Long> knowledgeBaseIds) {
        return jdbcClient.sql(
                        """
                        SELECT knowledge_base_id, version, embedding_model_config_id
                        FROM knowledge_index_version
                        WHERE status = 'ACTIVE'
                          AND knowledge_base_id IN (:knowledgeBaseIds)
                        ORDER BY knowledge_base_id
                        """)
                .param("knowledgeBaseIds", knowledgeBaseIds)
                .query((resultSet, rowNumber) -> new ActiveIndex(
                        resultSet.getLong("knowledge_base_id"),
                        resultSet.getLong("version"),
                        resultSet.getLong("embedding_model_config_id")))
                .list();
    }

    /**
     * 将向量记录主键映射回原始分片。
     *
     * @param recordIds 向量记录主键
     * @return 索引与分片映射
     */
    public List<IndexReference> mapSemanticCandidates(List<Long> recordIds) {
        if (recordIds.isEmpty()) {
            return List.of();
        }
        return jdbcClient.sql(
                        """
                        SELECT chunk_index.id, chunk_index.chunk_id
                        FROM knowledge_chunk_index chunk_index
                        JOIN knowledge_chunk chunk ON chunk.id = chunk_index.chunk_id
                        JOIN knowledge_document document ON document.id = chunk.document_id
                        WHERE chunk_index.id IN (:recordIds)
                          AND document.processing_status = 'AVAILABLE'
                        """)
                .param("recordIds", recordIds)
                .query((resultSet, rowNumber) -> new IndexReference(
                        resultSet.getLong("id"),
                        resultSet.getLong("chunk_id")))
                .list();
    }

    /**
     * 使用 pg_trgm 对当前文档活动分片执行字面召回。
     *
     * @param knowledgeBaseIds 知识库主键
     * @param query 查询文本
     * @param limit 候选上限
     * @return 按分片合并的关键词候选
     */
    public List<ChunkCandidate> searchKeyword(
            List<Long> knowledgeBaseIds,
            String query,
            int limit) {
        return searchKeyword(
                knowledgeBaseIds,
                query,
                limit,
                List.of(),
                List.of());
    }

    /**
     * 使用 pg_trgm 在指定文档范围内执行字面召回。
     *
     * @param knowledgeBaseIds 知识库主键
     * @param query 查询文本
     * @param limit 候选上限
     * @param documentIds 可选文档主键
     * @param fileNames 可选文件名
     * @return 按分片合并的关键词候选
     */
    public List<ChunkCandidate> searchKeyword(
            List<Long> knowledgeBaseIds,
            String query,
            int limit,
            List<Long> documentIds,
            List<String> fileNames) {
        StringBuilder sql = new StringBuilder(
                """
                SELECT chunk.id AS chunk_id,
                       MAX(similarity(chunk_index.index_text, :query)) AS score
                FROM knowledge_chunk_index chunk_index
                JOIN knowledge_chunk chunk ON chunk.id = chunk_index.chunk_id
                JOIN knowledge_document document ON document.id = chunk.document_id
                WHERE document.knowledge_base_id IN (:knowledgeBaseIds)
                  AND document.processing_status = 'AVAILABLE'
                  AND chunk.index_version = document.active_index_version
                """);
        if (documentIds != null && !documentIds.isEmpty()) {
            sql.append("  AND document.id IN (:documentIds)\n");
        }
        if (fileNames != null && !fileNames.isEmpty()) {
            sql.append("  AND document.file_name IN (:fileNames)\n");
        }
        sql.append(
                """
                GROUP BY chunk.id
                ORDER BY score DESC, chunk.id
                LIMIT :limit
                """);
        JdbcClient.StatementSpec statement = jdbcClient.sql(sql.toString())
                .param("knowledgeBaseIds", knowledgeBaseIds)
                .param("query", query)
                .param("limit", limit);
        if (documentIds != null && !documentIds.isEmpty()) {
            statement = statement.param("documentIds", documentIds);
        }
        if (fileNames != null && !fileNames.isEmpty()) {
            statement = statement.param("fileNames", fileNames);
        }
        return statement
                .query((resultSet, rowNumber) -> new ChunkCandidate(
                        resultSet.getLong("chunk_id"),
                        resultSet.getDouble("score")))
                .list();
    }

    /**
     * 查询指定知识库和索引版本内满足文档过滤的向量记录主键。
     *
     * @param knowledgeBaseId 知识库主键
     * @param indexVersion 活动索引版本
     * @param documentIds 可选文档主键
     * @param fileNames 可选文件名
     * @return 允许参与语义检索的索引记录主键
     */
    public List<Long> findFilterRecordIds(
            long knowledgeBaseId,
            long indexVersion,
            List<Long> documentIds,
            List<String> fileNames) {
        StringBuilder sql = new StringBuilder(
                """
                SELECT chunk_index.id
                FROM knowledge_chunk_index chunk_index
                JOIN knowledge_chunk chunk ON chunk.id = chunk_index.chunk_id
                JOIN knowledge_document document ON document.id = chunk.document_id
                WHERE document.knowledge_base_id = :knowledgeBaseId
                  AND document.processing_status = 'AVAILABLE'
                  AND chunk.index_version = :indexVersion
                """);
        if (documentIds != null && !documentIds.isEmpty()) {
            sql.append("  AND document.id IN (:documentIds)\n");
        }
        if (fileNames != null && !fileNames.isEmpty()) {
            sql.append("  AND document.file_name IN (:fileNames)\n");
        }
        sql.append("ORDER BY chunk_index.id\n");
        JdbcClient.StatementSpec statement = jdbcClient.sql(sql.toString())
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("indexVersion", indexVersion);
        if (documentIds != null && !documentIds.isEmpty()) {
            statement = statement.param("documentIds", documentIds);
        }
        if (fileNames != null && !fileNames.isEmpty()) {
            statement = statement.param("fileNames", fileNames);
        }
        return statement.query(Long.class).list();
    }

    /**
     * 批量读取最终候选的引用正文与定位信息。
     *
     * @param chunkIds 分片主键
     * @return 分片详情
     */
    public List<ChunkDetail> findChunkDetails(List<Long> chunkIds) {
        if (chunkIds.isEmpty()) {
            return List.of();
        }
        return jdbcClient.sql(
                        """
                        SELECT chunk.id, document.id AS document_id,
                               document.knowledge_base_id, document.file_name,
                               chunk.heading_path, chunk.content, chunk.position,
                               chunk.token_count, chunk.index_version,
                               chunk.page_number
                        FROM knowledge_chunk chunk
                        JOIN knowledge_document document ON document.id = chunk.document_id
                        WHERE chunk.id IN (:chunkIds)
                          AND document.processing_status = 'AVAILABLE'
                        """)
                .param("chunkIds", chunkIds)
                .query(this::mapChunkDetail)
                .list();
    }

    /**
     * 映射引用分片详情。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 分片详情
     */
    private ChunkDetail mapChunkDetail(ResultSet resultSet, int rowNumber) throws SQLException {
        return new ChunkDetail(
                resultSet.getLong("id"),
                resultSet.getLong("document_id"),
                resultSet.getLong("knowledge_base_id"),
                resultSet.getString("file_name"),
                resultSet.getString("heading_path"),
                resultSet.getString("content"),
                resultSet.getInt("position"),
                resultSet.getInt("token_count"),
                resultSet.getLong("index_version"),
                resultSet.getObject("page_number", Integer.class));
    }

    public record IndexInput(long recordId, String text, long modelConfigId) {
    }

    private record VectorWriteState(long recordId, String processingStatus) {
    }

    public record ActiveIndex(
            long knowledgeBaseId,
            long indexVersion,
            long modelConfigId) {
    }

    public record IndexReference(long recordId, long chunkId) {
    }

    public record ChunkCandidate(long chunkId, double score) {
    }

    public record ChunkDetail(
            long chunkId,
            long documentId,
            long knowledgeBaseId,
            String documentName,
            String headingPath,
            String content,
            int position,
            int tokenCount,
            long indexVersion,
            Integer pageNumber) {

        /**
         * 兼容未携带知识库主键的旧调用方。
         *
         * @param chunkId 分片主键
         * @param documentId 文档主键
         * @param documentName 文档名称
         * @param headingPath 标题路径
         * @param content 分片正文
         * @param position 分片位置
         * @param tokenCount Token 数
         * @param indexVersion 索引版本
         * @param pageNumber 可选 PDF 页码
         */
        public ChunkDetail(
                long chunkId,
                long documentId,
                String documentName,
                String headingPath,
                String content,
                int position,
                int tokenCount,
                long indexVersion,
                Integer pageNumber) {
            this(
                    chunkId,
                    documentId,
                    0L,
                    documentName,
                    headingPath,
                    content,
                    position,
                    tokenCount,
                    indexVersion,
                    pageNumber);
        }

        /**
         * 兼容未记录 PDF 页码的旧调用方。
         *
         * @param chunkId 分片主键
         * @param documentId 文档主键
         * @param documentName 文档名称
         * @param headingPath 标题路径
         * @param content 分片正文
         * @param position 分片位置
         * @param tokenCount Token 数
         * @param indexVersion 索引版本
         */
        public ChunkDetail(
                long chunkId,
                long documentId,
                String documentName,
                String headingPath,
                String content,
                int position,
                int tokenCount,
                long indexVersion) {
            this(
                    chunkId,
                    documentId,
                    0L,
                    documentName,
                    headingPath,
                    content,
                    position,
                    tokenCount,
                    indexVersion,
                    null);
        }
    }
}
