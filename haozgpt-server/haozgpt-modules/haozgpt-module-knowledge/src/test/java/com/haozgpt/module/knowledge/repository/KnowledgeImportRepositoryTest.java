package com.haozgpt.module.knowledge.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository.ImportJob;
import com.haozgpt.module.knowledge.service.KnowledgeDocumentService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class KnowledgeImportRepositoryTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:0.8.6-pg17"));
    private static final Path MIGRATION_DIRECTORY =
            Path.of(System.getProperty("basedir"), "..", "..", "..", "db", "migration")
                    .toAbsolutePath()
                    .normalize();

    private static JdbcClient jdbcClient;
    private KnowledgeImportRepository repository;
    private long knowledgeBaseId;
    private long ownerId;
    private long chatModelId;

    /**
     * 启动真实 PostgreSQL 并执行当前全部迁移。
     */
    @BeforeAll
    static void migrateDatabase() throws Exception {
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
    }

    /**
     * 每个测试前清理业务数据并创建管理员、模型和知识库。
     */
    @BeforeEach
    void resetDatabase() {
        jdbcClient.sql(
                        """
                        TRUNCATE TABLE
                            knowledge_import_preview_item,
                            knowledge_import_job,
                            knowledge_import_file,
                            knowledge_import_batch,
                            knowledge_base,
                            sys_model_config,
                            sys_ai_provider,
                            sys_user
                        RESTART IDENTITY CASCADE
                        """)
                .update();
        ownerId = jdbcClient.sql(
                        """
                        INSERT INTO sys_user (username, password_hash)
                        VALUES ('admin', 'hash')
                        RETURNING id
                        """)
                .query(Long.class)
                .single();
        long providerId = jdbcClient.sql(
                        """
                        INSERT INTO sys_ai_provider (
                            name, provider_type, base_url, encrypted_api_key
                        )
                        VALUES (
                            '测试供应商', 'OPENAI_COMPATIBLE',
                            'http://localhost', 'encrypted'
                        )
                        RETURNING id
                        """)
                .query(Long.class)
                .single();
        long embeddingModelId = jdbcClient.sql(
                        """
                        INSERT INTO sys_model_config (
                            provider_id, name, capability, model_name,
                            embedding_dimension
                        )
                        VALUES (
                            :providerId, '向量模型', 'EMBEDDING',
                            'embedding-test', 1024
                        )
                        RETURNING id
                        """)
                .param("providerId", providerId)
                .query(Long.class)
                .single();
        chatModelId = jdbcClient.sql(
                        """
                        INSERT INTO sys_model_config (
                            provider_id, name, capability, model_name
                        )
                        VALUES (
                            :providerId, '问答提取模型', 'CHAT', 'chat-test'
                        )
                        RETURNING id
                        """)
                .param("providerId", providerId)
                .query(Long.class)
                .single();
        knowledgeBaseId = jdbcClient.sql(
                        """
                        INSERT INTO knowledge_base (
                            name, embedding_model_config_id
                        )
                        VALUES ('产品知识', :modelId)
                        RETURNING id
                        """)
                .param("modelId", embeddingModelId)
                .query(Long.class)
                .single();
        repository = new KnowledgeImportRepository(jdbcClient);
    }

    /**
     * 验证相同幂等键重复确认返回原结果，不同幂等键明确冲突。
     */
    @Test
    void confirmsReadyBatchIdempotentlyAndRejectsDifferentKey() {
        long batchId = createReadyChunkBatch("当前预览正文");
        String idempotencyKey = UUID.randomUUID().toString();
        Instant confirmedAt = Instant.parse("2026-08-19T08:00:00Z");

        var first = repository.confirmBatch(
                batchId,
                ownerId,
                idempotencyKey,
                confirmedAt);
        var repeated = repository.confirmBatch(
                batchId,
                ownerId,
                idempotencyKey,
                confirmedAt.plusSeconds(30));

        assertThat(repeated.batchId()).isEqualTo(first.batchId());
        assertThat(repeated.targetIndexVersion()).isEqualTo(first.targetIndexVersion());
        assertThat(repeated.documentIds()).containsExactlyElementsOf(first.documentIds());
        assertThat(repeated.confirmedAt()).isEqualTo(confirmedAt);
        assertThat(countRows(
                        "knowledge_document",
                        "import_batch_id = " + batchId))
                .isEqualTo(1);
        assertThat(countRows(
                        "knowledge_import_job",
                        "batch_id = " + batchId + " AND job_type = 'CONFIRM_BUILD'"))
                .isEqualTo(1);

        assertThatThrownBy(() -> repository.confirmBatch(
                        batchId,
                        ownerId,
                        UUID.randomUUID().toString(),
                        confirmedAt.plusSeconds(60)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("导入批次已经使用其他幂等键确认");
    }

    /**
     * 验证正式物化只读取当前成功预览代次，旧代次内容不会进入正式分片。
     */
    @Test
    void materializesOnlyCurrentSuccessfulPreviewGeneration() {
        long batchId = createBatch();
        long fileId = insertFile(batchId, 1, "guide.md", "hash-guide");
        saveChunkParameters(batchId);
        saveChunkParameters(batchId);
        insertChunkPreview(batchId, fileId, 1, "旧代次正文", 1);
        insertChunkPreview(batchId, fileId, 2, "当前代次正文", 1);
        markReady(batchId, fileId, 2, 1, 0);
        repository.confirmBatch(
                batchId,
                ownerId,
                UUID.randomUUID().toString(),
                Instant.now());

        repository.materializeConfirmedBatch(claimConfirmJob(batchId));

        assertThat(jdbcClient.sql(
                                """
                                SELECT chunk.content
                                FROM knowledge_chunk chunk
                                JOIN knowledge_document document
                                  ON document.id = chunk.document_id
                                WHERE document.import_batch_id = :batchId
                                ORDER BY chunk.position
                                """)
                        .param("batchId", batchId)
                        .query(String.class)
                        .list())
                .containsExactly("当前代次正文");
    }

    /**
     * 验证治理查询返回当前仍存在的暂存文件和正式文档对象引用。
     */
    @Test
    void listsCurrentImportFileAndDocumentStorageReferences() {
        long batchId = createReadyChunkBatch("治理引用正文");
        var confirmation = repository.confirmBatch(
                batchId,
                ownerId,
                UUID.randomUUID().toString(),
                Instant.now());

        assertThat(repository.findStorageReferences())
                .extracting(
                        KnowledgeImportRepository.ImportFileStorageReference::batchId,
                        KnowledgeImportRepository.ImportFileStorageReference::storageType,
                        KnowledgeImportRepository.ImportFileStorageReference::bucket,
                        KnowledgeImportRepository.ImportFileStorageReference::objectKey)
                .contains(tuple(
                        batchId,
                        "MINIO",
                        "knowledge",
                        "knowledge-import/%d/guide.md".formatted(batchId)));
        assertThat(new KnowledgeRepository(jdbcClient).findStorageReferences())
                .extracting(
                        KnowledgeRepository.DocumentStorageReference::documentId,
                        KnowledgeRepository.DocumentStorageReference::storageType,
                        KnowledgeRepository.DocumentStorageReference::bucket,
                        KnowledgeRepository.DocumentStorageReference::objectKey)
                .contains(tuple(
                        confirmation.documentIds().getFirst(),
                        "MINIO",
                        "knowledge",
                        "knowledge-import/%d/guide.md".formatted(batchId)));
    }

    /**
     * 验证 QA 预览直接物化为来源分片、问答对和问题/答案检索索引。
     */
    @Test
    void materializesQaPreviewWithSourceChunkAndQuestionAnswerIndexes() {
        long batchId = createBatch();
        long fileId = insertFile(batchId, 1, "faq.md", "hash-faq");
        repository.updateParameters(
                batchId,
                "QA",
                "PARAGRAPH",
                """
                {"maxTokens":800,"overlapTokens":80,"delimiters":[]}
                """,
                chatModelId);
        insertQaPreview(
                batchId,
                fileId,
                1,
                "产品说明 / 登录",
                3,
                "登录失败时请先检查账号状态。",
                "登录失败怎么办？",
                "请先检查账号状态。");
        markReady(batchId, fileId, 1, 1, 1);
        repository.confirmBatch(
                batchId,
                ownerId,
                UUID.randomUUID().toString(),
                Instant.now());

        var build = repository.materializeConfirmedBatch(claimConfirmJob(batchId));

        assertThat(build.alreadyActivated()).isFalse();
        assertThat(jdbcClient.sql(
                                """
                                SELECT chunk.content, chunk.heading_path,
                                       chunk.page_number, pair.question, pair.answer,
                                       document.qa_pair_count
                                FROM knowledge_document document
                                JOIN knowledge_chunk chunk
                                  ON chunk.document_id = document.id
                                JOIN knowledge_qa_pair pair
                                  ON pair.source_chunk_id = chunk.id
                                 AND pair.document_id = document.id
                                WHERE document.import_batch_id = :batchId
                                """)
                        .param("batchId", batchId)
                        .query((resultSet, rowNumber) -> List.of(
                                resultSet.getString("content"),
                                resultSet.getString("heading_path"),
                                resultSet.getString("page_number"),
                                resultSet.getString("question"),
                                resultSet.getString("answer"),
                                resultSet.getString("qa_pair_count")))
                        .single())
                .containsExactly(
                        "登录失败时请先检查账号状态。",
                        "产品说明 / 登录",
                        "3",
                        "登录失败怎么办？",
                        "请先检查账号状态。",
                        "1");
        assertThat(jdbcClient.sql(
                                """
                                SELECT index_type
                                FROM knowledge_chunk_index chunk_index
                                JOIN knowledge_chunk chunk
                                  ON chunk.id = chunk_index.chunk_id
                                JOIN knowledge_document document
                                  ON document.id = chunk.document_id
                                WHERE document.import_batch_id = :batchId
                                ORDER BY index_type
                                """)
                        .param("batchId", batchId)
                        .query(String.class)
                        .list())
                .containsExactly("ANSWER", "CONTENT", "QUESTION", "TITLE");
        assertThat(jdbcClient.sql(
                                """
                                SELECT COUNT(*)
                                FROM knowledge_chunk_index
                                WHERE index_type IN ('QUESTION', 'ANSWER')
                                  AND qa_pair_id IS NOT NULL
                                """)
                        .query(Long.class)
                        .single())
                .isEqualTo(2);

        var documentView = new KnowledgeDocumentService(
                        new KnowledgeRepository(jdbcClient),
                        null,
                        null)
                .listDocuments(knowledgeBaseId)
                .getFirst();
        assertThat(documentView)
                .extracting("processingMode", "chunkStrategy", "qaPairCount")
                .containsExactly("QA", "PARAGRAPH", 1);
    }

    /**
     * 验证确认构建失败只标记新文档，知识库原活动版本保持不变。
     */
    @Test
    void preservesPreviousActiveVersionWhenConfirmedBuildFails() {
        long previousDocumentId = createActiveDocument(5L);
        long batchId = createReadyChunkBatch("新版本正文");
        var confirmation = repository.confirmBatch(
                batchId,
                ownerId,
                UUID.randomUUID().toString(),
                Instant.now());
        ImportJob job = claimConfirmJob(batchId);
        repository.materializeConfirmedBatch(job);

        repository.failConfirmedBatch(job, "INDEXING", "向量构建失败");

        assertThat(jdbcClient.sql(
                                """
                                SELECT active_index_version
                                FROM knowledge_base
                                WHERE id = :knowledgeBaseId
                                """)
                        .param("knowledgeBaseId", knowledgeBaseId)
                        .query(Long.class)
                        .single())
                .isEqualTo(5L);
        assertThat(jdbcClient.sql(
                                """
                                SELECT processing_status, active_index_version
                                FROM knowledge_document
                                WHERE id = :documentId
                                """)
                        .param("documentId", previousDocumentId)
                        .query((resultSet, rowNumber) -> List.of(
                                resultSet.getString("processing_status"),
                                resultSet.getString("active_index_version")))
                        .single())
                .containsExactly("AVAILABLE", "5");
        assertThat(jdbcClient.sql(
                                """
                                SELECT processing_status, active_index_version,
                                       failed_stage
                                FROM knowledge_document
                                WHERE import_batch_id = :batchId
                                """)
                        .param("batchId", batchId)
                        .query((resultSet, rowNumber) -> java.util.Arrays.asList(
                                resultSet.getString("processing_status"),
                                resultSet.getString("active_index_version"),
                                resultSet.getString("failed_stage")))
                        .single())
                .containsExactly("FAILED", null, "INDEXING");
        assertThat(confirmation.targetIndexVersion()).isGreaterThan(5L);
    }

    /**
     * 验证已完成预览后新增文件会废弃旧预览并递增代次。
     */
    @Test
    void invalidatesReadyPreviewWhenFileAdded() {
        long batchId = createBatch();
        long firstFileId = insertFile(batchId, 1, "first.md", "hash-first");
        saveChunkParameters(batchId);
        markReady(batchId, firstFileId);

        insertFile(batchId, 2, "second.md", "hash-second");

        var batch = repository.findBatch(batchId);
        assertThat(batch.status()).isEqualTo("CONFIGURED");
        assertThat(batch.previewGeneration()).isEqualTo(2L);
        assertThat(repository.findPreview(batchId, null, 2, 1, 20).total()).isZero();
        assertThat(repository.findFiles(batchId))
                .extracting(KnowledgeImportRepository.ImportFileRecord::previewStatus)
                .containsOnly("PENDING");
    }

    /**
     * 验证重新生成预览会复用并重新排队当前代次的失败任务。
     */
    @Test
    void requeuesFailedPreviewJobWhenPreviewRestarts() {
        long batchId = createBatch();
        long fileId = insertFile(batchId, 1, "guide.md", "hash-guide");
        saveChunkParameters(batchId);
        repository.createPreviewJobs(batchId);
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_job
                        SET status = 'FAILED',
                            stage = 'PARSING',
                            attempt_count = 1,
                            error_summary = '解析失败'
                        WHERE batch_id = :batchId
                        """)
                .param("batchId", batchId)
                .update();
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_file
                        SET preview_status = 'FAILED',
                            error_summary = '解析失败'
                        WHERE id = :fileId
                        """)
                .param("fileId", fileId)
                .update();
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_batch
                        SET status = 'PREVIEW_FAILED',
                            error_summary = '解析失败'
                        WHERE id = :batchId
                        """)
                .param("batchId", batchId)
                .update();

        repository.createPreviewJobs(batchId);

        assertThat(jdbcClient.sql(
                                """
                                SELECT status, stage, attempt_count, error_summary
                                FROM knowledge_import_job
                                WHERE batch_id = :batchId
                                """)
                        .param("batchId", batchId)
                        .query((resultSet, rowNumber) -> java.util.Arrays.asList(
                                resultSet.getString("status"),
                                resultSet.getString("stage"),
                                resultSet.getString("attempt_count"),
                                resultSet.getString("error_summary")))
                        .single())
                .containsExactly("PENDING", "VALIDATING", "1", null);
        assertThat(repository.findFile(batchId, fileId).orElseThrow().previewStatus())
                .isEqualTo("PENDING");
        assertThat(repository.findBatch(batchId).status()).isEqualTo("PREVIEWING");
    }

    /**
     * 验证参数变更后旧代次任务不能把文件写成成功。
     */
    @Test
    void rejectsCompletionFromStalePreviewGeneration() {
        long batchId = createBatch();
        long fileId = insertFile(batchId, 1, "guide.md", "hash-guide");
        saveChunkParameters(batchId);
        repository.createPreviewJobs(batchId);
        long jobId = jdbcClient.sql(
                        """
                        SELECT id
                        FROM knowledge_import_job
                        WHERE batch_id = :batchId
                        """)
                .param("batchId", batchId)
                .query(Long.class)
                .single();
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_batch
                        SET preview_generation = 2,
                            status = 'CONFIGURED'
                        WHERE id = :batchId
                        """)
                .param("batchId", batchId)
                .update();
        var staleJob = new KnowledgeImportJobRepository.ImportJob(
                jobId,
                batchId,
                fileId,
                1,
                "PREVIEW",
                "RUNNING",
                "CHUNKING",
                1,
                null,
                null,
                "worker",
                null);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> repository.completePreviewFile(staleJob, 1, 0))
                .isInstanceOf(java.util.concurrent.CancellationException.class);
        assertThat(repository.findFile(batchId, fileId).orElseThrow().previewStatus())
                .isEqualTo("PENDING");
    }

    /**
     * 创建已保存参数的导入批次。
     *
     * @return 批次主键
     */
    private long createBatch() {
        return repository.createBatch(
                knowledgeBaseId,
                ownerId,
                Instant.now().plusSeconds(3600));
    }

    /**
     * 保存普通分块参数。
     *
     * @param batchId 批次主键
     */
    private void saveChunkParameters(long batchId) {
        repository.updateParameters(
                batchId,
                "CHUNK",
                "PARAGRAPH",
                """
                {"maxTokens":800,"overlapTokens":80,"delimiters":[]}
                """,
                null);
    }

    /**
     * 创建已经完成普通分片预览的批次。
     *
     * @param content 当前代次正文
     * @return 批次主键
     */
    private long createReadyChunkBatch(String content) {
        long batchId = createBatch();
        long fileId = insertFile(batchId, 1, "guide.md", "hash-" + batchId);
        saveChunkParameters(batchId);
        insertChunkPreview(batchId, fileId, 1, content, 1);
        markReady(batchId, fileId, 1, 1, 0);
        return batchId;
    }

    /**
     * 创建一份暂存文件。
     *
     * @param batchId 批次主键
     * @param order 文件顺序
     * @param name 文件名
     * @param hash 文件摘要
     * @return 文件主键
     */
    private long insertFile(
            long batchId,
            int order,
            String name,
            String hash) {
        return repository.insertFile(
                batchId,
                order,
                name,
                "MINIO",
                "knowledge",
                "knowledge-import/%d/%s".formatted(batchId, name),
                "text/markdown",
                16L,
                hash);
    }

    /**
     * 插入一条普通分片预览。
     *
     * @param batchId 批次主键
     * @param fileId 文件主键
     * @param generation 预览代次
     * @param content 分片正文
     * @param itemNumber 文件内序号
     */
    private void insertChunkPreview(
            long batchId,
            long fileId,
            long generation,
            String content,
            int itemNumber) {
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_import_preview_item (
                            batch_id, file_id, generation, item_type,
                            item_number, source_chunk_number, token_count,
                            content, validation_status
                        )
                        VALUES (
                            :batchId, :fileId, :generation, 'CHUNK',
                            :itemNumber, :itemNumber, 8,
                            :content, 'VALID'
                        )
                        """)
                .param("batchId", batchId)
                .param("fileId", fileId)
                .param("generation", generation)
                .param("itemNumber", itemNumber)
                .param("content", content)
                .update();
    }

    /**
     * 插入一条带来源正文的有效 QA 预览。
     *
     * @param batchId 批次主键
     * @param fileId 文件主键
     * @param generation 预览代次
     * @param headingPath 标题路径
     * @param pageNumber 原始页码
     * @param content 来源正文
     * @param question 问题
     * @param answer 答案
     */
    private void insertQaPreview(
            long batchId,
            long fileId,
            long generation,
            String headingPath,
            int pageNumber,
            String content,
            String question,
            String answer) {
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_import_preview_item (
                            batch_id, file_id, generation, item_type,
                            item_number, source_chunk_number, heading_path,
                            page_number, token_count, content, question, answer,
                            source_excerpt, validation_status
                        )
                        VALUES (
                            :batchId, :fileId, :generation, 'QA',
                            1, 1, :headingPath, :pageNumber, 12,
                            :content, :question, :answer, :content, 'VALID'
                        )
                        """)
                .param("batchId", batchId)
                .param("fileId", fileId)
                .param("generation", generation)
                .param("headingPath", headingPath)
                .param("pageNumber", pageNumber)
                .param("content", content)
                .param("question", question)
                .param("answer", answer)
                .update();
    }

    /**
     * 构造已经生成一条预览的就绪批次。
     *
     * @param batchId 批次主键
     * @param fileId 文件主键
     */
    private void markReady(long batchId, long fileId) {
        insertChunkPreview(batchId, fileId, 1, "旧预览", 1);
        markReady(batchId, fileId, 1, 1, 0);
    }

    /**
     * 将指定文件和批次标记为当前代次预览完成。
     *
     * @param batchId 批次主键
     * @param fileId 文件主键
     * @param generation 当前代次
     * @param itemCount 预览项数量
     * @param qaPairCount QA 数量
     */
    private void markReady(
            long batchId,
            long fileId,
            long generation,
            int itemCount,
            int qaPairCount) {
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_file
                        SET preview_status = 'SUCCEEDED',
                            preview_generation = :generation,
                            preview_item_count = :itemCount,
                            qa_pair_count = :qaPairCount
                        WHERE id = :fileId
                        """)
                .param("fileId", fileId)
                .param("generation", generation)
                .param("itemCount", itemCount)
                .param("qaPairCount", qaPairCount)
                .update();
        jdbcClient.sql(
                        """
                        UPDATE knowledge_import_batch
                        SET status = 'READY'
                        WHERE id = :batchId
                        """)
                .param("batchId", batchId)
                .update();
    }

    /**
     * 领取批次唯一的确认构建任务。
     *
     * @param batchId 批次主键
     * @return 已领取任务
     */
    private ImportJob claimConfirmJob(long batchId) {
        ImportJob job = new KnowledgeImportJobRepository(jdbcClient)
                .claimNext(
                        "worker-" + batchId,
                        Instant.now().plusSeconds(1),
                        Duration.ofMinutes(5))
                .orElseThrow();
        assertThat(job.batchId()).isEqualTo(batchId);
        assertThat(job.jobType()).isEqualTo("CONFIRM_BUILD");
        return job;
    }

    /**
     * 创建一份处于旧活动版本的历史文档。
     *
     * @param indexVersion 旧活动版本
     * @return 历史文档主键
     */
    private long createActiveDocument(long indexVersion) {
        jdbcClient.sql(
                        """
                        INSERT INTO knowledge_index_version (
                            knowledge_base_id, version, embedding_model_config_id,
                            vector_store_type, vector_dimension, status,
                            expected_document_count, activated_at
                        )
                        SELECT id, :indexVersion, embedding_model_config_id,
                               'PGVECTOR', 1024, 'ACTIVE', 1, CURRENT_TIMESTAMP
                        FROM knowledge_base
                        WHERE id = :knowledgeBaseId
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("indexVersion", indexVersion)
                .update();
        jdbcClient.sql(
                        """
                        UPDATE knowledge_base
                        SET active_index_version = :indexVersion
                        WHERE id = :knowledgeBaseId
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("indexVersion", indexVersion)
                .update();
        return jdbcClient.sql(
                        """
                        INSERT INTO knowledge_document (
                            knowledge_base_id, file_name, storage_type, bucket,
                            object_key, content_type, content_size, content_hash,
                            processing_status, active_index_version
                        )
                        VALUES (
                            :knowledgeBaseId, 'old.md', 'MINIO', 'knowledge',
                            :objectKey, 'text/markdown', 16, 'old-hash',
                            'AVAILABLE', :indexVersion
                        )
                        RETURNING id
                        """)
                .param("knowledgeBaseId", knowledgeBaseId)
                .param("objectKey", "knowledge/old-" + knowledgeBaseId)
                .param("indexVersion", indexVersion)
                .query(Long.class)
                .single();
    }

    /**
     * 按简单条件统计测试数据。
     *
     * @param tableName 表名
     * @param condition SQL 条件
     * @return 记录数
     */
    private long countRows(String tableName, String condition) {
        return jdbcClient.sql(
                        "SELECT COUNT(*) FROM %s WHERE %s"
                                .formatted(tableName, condition))
                .query(Long.class)
                .single();
    }
}
