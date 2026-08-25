package com.haozgpt.module.knowledge.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.haozgpt.module.knowledge.document.DocumentChunk;
import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeJobRepository.KnowledgeJob;
import com.haozgpt.module.knowledge.service.KnowledgeIndexService;
import com.haozgpt.module.knowledge.service.KnowledgeModelInvoker;
import com.haozgpt.vector.adapter.pgvector.PgVectorStore;
import com.haozgpt.vector.core.model.VectorRecord;
import com.haozgpt.vector.core.port.VectorStore;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class KnowledgeIndexRepositoryTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:0.8.6-pg17"));
    private static final Path MIGRATION_DIRECTORY =
            Path.of(System.getProperty("basedir"), "..", "..", "..", "db", "migration")
                    .toAbsolutePath()
                    .normalize();
    private static JdbcClient jdbcClient;
    private static KnowledgeRepository knowledgeRepository;
    private static KnowledgeIndexRepository indexRepository;
    private static VectorStore vectorStore;

    /**
     * 执行知识索引相关迁移并准备一份真实知识分片。
     */
    @BeforeAll
    static void prepareDatabase() throws Exception {
        POSTGRES.start();
        DataSource dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(),
                POSTGRES.getPassword());
        jdbcClient = JdbcClient.create(dataSource);
        try (var connection = dataSource.getConnection()) {
            for (String migration : List.of(
                    "V1__create_system_foundation.sql",
                    "V2__create_knowledge_processing.sql",
                    "V3__create_knowledge_vector_index.sql",
                    "V4__create_agent_draft.sql",
                    "V5__create_agent_tool_skill.sql",
                    "V6__create_agent_execution.sql",
                    "V7__create_agent_publication.sql",
                    "V8__create_agent_conversation.sql",
                    "V9__support_embedding_model_rebuild.sql",
                    "V10__create_platform_experience_support.sql",
                    "V11__add_conversation_agent_and_knowledge_import.sql",
                    "V12__add_agent_orchestration_and_tool_audit.sql",
                    "V13__add_channels_and_open_platform.sql",
                    "V14__add_quality_evaluation_and_customer_service.sql",
                    "V15__add_operations_storage_and_archive.sql")) {
                String sql = Files.readString(
                                MIGRATION_DIRECTORY.resolve(migration),
                                StandardCharsets.UTF_8)
                        .replace("${vectorDimension}", "1024");
                ScriptUtils.executeSqlScript(
                        connection,
                        new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8)));
            }
        }
        long providerId = jdbcClient.sql(
                        """
                        INSERT INTO sys_ai_provider (
                            name, provider_type, base_url, encrypted_api_key,
                            extension_config, status
                        )
                        VALUES (
                            '测试供应商', 'OPENAI_COMPATIBLE', 'http://localhost',
                            'encrypted', '{}'::jsonb, 'ENABLED'
                        )
                        RETURNING id
                        """)
                .query(Long.class)
                .single();
        long modelId = jdbcClient.sql(
                        """
                        INSERT INTO sys_model_config (
                            provider_id, name, capability, model_name,
                            embedding_dimension, status
                        )
                        VALUES (
                            :providerId, '测试向量模型', 'EMBEDDING',
                            'embedding-test', 1024, 'ENABLED'
                        )
                        RETURNING id
                        """)
                .param("providerId", providerId)
                .query(Long.class)
                .single();
        long knowledgeBaseId = jdbcClient.sql(
                        """
                        INSERT INTO knowledge_base (
                            name, embedding_model_config_id
                        )
                        VALUES ('产品知识', :modelId)
                        RETURNING id
                        """)
                .param("modelId", modelId)
                .query(Long.class)
                .single();
        long documentId = jdbcClient.sql(
                        """
                        INSERT INTO knowledge_document (
                            knowledge_base_id, file_name, storage_type, bucket,
                            object_key, content_type, content_size, processing_status
                        )
                        VALUES (
                            :knowledgeBaseId, 'guide.md', 'MINIO', 'knowledge',
                            'knowledge/test', 'text/markdown', 20, 'INDEXING'
                        )
                        RETURNING id
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .query(Long.class)
                .single();
        knowledgeRepository = new KnowledgeRepository(jdbcClient);
        knowledgeRepository.replaceChunks(
                documentId,
                1L,
                List.of(new DocumentChunk(
                        0,
                        "故障排查",
                        "错误码 E1001 表示连接失败。",
                        12)));
        indexRepository = new KnowledgeIndexRepository(jdbcClient);
        vectorStore = new PgVectorStore(new JdbcTemplate(dataSource), 1024);
    }

    /**
     * 验证新版本可原子激活，关键词召回和分片回查均读取活动数据。
     */
    @Test
    void activatesVersionAndRetrievesKeywordCitation() {
        long knowledgeBaseId = jdbcClient.sql("SELECT id FROM knowledge_base")
                .query(Long.class)
                .single();
        long documentId = jdbcClient.sql(
                        """
                        SELECT id
                        FROM knowledge_document
                        WHERE object_key = 'knowledge/test'
                        """)
                .query(Long.class)
                .single();

        var inputs = indexRepository.prepareVersion(knowledgeBaseId, documentId, 1L, 1024);
        indexRepository.activateVersion(knowledgeBaseId, 1L);
        var keyword = indexRepository.searchKeyword(
                List.of(knowledgeBaseId),
                "E1001",
                30);
        var details = indexRepository.findChunkDetails(
                keyword.stream().map(KnowledgeIndexRepository.ChunkCandidate::chunkId).toList());

        assertThat(inputs).hasSize(2);
        assertThat(inputs).extracting(KnowledgeIndexRepository.IndexInput::text)
                .containsExactly("错误码 E1001 表示连接失败。", "故障排查");
        assertThat(keyword).hasSize(1);
        assertThat(keyword.getFirst().score()).isPositive();
        assertThat(details).singleElement().satisfies(detail -> {
            assertThat(detail.documentName()).isEqualTo("guide.md");
            assertThat(detail.headingPath()).isEqualTo("故障排查");
            assertThat(detail.indexVersion()).isEqualTo(1L);
        });
        assertThat(jdbcClient.sql(
                                """
                                SELECT active_index_version
                                FROM knowledge_base
                                WHERE id = :knowledgeBaseId
                                """)
                        .param("knowledgeBaseId", knowledgeBaseId)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        assertThat(jdbcClient.sql(
                                """
                                SELECT processing_status
                                FROM knowledge_document
                                WHERE id = :documentId
                                """)
                        .param("documentId", documentId)
                        .query(String.class)
                        .single())
                .isEqualTo("AVAILABLE");
    }

    /**
     * 验证文档任务在向量写入后重领时保留检索索引主键，不产生孤立向量。
     */
    @Test
    void keepsVectorRecordMappedWhenDocumentRetryReplacesChunks() {
        long knowledgeBaseId = jdbcClient.sql("SELECT id FROM knowledge_base")
                .query(Long.class)
                .single();
        long documentId = jdbcClient.sql(
                        """
                        INSERT INTO knowledge_document (
                            knowledge_base_id, file_name, storage_type, bucket,
                            object_key, content_type, content_size, processing_status
                        )
                        VALUES (
                            :knowledgeBaseId, 'retry.md', 'MINIO', 'knowledge',
                            'knowledge/retry-idempotency', 'text/markdown', 20,
                            'INDEXING'
                        )
                        RETURNING id
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .query(Long.class)
                .single();
        knowledgeRepository.replaceChunks(
                documentId,
                20L,
                List.of(new DocumentChunk(0, "重试", "第一次内容", 6)));
        long originalIndexId = findContentIndexId(documentId, 20L);
        vectorStore.upsert(List.of(new VectorRecord(
                "KNOWLEDGE",
                knowledgeBaseId,
                originalIndexId,
                20L,
                findEmbeddingModelId(),
                Collections.nCopies(1024, 0.1D))));

        knowledgeRepository.replaceChunks(
                documentId,
                20L,
                List.of(new DocumentChunk(0, "重试", "第二次内容", 6)));

        assertThat(findContentIndexId(documentId, 20L)).isEqualTo(originalIndexId);
        assertThat(countOrphanVectors(knowledgeBaseId, 20L)).isZero();
    }

    /**
     * 验证更换模型会复制活动分片和多索引，并在激活后统一切换引用版本。
     */
    @Test
    void rebuildsActiveContentForReplacementEmbeddingModel() {
        long knowledgeBaseId = jdbcClient.sql("SELECT id FROM knowledge_base")
                .query(Long.class)
                .single();
        long documentId = jdbcClient.sql(
                        """
                        SELECT id
                        FROM knowledge_document
                        WHERE object_key = 'knowledge/test'
                        """)
                .query(Long.class)
                .single();
        if (jdbcClient.sql(
                        "SELECT active_index_version FROM knowledge_base WHERE id = :id")
                .param("id", knowledgeBaseId)
                .query(Long.class)
                .optional()
                .isEmpty()) {
            indexRepository.prepareVersion(knowledgeBaseId, documentId, 1L, 1024);
            indexRepository.activateVersion(knowledgeBaseId, 1L);
        }
        long providerId = jdbcClient.sql("SELECT id FROM sys_ai_provider")
                .query(Long.class)
                .single();
        long replacementModelId = jdbcClient.sql(
                        """
                        INSERT INTO sys_model_config (
                            provider_id, name, capability, model_name,
                            embedding_dimension, status
                        )
                        VALUES (
                            :providerId, '替换向量模型', 'EMBEDDING',
                            'embedding-replacement', 1024, 'ENABLED'
                        )
                        RETURNING id
                        """)
                .param("providerId", providerId)
                .query(Long.class)
                .single();
        jdbcClient.sql(
                        """
                        UPDATE knowledge_base
                        SET pending_embedding_model_config_id = :modelId,
                            embedding_rebuild_status = 'RUNNING'
                        WHERE id = :knowledgeBaseId
                        """)
                .param("modelId", replacementModelId)
                .param("knowledgeBaseId", knowledgeBaseId)
                .update();

        var inputs = indexRepository.prepareRebuildVersion(
                knowledgeBaseId,
                2L,
                replacementModelId,
                1024);
        vectorStore.upsert(inputs.stream()
                .map(input -> new VectorRecord(
                        "KNOWLEDGE",
                        knowledgeBaseId,
                        input.recordId(),
                        2L,
                        replacementModelId,
                        Collections.nCopies(1024, 0.1D)))
                .toList());
        var retriedInputs = indexRepository.prepareRebuildVersion(
                knowledgeBaseId,
                2L,
                replacementModelId,
                1024);
        indexRepository.activateRebuildVersion(
                knowledgeBaseId,
                2L,
                replacementModelId);

        assertThat(inputs).hasSize(2);
        assertThat(retriedInputs)
                .extracting(KnowledgeIndexRepository.IndexInput::recordId)
                .containsExactlyElementsOf(inputs.stream()
                        .map(KnowledgeIndexRepository.IndexInput::recordId)
                        .toList());
        assertThat(countOrphanVectors(knowledgeBaseId, 2L)).isZero();
        assertThat(inputs)
                .allMatch(input -> input.modelConfigId() == replacementModelId);
        assertThat(indexRepository.searchKeyword(
                        List.of(knowledgeBaseId),
                        "E1001",
                        30))
                .singleElement()
                .satisfies(candidate -> assertThat(indexRepository.findChunkDetails(
                                List.of(candidate.chunkId())))
                        .singleElement()
                        .satisfies(detail -> assertThat(detail.indexVersion()).isEqualTo(2L)));
        assertThat(jdbcClient.sql(
                                """
                                SELECT embedding_model_config_id, active_index_version,
                                       embedding_rebuild_status
                                FROM knowledge_base
                                WHERE id = :knowledgeBaseId
                                """)
                        .param("knowledgeBaseId", knowledgeBaseId)
                        .query((resultSet, rowNumber) -> List.of(
                                resultSet.getLong(1),
                                resultSet.getLong(2),
                                resultSet.getString(3)))
                        .single())
                .containsExactly(replacementModelId, 2L, "IDLE");
    }

    /**
     * 验证重建 Worker 在向量写入前遇到并发删除时停止，不会重新写入已清理向量。
     *
     * @param processingStatus 删除 Worker 已提交的文档状态
     */
    @ParameterizedTest
    @ValueSource(strings = {"DELETING", "DELETE_FAILED", "DELETED"})
    void preventsVectorWriteWhenDocumentStartsDeletingDuringRebuild(
            String processingStatus) throws Exception {
        long knowledgeBaseId = findKnowledgeBaseId();
        long documentId = findDocumentId();
        ensureDocumentAvailable(knowledgeBaseId, documentId);
        long modelConfigId = findEmbeddingModelId();
        long indexVersion = nextTestIndexVersion();
        KnowledgeJob job = createRunningRebuildJob(
                documentId,
                indexVersion,
                modelConfigId);
        KnowledgeJobRepository jobRepository = new KnowledgeJobRepository(jdbcClient);
        KnowledgeModelInvoker modelInvoker = mock(KnowledgeModelInvoker.class);
        CountDownLatch embeddingStarted = new CountDownLatch(1);
        CountDownLatch resumeEmbedding = new CountDownLatch(1);
        when(modelInvoker.embed(eq(modelConfigId), anyList()))
                .thenAnswer(invocation -> {
                    List<String> inputs = invocation.getArgument(1);
                    embeddingStarted.countDown();
                    if (!resumeEmbedding.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("等待并发删除超时");
                    }
                    return inputs.stream()
                            .map(input -> Collections.nCopies(1024, 0.1D))
                            .toList();
                });
        KnowledgeIndexService service = new KnowledgeIndexService(
                indexRepository,
                jobRepository,
                mock(KnowledgeImportJobRepository.class),
                modelInvoker,
                vectorStore);
        CompletableFuture<Void> rebuild = null;
        Throwable failure = null;
        int vectorCount = -1;

        try {
            rebuild = CompletableFuture.runAsync(() -> service.rebuild(
                    knowledgeBaseId,
                    indexVersion,
                    modelConfigId,
                    job,
                    () -> true));
            boolean started = embeddingStarted.await(10, TimeUnit.SECONDS);
            if (!started) {
                Throwable earlyFailure = rebuild.handle((ignored, throwable) -> throwable)
                        .get(10, TimeUnit.SECONDS);
                assertThat(started)
                        .withFailMessage("重建未进入 Embedding，提前失败：%s", earlyFailure)
                        .isTrue();
            }
            updateDocumentStatus(documentId, processingStatus);
            resumeEmbedding.countDown();

            failure = rebuild.handle((ignored, throwable) -> throwable)
                    .get(10, TimeUnit.SECONDS);
            vectorCount = countVectors(knowledgeBaseId, indexVersion);
        } finally {
            resumeEmbedding.countDown();
            if (rebuild != null) {
                rebuild.handle((ignored, throwable) -> null)
                        .get(10, TimeUnit.SECONDS);
            }
            restoreAvailableDocument(documentId);
            cleanupTestVersion(knowledgeBaseId, documentId, indexVersion, job.id());
        }

        assertThat(failure).isNotNull();
        assertThat(rootCause(failure)).isInstanceOf(CancellationException.class);
        assertThat(vectorCount).isZero();
    }

    /**
     * 验证删除相关状态不会在重试索引重建时复用旧版本分片。
     *
     * @param processingStatus 删除相关文档状态
     */
    @ParameterizedTest
    @ValueSource(strings = {"DELETING", "DELETE_FAILED", "DELETED"})
    void excludesDeletedDocumentStatesFromRetriedRebuild(String processingStatus) {
        long knowledgeBaseId = findKnowledgeBaseId();
        long documentId = findDocumentId();
        ensureDocumentAvailable(knowledgeBaseId, documentId);
        long indexVersion = nextTestIndexVersion();

        try {
            assertThat(indexRepository.prepareRebuildVersion(
                    knowledgeBaseId,
                    indexVersion,
                    findEmbeddingModelId(),
                    1024))
                    .isNotEmpty();
            updateDocumentStatus(documentId, processingStatus);

            assertThat(indexRepository.prepareRebuildVersion(
                    knowledgeBaseId,
                    indexVersion,
                    findEmbeddingModelId(),
                    1024))
                    .isEmpty();
            assertThat(countDocumentChunks(documentId, indexVersion)).isZero();
        } finally {
            restoreAvailableDocument(documentId);
            cleanupTestVersion(knowledgeBaseId, documentId, indexVersion, null);
        }
    }

    /**
     * 验证删除中和删除失败文档不会通过任何检索回查重新进入引用结果。
     */
    @Test
    void excludesUnavailableDocumentsFromRetrieval() {
        long knowledgeBaseId = jdbcClient.sql("SELECT id FROM knowledge_base")
                .query(Long.class)
                .single();
        long documentId = jdbcClient.sql(
                        """
                        SELECT id
                        FROM knowledge_document
                        WHERE object_key = 'knowledge/test'
                        """)
                .query(Long.class)
                .single();
        Long chunkId = jdbcClient.sql(
                        """
                        SELECT chunk.id
                        FROM knowledge_chunk chunk
                        WHERE chunk.document_id = :documentId
                          AND chunk.index_version = (
                              SELECT active_index_version
                              FROM knowledge_document
                              WHERE id = :documentId
                          )
                        ORDER BY chunk.id
                        LIMIT 1
                        """)
                .param("documentId", documentId)
                .query(Long.class)
                .single();
        Long recordId = jdbcClient.sql(
                        """
                        SELECT id
                        FROM knowledge_chunk_index
                        WHERE chunk_id = :chunkId
                        ORDER BY id
                        LIMIT 1
                        """)
                .param("chunkId", chunkId)
                .query(Long.class)
                .single();

        try {
            jdbcClient.sql(
                            """
                            UPDATE knowledge_document
                            SET processing_status = 'DELETING'
                            WHERE id = :documentId
                            """)
                    .param("documentId", documentId)
                    .update();

            assertThat(indexRepository.searchKeyword(
                    List.of(knowledgeBaseId),
                    "E1001",
                    30)).isEmpty();
            assertThat(indexRepository.mapSemanticCandidates(List.of(recordId))).isEmpty();
            assertThat(indexRepository.findChunkDetails(List.of(chunkId))).isEmpty();
        } finally {
            jdbcClient.sql(
                            """
                            UPDATE knowledge_document
                            SET processing_status = 'AVAILABLE'
                            WHERE id = :documentId
                            """)
                    .param("documentId", documentId)
                    .update();
        }
    }

    /**
     * 查询测试知识库主键。
     *
     * @return 知识库主键
     */
    private long findKnowledgeBaseId() {
        return jdbcClient.sql("SELECT id FROM knowledge_base")
                .query(Long.class)
                .single();
    }

    /**
     * 查询测试文档主键。
     *
     * @return 文档主键
     */
    private long findDocumentId() {
        return jdbcClient.sql(
                        """
                        SELECT id
                        FROM knowledge_document
                        WHERE object_key = 'knowledge/test'
                        """)
                .query(Long.class)
                .single();
    }

    /**
     * 确保共享测试文档具有可用于重建的活动版本。
     *
     * @param knowledgeBaseId 知识库主键
     * @param documentId 文档主键
     */
    private void ensureDocumentAvailable(long knowledgeBaseId, long documentId) {
        boolean hasActiveVersion = jdbcClient.sql(
                        """
                        SELECT active_index_version
                        FROM knowledge_document
                        WHERE id = :documentId
                        """)
                .param("documentId", documentId)
                .query(Long.class)
                .optional()
                .isPresent();
        if (hasActiveVersion) {
            restoreAvailableDocument(documentId);
            return;
        }
        long indexVersion = jdbcClient.sql(
                        """
                        SELECT MAX(index_version)
                        FROM knowledge_chunk
                        WHERE document_id = :documentId
                        """)
                .param("documentId", documentId)
                .query(Long.class)
                .single();
        indexRepository.prepareVersion(
                knowledgeBaseId,
                documentId,
                indexVersion,
                1024);
        indexRepository.activateVersion(knowledgeBaseId, indexVersion);
    }

    /**
     * 生成不与现有任务和索引冲突的测试版本号。
     *
     * @return 测试索引版本
     */
    private long nextTestIndexVersion() {
        return jdbcClient.sql(
                        """
                        SELECT GREATEST(
                            COALESCE((SELECT MAX(version) FROM knowledge_index_version), 0),
                            COALESCE((SELECT MAX(index_version) FROM knowledge_job), 0)
                        ) + 100
                        """)
                .query(Long.class)
                .single();
    }

    /**
     * 创建一条带有效租约的重建任务。
     *
     * @param documentId 文档主键
     * @param indexVersion 重建版本
     * @param modelConfigId 目标模型主键
     * @return 已领取任务
     */
    private KnowledgeJob createRunningRebuildJob(
            long documentId,
            long indexVersion,
            long modelConfigId) {
        Instant claimedAt = Instant.now();
        long jobId = jdbcClient.sql(
                        """
                        INSERT INTO knowledge_job (
                            document_id, job_type, status, stage, index_version,
                            attempt_count, claimed_at, lease_until, worker_id,
                            target_embedding_model_config_id
                        )
                        VALUES (
                            :documentId, 'REBUILD_INDEX', 'RUNNING', 'INDEXING',
                            :indexVersion, 1, :claimedAt, :leaseUntil, 'worker-rebuild',
                            :modelConfigId
                        )
                        RETURNING id
                        """)
                .param("documentId", documentId)
                .param("indexVersion", indexVersion)
                .param("claimedAt", claimedAt.atOffset(ZoneOffset.UTC))
                .param("leaseUntil", claimedAt.plusSeconds(300).atOffset(ZoneOffset.UTC))
                .param("modelConfigId", modelConfigId)
                .query(Long.class)
                .single();
        return new KnowledgeJob(
                jobId,
                documentId,
                "REBUILD_INDEX",
                "RUNNING",
                "INDEXING",
                indexVersion,
                1,
                claimedAt,
                claimedAt.plusSeconds(300),
                "worker-rebuild",
                null,
                modelConfigId);
    }

    /**
     * 更新测试文档状态以模拟删除 Worker 的数据库提交。
     *
     * @param documentId 文档主键
     * @param processingStatus 目标状态
     */
    private void updateDocumentStatus(long documentId, String processingStatus) {
        jdbcClient.sql(
                        """
                        UPDATE knowledge_document
                        SET processing_status = :processingStatus
                        WHERE id = :documentId
                        """)
                .param("documentId", documentId)
                .param("processingStatus", processingStatus)
                .update();
    }

    /**
     * 恢复共享测试文档的可用状态。
     *
     * @param documentId 文档主键
     */
    private void restoreAvailableDocument(long documentId) {
        updateDocumentStatus(documentId, "AVAILABLE");
    }

    /**
     * 清理并发和状态回归测试创建的临时版本。
     *
     * @param knowledgeBaseId 知识库主键
     * @param documentId 文档主键
     * @param indexVersion 临时索引版本
     * @param jobId 可选任务主键
     */
    private void cleanupTestVersion(
            long knowledgeBaseId,
            long documentId,
            long indexVersion,
            Long jobId) {
        vectorStore.deleteVersion("KNOWLEDGE", knowledgeBaseId, indexVersion);
        if (jobId != null) {
            jdbcClient.sql("DELETE FROM knowledge_job WHERE id = :jobId")
                    .param("jobId", jobId)
                    .update();
        }
        jdbcClient.sql(
                        """
                        DELETE FROM knowledge_chunk
                        WHERE document_id = :documentId
                          AND index_version = :indexVersion
                        """)
                .param("documentId", documentId)
                .param("indexVersion", indexVersion)
                .update();
        jdbcClient.sql(
                        """
                        DELETE FROM knowledge_index_version
                        WHERE knowledge_base_id = :knowledgeBaseId
                          AND version = :indexVersion
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("indexVersion", indexVersion)
                .update();
    }

    /**
     * 统计指定临时版本的向量数量。
     *
     * @param knowledgeBaseId 知识库主键
     * @param indexVersion 索引版本
     * @return 向量数量
     */
    private int countVectors(long knowledgeBaseId, long indexVersion) {
        return jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM vector_record
                        WHERE namespace = 'KNOWLEDGE'
                          AND scope_id = :knowledgeBaseId
                          AND index_version = :indexVersion
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("indexVersion", indexVersion)
                .query(Integer.class)
                .single();
    }

    /**
     * 统计文档指定版本的分片数量。
     *
     * @param documentId 文档主键
     * @param indexVersion 索引版本
     * @return 分片数量
     */
    private int countDocumentChunks(long documentId, long indexVersion) {
        return jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM knowledge_chunk
                        WHERE document_id = :documentId
                          AND index_version = :indexVersion
                        """)
                .param("documentId", documentId)
                .param("indexVersion", indexVersion)
                .query(Integer.class)
                .single();
    }

    /**
     * 读取异步异常的最底层原因。
     *
     * @param throwable 异步异常
     * @return 最底层原因
     */
    private Throwable rootCause(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    /**
     * 查询指定文档版本的正文检索索引主键。
     *
     * @param documentId 文档主键
     * @param indexVersion 索引版本
     * @return 正文检索索引主键
     */
    private long findContentIndexId(long documentId, long indexVersion) {
        return jdbcClient.sql(
                        """
                        SELECT chunk_index.id
                        FROM knowledge_chunk_index chunk_index
                        JOIN knowledge_chunk chunk ON chunk.id = chunk_index.chunk_id
                        WHERE chunk.document_id = :documentId
                          AND chunk.index_version = :indexVersion
                          AND chunk_index.index_type = 'CONTENT'
                        """)
                .param("documentId", documentId)
                .param("indexVersion", indexVersion)
                .query(Long.class)
                .single();
    }

    /**
     * 查询当前知识库绑定的嵌入模型主键。
     *
     * @return 嵌入模型主键
     */
    private long findEmbeddingModelId() {
        return jdbcClient.sql(
                        """
                        SELECT embedding_model_config_id
                        FROM knowledge_base
                        """)
                .query(Long.class)
                .single();
    }

    /**
     * 统计指定版本无法映射到检索索引的向量记录。
     *
     * @param knowledgeBaseId 知识库主键
     * @param indexVersion 索引版本
     * @return 孤立向量数量
     */
    private int countOrphanVectors(long knowledgeBaseId, long indexVersion) {
        return jdbcClient.sql(
                        """
                        SELECT COUNT(*)
                        FROM vector_record vector
                        LEFT JOIN knowledge_chunk_index chunk_index
                          ON chunk_index.id = vector.record_id
                         AND chunk_index.index_version = vector.index_version
                        WHERE vector.namespace = 'KNOWLEDGE'
                          AND vector.scope_id = :knowledgeBaseId
                          AND vector.index_version = :indexVersion
                          AND chunk_index.id IS NULL
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("indexVersion", indexVersion)
                .query(Integer.class)
                .single();
    }
}
