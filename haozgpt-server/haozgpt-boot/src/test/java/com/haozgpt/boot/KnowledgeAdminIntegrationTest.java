package com.haozgpt.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.haozgpt.ai.core.ModelClientRegistry;
import com.haozgpt.ai.core.model.EmbeddingItem;
import com.haozgpt.ai.core.model.EmbeddingRequest;
import com.haozgpt.ai.core.model.EmbeddingResult;
import com.haozgpt.ai.core.model.ModelCapability;
import com.haozgpt.ai.core.model.ModelClientConfig;
import com.haozgpt.ai.core.model.ProviderType;
import com.haozgpt.ai.core.port.EmbeddingModelClient;
import com.haozgpt.module.knowledge.service.KnowledgeJobWorker;
import com.haozgpt.module.knowledge.service.KnowledgeImportJobWorker;
import com.haozgpt.storage.core.exception.ObjectStorageErrorCode;
import com.haozgpt.storage.core.exception.ObjectStorageException;
import com.haozgpt.storage.core.model.StorageCapacity;
import com.haozgpt.storage.core.model.StorageType;
import com.haozgpt.storage.core.model.StoredObject;
import com.haozgpt.storage.core.port.ObjectStorage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "haozgpt.knowledge.worker.initial-delay=3600000",
            "haozgpt.knowledge.import-worker.initial-delay=3600000",
            "haozgpt.knowledge.import-cleanup.initial-delay=3600000",
            "haozgpt.storage.access-key=test-access-key",
            "haozgpt.storage.secret-key=test-secret-key"
        })
@Import(KnowledgeAdminIntegrationTest.TestStorageConfiguration.class)
class KnowledgeAdminIntegrationTest {

    private static final String PGVECTOR_IMAGE = "pgvector/pgvector:0.8.6-pg17";
    private static final String PUBLIC_ORIGIN = "http://localhost:5173";
    private static final String ADMIN_USERNAME = "admin";
    private static final String ADMIN_PASSWORD = "Strong-password-2026";
    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse(PGVECTOR_IMAGE));

    static {
        POSTGRES.start();
    }

    @LocalServerPort
    private int serverPort;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TestObjectStorage objectStorage;

    @Autowired
    private KnowledgeJobWorker knowledgeJobWorker;

    @Autowired
    private KnowledgeImportJobWorker knowledgeImportJobWorker;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
            .build();

    /**
     * 注入测试数据库、安全配置和管理员初始化信息。
     *
     * @param registry 动态配置注册器
     */
    @DynamicPropertySource
    static void configureApplication(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add(
                "haozgpt.security.master-key",
                () -> "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
        registry.add("haozgpt.security.public-origin", () -> PUBLIC_ORIGIN);
        registry.add("haozgpt.system.admin.username", () -> ADMIN_USERNAME);
        registry.add("haozgpt.system.admin.password", () -> ADMIN_PASSWORD);
    }

    /**
     * 验证知识库创建、流式上传、状态查询和失败重试管理闭环。
     */
    @Test
    void managesKnowledgeUploadAndRetryFlow() throws Exception {
        assertThat(sendJson(
                        "POST",
                        "/api/admin/v1/auth/login",
                        """
                        {"username":"admin","password":"Strong-password-2026"}
                        """)
                        .statusCode())
                .isEqualTo(200);

        long providerId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/model-providers",
                        """
                        {
                          "name":"知识测试供应商",
                          "providerType":"OPENAI_COMPATIBLE",
                          "baseUrl":"http://127.0.0.1:1",
                          "apiKey":"sk-test-only",
                          "extensionConfig":{}
                        }
                        """)
                        .body(), "id");
        long embeddingModelId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/model-providers/" + providerId + "/models",
                        """
                        {
                          "name":"知识向量模型",
                          "capability":"EMBEDDING",
                          "modelName":"embedding-test",
                          "embeddingDimension":1024,
                          "status":"ENABLED"
                        }
                        """)
                        .body(), "id");
        long replacementEmbeddingModelId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/model-providers/" + providerId + "/models",
                        """
                        {
                          "name":"替换向量模型",
                          "capability":"EMBEDDING",
                          "modelName":"embedding-replacement",
                          "embeddingDimension":1024,
                          "status":"ENABLED"
                        }
                        """)
                        .body(), "id");

        HttpResponse<String> blankDescription = sendJson(
                "POST",
                "/api/admin/v1/knowledge-bases",
                """
                {
                  "name":"缺少说明",
                  "description":" ",
                  "embeddingModelConfigId":%d
                }
                """
                        .formatted(embeddingModelId));
        assertThat(blankDescription.statusCode()).isEqualTo(400);
        assertThat(blankDescription.body()).contains("requestId");

        HttpResponse<String> createKnowledgeBase = sendJson(
                "POST",
                "/api/admin/v1/knowledge-bases",
                """
                {
                  "name":"产品知识",
                  "description":"产品文档",
                  "embeddingModelConfigId":%d
                }
                """
                        .formatted(embeddingModelId));
        assertThat(createKnowledgeBase.statusCode()).isEqualTo(201);
        long knowledgeBaseId = jsonLong(createKnowledgeBase.body(), "id");

        byte[] content = "# 使用说明\n\nHaozGPT 支持可恢复知识处理。"
                .getBytes(StandardCharsets.UTF_8);
        HttpResponse<String> upload = sendMultipart(
                "/api/admin/v1/knowledge-bases/" + knowledgeBaseId + "/documents",
                "guide.md",
                "text/markdown",
                content);
        assertThat(upload.statusCode()).isEqualTo(201);
        assertThat(upload.body())
                .contains("\"processingStatus\":\"PENDING\"")
                .doesNotContain("objectKey", "bucket", "storageType");
        long documentId = jsonLong(upload.body(), "id");

        HttpResponse<String> documents = sendJson(
                "GET",
                "/api/admin/v1/knowledge-bases/" + knowledgeBaseId + "/documents",
                null);
        assertThat(documents.statusCode()).isEqualTo(200);
        assertThat(documents.body()).contains("guide.md", "\"processingStatus\":\"PENDING\"");
        assertStoredObjectAndRecoverableJob(knowledgeBaseId, documentId, content);

        knowledgeJobWorker.processNext();
        HttpResponse<String> indexedDocuments = sendJson(
                "GET",
                "/api/admin/v1/knowledge-bases/" + knowledgeBaseId + "/documents",
                null);
        assertThat(indexedDocuments.body())
                .contains("\"processingStatus\":\"AVAILABLE\"")
                .contains("\"activeIndexVersion\":1")
                .contains("\"chunkCount\":1")
                .contains("\"updatedAt\":");
        HttpResponse<String> retrieval = sendJson(
                "POST",
                "/api/admin/v1/knowledge-search",
                """
                {
                  "knowledgeBaseIds":[%d],
                  "query":"可恢复知识处理",
                  "mode":"HYBRID",
                  "citationTokenBudget":3000
                }
                """
                        .formatted(knowledgeBaseId));
        assertThat(retrieval.statusCode()).isEqualTo(200);
        assertThat(retrieval.body())
                .contains("\"insufficient\":false")
                .contains("\"documentName\":\"guide.md\"")
                .contains("\"headingPath\":\"使用说明\"")
                .contains("\"indexVersion\":1")
                .doesNotContain("sk-test-only");

        HttpResponse<String> queuedRebuild = sendJson(
                "PUT",
                "/api/admin/v1/knowledge-bases/" + knowledgeBaseId,
                """
                {
                  "name":"产品知识",
                  "description":"产品文档",
                  "status":"ACTIVE",
                  "embeddingModelConfigId":%d
                }
                """
                        .formatted(replacementEmbeddingModelId));
        assertThat(queuedRebuild.statusCode()).isEqualTo(200);
        assertThat(queuedRebuild.body())
                .contains("\"embeddingModelConfigId\":" + embeddingModelId)
                .contains("\"pendingEmbeddingModelConfigId\":"
                        + replacementEmbeddingModelId)
                .contains("\"embeddingRebuildStatus\":\"PENDING\"");
        assertThat(sendJson(
                        "POST",
                        "/api/admin/v1/knowledge-search",
                        """
                        {
                          "knowledgeBaseIds":[%d],
                          "query":"可恢复知识处理",
                          "mode":"HYBRID",
                          "citationTokenBudget":3000
                        }
                        """
                                .formatted(knowledgeBaseId))
                        .body())
                .contains("\"insufficient\":false");

        knowledgeJobWorker.processNext();
        HttpResponse<String> rebuiltKnowledgeBases = sendJson(
                "GET",
                "/api/admin/v1/knowledge-bases",
                null);
        assertThat(rebuiltKnowledgeBases.body())
                .contains("\"embeddingModelConfigId\":" + replacementEmbeddingModelId)
                .contains("\"activeIndexVersion\":2")
                .contains("\"pendingEmbeddingModelConfigId\":null")
                .contains("\"embeddingRebuildStatus\":\"IDLE\"");

        markDocumentFailed(documentId, 2);
        HttpResponse<String> retry = sendJson(
                "POST",
                "/api/admin/v1/knowledge-documents/" + documentId + "/retry",
                null);
        assertThat(retry.statusCode()).isEqualTo(200);
        assertThat(retry.body()).contains("\"processingStatus\":\"PENDING\"");

        markDocumentFailed(documentId, 3);
        HttpResponse<String> exhaustedRetry = sendJson(
                "POST",
                "/api/admin/v1/knowledge-documents/" + documentId + "/retry",
                null);
        assertThat(exhaustedRetry.statusCode()).isEqualTo(409);
        assertThat(exhaustedRetry.body())
                .contains("最多三次")
                .doesNotContain("sk-test-only");
        HttpResponse<String> exhaustedDocuments = sendJson(
                "GET",
                "/api/admin/v1/knowledge-bases/" + knowledgeBaseId + "/documents",
                null);
        assertThat(exhaustedDocuments.body())
                .contains("\"attemptCount\":3")
                .contains("\"maxAttempts\":3")
                .contains("\"retryable\":false");

        HttpResponse<String> missingDeletion = sendJson(
                "DELETE",
                "/api/admin/v1/knowledge-documents/9223372036854775807",
                null);
        assertThat(missingDeletion.statusCode()).isEqualTo(404);
        assertThat(missingDeletion.body())
                .contains("knowledge-document-not-found")
                .contains("知识文档不存在")
                .contains("requestId");
    }

    /**
     * 验证文档删除立即退出检索，外部清理失败可重试并最终清除全部资源。
     */
    @Test
    void deletesKnowledgeDocumentWithRecoverableCleanup() throws Exception {
        assertThat(sendJson(
                        "POST",
                        "/api/admin/v1/auth/login",
                        """
                        {"username":"admin","password":"Strong-password-2026"}
                        """)
                        .statusCode())
                .isEqualTo(200);
        long embeddingModelId = createEmbeddingModel("删除测试");
        long knowledgeBaseId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/knowledge-bases",
                        """
                        {
                          "name":"删除测试知识库",
                          "description":"验证可恢复删除",
                          "embeddingModelConfigId":%d
                        }
                        """
                                .formatted(embeddingModelId))
                        .body(), "id");
        HttpResponse<String> detail = sendJson(
                "GET",
                "/api/admin/v1/knowledge-bases/" + knowledgeBaseId,
                null);
        assertThat(detail.statusCode()).isEqualTo(200);
        assertThat(detail.body()).contains("\"name\":\"删除测试知识库\"");

        byte[] content = "# 删除验证\n\n该文档删除后不能再被检索。"
                .getBytes(StandardCharsets.UTF_8);
        HttpResponse<String> upload = sendMultipart(
                "/api/admin/v1/knowledge-bases/" + knowledgeBaseId + "/documents",
                "delete-me.md",
                "text/markdown",
                content);
        long documentId = jsonLong(upload.body(), "id");
        String objectKey = findDocumentObjectKey(documentId);
        knowledgeJobWorker.processNext();

        objectStorage.failNextDelete();
        HttpResponse<String> deletion = sendJson(
                "DELETE",
                "/api/admin/v1/knowledge-documents/" + documentId,
                null);
        assertThat(deletion.statusCode()).isEqualTo(202);
        assertThat(deletion.body()).contains("\"processingStatus\":\"DELETING\"");
        HttpResponse<String> immediateRetrieval = sendJson(
                "POST",
                "/api/admin/v1/knowledge-search",
                """
                {
                  "knowledgeBaseIds":[%d],
                  "query":"删除后不能检索",
                  "mode":"HYBRID",
                  "citationTokenBudget":3000
                }
                """
                        .formatted(knowledgeBaseId));
        assertThat(immediateRetrieval.body())
                .contains("\"insufficient\":true")
                .doesNotContain("delete-me.md");

        knowledgeJobWorker.processNext();
        HttpResponse<String> failedDocuments = sendJson(
                "GET",
                "/api/admin/v1/knowledge-bases/" + knowledgeBaseId + "/documents",
                null);
        assertThat(failedDocuments.body())
                .contains("\"processingStatus\":\"DELETE_FAILED\"")
                .contains("\"failedStage\":\"CLEANING_OBJECT\"")
                .contains("\"retryable\":true");

        HttpResponse<String> retry = sendJson(
                "POST",
                "/api/admin/v1/knowledge-documents/" + documentId + "/retry",
                null);
        assertThat(retry.statusCode()).isEqualTo(200);
        assertThat(retry.body()).contains("\"processingStatus\":\"DELETING\"");
        knowledgeJobWorker.processNext();

        HttpResponse<String> remainingDocuments = sendJson(
                "GET",
                "/api/admin/v1/knowledge-bases/" + knowledgeBaseId + "/documents",
                null);
        assertThat(remainingDocuments.body()).doesNotContain("delete-me.md");
        assertThat(objectStorage.content(objectKey)).isNull();
        assertDeletedResources(knowledgeBaseId, documentId);
    }

    /**
     * 验证知识导入批次可以完成暂存、参数保存、异步预览和稳定错误契约。
     */
    @Test
    void managesKnowledgeImportPreviewAndStableProblems() throws Exception {
        assertThat(sendJson(
                        "POST",
                        "/api/admin/v1/auth/login",
                        """
                        {"username":"admin","password":"Strong-password-2026"}
                        """)
                        .statusCode())
                .isEqualTo(200);
        long embeddingModelId = createEmbeddingModel("导入预览");
        long knowledgeBaseId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/knowledge-bases",
                        """
                        {
                          "name":"导入预览知识库",
                          "description":"验证四步导入预览",
                          "embeddingModelConfigId":%d
                        }
                        """
                                .formatted(embeddingModelId))
                        .body(), "id");

        HttpResponse<String> createdBatch = sendJson(
                "POST",
                "/api/admin/v1/knowledge-bases/" + knowledgeBaseId + "/import-batches",
                null);
        assertThat(createdBatch.statusCode()).isEqualTo(201);
        long batchId = jsonLong(createdBatch.body(), "id");

        HttpResponse<String> uploaded = sendMultipart(
                "/api/admin/v1/knowledge-import-batches/" + batchId + "/files",
                "files",
                "guide.md",
                "text/markdown",
                "# 产品\n\n支持四步导入。".getBytes(StandardCharsets.UTF_8));
        assertThat(uploaded.statusCode()).isEqualTo(200);
        assertThat(uploaded.body())
                .contains("guide.md")
                .contains("\"validationStatus\":\"VALID\"")
                .doesNotContain("objectKey", "bucket");

        HttpResponse<String> configured = sendJson(
                "PUT",
                "/api/admin/v1/knowledge-import-batches/" + batchId + "/parameters",
                """
                {
                  "processingMode":"CHUNK",
                  "chunkStrategy":"PARAGRAPH",
                  "maxTokens":800,
                  "overlapTokens":80,
                  "delimiterText":null,
                  "qaModelConfigId":null
                }
                """);
        assertThat(configured.statusCode()).isEqualTo(200);
        assertThat(configured.body())
                .contains("\"status\":\"CONFIGURED\"")
                .contains("\"previewGeneration\":1");

        HttpResponse<String> previewStarted = sendJson(
                "POST",
                "/api/admin/v1/knowledge-import-batches/" + batchId + "/preview",
                null);
        assertThat(previewStarted.statusCode()).isEqualTo(200);
        assertThat(previewStarted.body()).contains("\"status\":\"PREVIEWING\"");

        knowledgeImportJobWorker.processNext();
        HttpResponse<String> preview = sendJson(
                "GET",
                "/api/admin/v1/knowledge-import-batches/" + batchId
                        + "/preview?page=1&size=20",
                null);
        assertThat(preview.statusCode()).isEqualTo(200);
        assertThat(preview.body())
                .contains("\"batchStatus\":\"READY\"")
                .contains("\"itemType\":\"CHUNK\"")
                .contains("\"sourceChunkNumber\":1")
                .contains("\"headingPath\":\"产品\"")
                .contains("\"content\":\"支持四步导入。\"");

        String idempotencyKey = "11111111-1111-4111-8111-111111111111";
        HttpResponse<String> confirmed = sendJson(
                "POST",
                "/api/admin/v1/knowledge-import-batches/" + batchId + "/confirm",
                null,
                Map.of("Idempotency-Key", idempotencyKey));
        assertThat(confirmed.statusCode()).isEqualTo(200);
        assertThat(confirmed.body())
                .contains("\"status\":\"CONFIRMED\"")
                .contains("\"targetIndexVersion\":1");
        HttpResponse<String> repeatedConfirmation = sendJson(
                "POST",
                "/api/admin/v1/knowledge-import-batches/" + batchId + "/confirm",
                null,
                Map.of("Idempotency-Key", idempotencyKey));
        assertThat(repeatedConfirmation.statusCode()).isEqualTo(200);
        assertThat(repeatedConfirmation.body()).isEqualTo(confirmed.body());
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            assertThat(singleLong(
                    statement,
                    "SELECT COUNT(*) FROM knowledge_document WHERE import_batch_id = " + batchId))
                    .isEqualTo(1L);
        }

        knowledgeImportJobWorker.processNext();
        HttpResponse<String> importedDocuments = sendJson(
                "GET",
                "/api/admin/v1/knowledge-bases/" + knowledgeBaseId + "/documents",
                null);
        assertThat(importedDocuments.statusCode()).isEqualTo(200);
        assertThat(importedDocuments.body())
                .contains("\"processingStatus\":\"AVAILABLE\"")
                .contains("\"processingMode\":\"CHUNK\"")
                .contains("\"chunkStrategy\":\"PARAGRAPH\"")
                .contains("\"chunkCount\":1")
                .contains("\"qaPairCount\":0")
                .contains("\"activeIndexVersion\":1");
        HttpResponse<String> importedRetrieval = sendJson(
                "POST",
                "/api/admin/v1/knowledge-search",
                """
                {
                  "knowledgeBaseIds":[%d],
                  "query":"四步导入",
                  "mode":"HYBRID",
                  "citationTokenBudget":3000
                }
                """
                        .formatted(knowledgeBaseId));
        assertThat(importedRetrieval.statusCode()).isEqualTo(200);
        assertThat(importedRetrieval.body())
                .contains("\"insufficient\":false")
                .contains("\"documentName\":\"guide.md\"")
                .contains("\"headingPath\":\"产品\"");

        long expiredBatchId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/knowledge-bases/" + knowledgeBaseId + "/import-batches",
                        null)
                        .body(), "id");
        expireImportBatch(expiredBatchId);
        HttpResponse<String> expired = sendJson(
                "DELETE",
                "/api/admin/v1/knowledge-import-batches/" + expiredBatchId,
                null);
        assertThat(expired.statusCode()).isEqualTo(409);
        assertThat(expired.body())
                .contains("\"type\":\"urn:haozgpt:problem:knowledge-import-expired\"")
                .contains("requestId");

        long stateConflictBatchId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/knowledge-bases/" + knowledgeBaseId + "/import-batches",
                        null)
                        .body(), "id");
        updateImportBatchStatus(stateConflictBatchId, "ABANDONED");
        HttpResponse<String> stateConflict = sendJson(
                "POST",
                "/api/admin/v1/knowledge-import-batches/" + stateConflictBatchId + "/preview",
                null);
        assertThat(stateConflict.statusCode()).isEqualTo(409);
        assertThat(stateConflict.body())
                .contains("\"type\":\"urn:haozgpt:problem:knowledge-import-state-conflict\"")
                .contains("requestId");
    }

    /**
     * 验证内存对象存储替身支持新增治理契约。
     */
    @Test
    void supportsInMemoryObjectStorageGovernanceContract() {
        byte[] firstContent = "first".getBytes(StandardCharsets.UTF_8);
        byte[] nestedContent = "nested".getBytes(StandardCharsets.UTF_8);
        String firstObjectKey = "governance/z.txt";
        String nestedObjectKey = "governance/nested/a.txt";
        String copiedObjectKey = "governance/copied.txt";

        objectStorage.save(
                firstObjectKey,
                new ByteArrayInputStream(firstContent),
                firstContent.length,
                MediaType.TEXT_PLAIN_VALUE);
        objectStorage.save(
                nestedObjectKey,
                new ByteArrayInputStream(nestedContent),
                nestedContent.length,
                MediaType.TEXT_PLAIN_VALUE);

        assertThat(objectStorage.defaultBucket()).isEqualTo("knowledge");
        assertThat(objectStorage.list("knowledge", "governance/"))
                .extracting(StoredObject::objectKey)
                .containsExactly(nestedObjectKey, firstObjectKey);
        assertThat(objectStorage.exists("knowledge", firstObjectKey)).isTrue();
        assertThat(objectStorage.exists("knowledge", "governance/missing.txt")).isFalse();
        assertThat(objectStorage.capacity("knowledge", "governance/"))
                .isEqualTo(new StorageCapacity(firstContent.length + nestedContent.length, null));

        objectStorage.copy("knowledge", firstObjectKey, "knowledge", copiedObjectKey);

        assertThat(objectStorage.content(copiedObjectKey)).isEqualTo(firstContent);

        objectStorage.delete("knowledge", firstObjectKey);
        objectStorage.delete("knowledge", nestedObjectKey);
        objectStorage.delete("knowledge", copiedObjectKey);
    }

    /**
     * 验证数据库只登记隔离对象键，并创建可恢复处理任务。
     *
     * @param knowledgeBaseId 知识库主键
     * @param documentId 文档主键
     * @param expectedContent 原始文档内容
     */
    private void assertStoredObjectAndRecoverableJob(
            long knowledgeBaseId,
            long documentId,
            byte[] expectedContent) throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        """
                        SELECT document.bucket, document.object_key, document.content_hash,
                               job.index_version, job.status
                        FROM knowledge_document document
                        JOIN knowledge_job job ON job.document_id = document.id
                        WHERE document.id = %d
                        """
                                .formatted(documentId))) {
            assertThat(resultSet.next()).isTrue();
            String objectKey = resultSet.getString("object_key");
            assertThat(resultSet.getString("bucket")).isEqualTo("knowledge");
            assertThat(objectKey)
                    .startsWith("knowledge/" + knowledgeBaseId + "/" + documentId + "/")
                    .doesNotContain("guide.md");
            assertThat(resultSet.getString("content_hash")).hasSize(64);
            assertThat(resultSet.getLong("index_version")).isEqualTo(1L);
            assertThat(resultSet.getString("status")).isEqualTo("PENDING");
            assertThat(objectStorage.content(objectKey)).containsExactly(expectedContent);
            assertThat(resultSet.next()).isFalse();
        }
    }

    /**
     * 将文档和任务置为指定尝试次数的解析失败状态。
     *
     * @param documentId 文档主键
     * @param attemptCount 已尝试次数
     */
    private void markDocumentFailed(long documentId, int attemptCount) throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.executeUpdate(
                    """
                    UPDATE knowledge_document
                    SET processing_status = 'FAILED',
                        failed_stage = 'PARSING',
                        error_summary = '文档内容无法解析'
                    WHERE id = %d
                    """
                            .formatted(documentId));
            statement.executeUpdate(
                    """
                    UPDATE knowledge_job
                    SET status = 'FAILED',
                        stage = 'PARSING',
                        attempt_count = %d
                    WHERE document_id = %d
                      AND job_type = 'PROCESS_DOCUMENT'
                    """
                            .formatted(attemptCount, documentId));
        }
    }

    /**
     * 创建一组隔离的 Embedding 供应商和模型。
     *
     * @param prefix 测试名称前缀
     * @return Embedding 模型主键
     */
    private long createEmbeddingModel(String prefix) throws Exception {
        long providerId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/model-providers",
                        """
                        {
                          "name":"%s供应商",
                          "providerType":"OPENAI_COMPATIBLE",
                          "baseUrl":"http://127.0.0.1:1",
                          "apiKey":"sk-test-only",
                          "extensionConfig":{}
                        }
                        """
                                .formatted(prefix))
                        .body(), "id");
        return jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/model-providers/" + providerId + "/models",
                        """
                        {
                          "name":"%s向量模型",
                          "capability":"EMBEDDING",
                          "modelName":"embedding-delete-test",
                          "embeddingDimension":1024,
                          "status":"ENABLED"
                        }
                        """
                                .formatted(prefix))
                        .body(), "id");
    }

    /**
     * 查询文档对象键供删除后断言。
     *
     * @param documentId 文档主键
     * @return 对象键
     */
    private String findDocumentObjectKey(long documentId) throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        "SELECT object_key FROM knowledge_document WHERE id = " + documentId)) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getString(1);
        }
    }

    /**
     * 验证删除成功后只保留文档墓碑和任务审计。
     *
     * @param knowledgeBaseId 知识库主键
     * @param documentId 文档主键
     */
    private void assertDeletedResources(long knowledgeBaseId, long documentId) throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            assertThat(singleString(
                    statement,
                    "SELECT processing_status FROM knowledge_document WHERE id = " + documentId))
                    .isEqualTo("DELETED");
            assertThat(singleLong(
                    statement,
                    "SELECT COUNT(*) FROM knowledge_chunk WHERE document_id = " + documentId))
                    .isZero();
            assertThat(singleLong(
                    statement,
                    """
                    SELECT COUNT(*)
                    FROM vector_record
                    WHERE namespace = 'KNOWLEDGE'
                      AND scope_id = %d
                    """
                            .formatted(knowledgeBaseId)))
                    .isZero();
            assertThat(singleString(
                    statement,
                    """
                    SELECT status
                    FROM knowledge_job
                    WHERE document_id = %d
                      AND job_type = 'DELETE_DOCUMENT'
                    """
                            .formatted(documentId)))
                    .isEqualTo("SUCCEEDED");
        }
    }

    /**
     * 将导入批次调整为已经过期。
     *
     * @param batchId 批次主键
     */
    private void expireImportBatch(long batchId) throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.executeUpdate(
                    """
                    UPDATE knowledge_import_batch
                    SET expires_at = CURRENT_TIMESTAMP - INTERVAL '1 minute'
                    WHERE id = %d
                    """
                            .formatted(batchId));
        }
    }

    /**
     * 更新导入批次状态以验证状态冲突契约。
     *
     * @param batchId 批次主键
     * @param status 目标状态
     */
    private void updateImportBatchStatus(long batchId, String status) throws Exception {
        try (Connection connection = dataSource.getConnection();
                var statement = connection.prepareStatement(
                        "UPDATE knowledge_import_batch SET status = ? WHERE id = ?")) {
            statement.setString(1, status);
            statement.setLong(2, batchId);
            statement.executeUpdate();
        }
    }

    /**
     * 执行只返回一行文本的测试查询。
     *
     * @param statement JDBC 语句
     * @param sql 查询语句
     * @return 文本结果
     */
    private String singleString(Statement statement, String sql) throws Exception {
        try (ResultSet resultSet = statement.executeQuery(sql)) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getString(1);
        }
    }

    /**
     * 执行只返回一行数值的测试查询。
     *
     * @param statement JDBC 语句
     * @param sql 查询语句
     * @return 数值结果
     */
    private long singleLong(Statement statement, String sql) throws Exception {
        try (ResultSet resultSet = statement.executeQuery(sql)) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getLong(1);
        }
    }

    /**
     * 发送携带管理员 Cookie 和可信来源的 JSON 请求。
     *
     * @param method HTTP 方法
     * @param path 请求路径
     * @param body 可选 JSON 请求体
     * @return HTTP 响应
     */
    private HttpResponse<String> sendJson(String method, String path, String body)
            throws Exception {
        return sendJson(method, path, body, Map.of());
    }

    /**
     * 发送携带管理员 Cookie、可信来源和附加请求头的 JSON 请求。
     *
     * @param method HTTP 方法
     * @param path 请求路径
     * @param body 可选 JSON 请求体
     * @param headers 附加请求头
     * @return HTTP 响应
     */
    private HttpResponse<String> sendJson(
            String method,
            String path,
            String body,
            Map<String, String> headers)
            throws Exception {
        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + path));
        if (body != null) {
            requestBuilder.header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        }
        if (!"GET".equals(method)) {
            requestBuilder.header(HttpHeaders.ORIGIN, PUBLIC_ORIGIN);
        }
        headers.forEach(requestBuilder::header);
        HttpRequest.BodyPublisher publisher = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body);
        return httpClient.send(
                requestBuilder.method(method, publisher).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 发送只包含一个文件字段的 multipart 请求。
     *
     * @param path 请求路径
     * @param fileName 文件名
     * @param contentType 内容类型
     * @param content 文件内容
     * @return HTTP 响应
     */
    private HttpResponse<String> sendMultipart(
            String path,
            String fileName,
            String contentType,
            byte[] content) throws Exception {
        return sendMultipart(path, "file", fileName, contentType, content);
    }

    /**
     * 发送只包含一个指定名称文件字段的 multipart 请求。
     *
     * @param path 请求路径
     * @param fieldName 文件字段名
     * @param fileName 文件名
     * @param contentType 内容类型
     * @param content 文件内容
     * @return HTTP 响应
     */
    private HttpResponse<String> sendMultipart(
            String path,
            String fieldName,
            String fileName,
            String contentType,
            byte[] content) throws Exception {
        String boundary = "haozgpt-test-boundary";
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(("Content-Disposition: form-data; name=\"" + fieldName + "\"; filename=\""
                        + fileName
                        + "\"\r\n")
                .getBytes(StandardCharsets.UTF_8));
        body.write(("Content-Type: " + contentType + "\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8));
        body.write(content);
        body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + path))
                .header(HttpHeaders.ORIGIN, PUBLIC_ORIGIN)
                .header(HttpHeaders.CONTENT_TYPE, "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 从 JSON 响应中读取数值字段。
     *
     * @param json JSON 文本
     * @param fieldName 字段名
     * @return 数值
     */
    private long jsonLong(String json, String fieldName) throws IOException {
        JsonNode root = objectMapper.readTree(json);
        assertThat(root.path(fieldName).isIntegralNumber()).as(json).isTrue();
        return root.path(fieldName).asLong();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestStorageConfiguration {

        /**
         * 使用内存对象存储隔离 Knowledge HTTP 集成测试。
         *
         * @return 测试对象存储
         */
        @Bean
        TestObjectStorage testObjectStorage() {
            return new TestObjectStorage();
        }

        /**
         * 使用固定向量模型隔离外部模型服务。
         *
         * @return 测试模型注册表
         */
        @Bean
        ModelClientRegistry testModelClientRegistry() {
            return new ModelClientRegistry(List.of(new TestEmbeddingModelClient()));
        }
    }

    static final class TestObjectStorage implements ObjectStorage {

        private static final String BUCKET = "knowledge";
        private final Map<String, byte[]> objects = new ConcurrentHashMap<>();
        private final AtomicBoolean failNextDelete = new AtomicBoolean();

        /**
         * 返回测试对象存储使用的默认桶。
         *
         * @return 默认存储桶
         */
        @Override
        public String defaultBucket() {
            return BUCKET;
        }

        /**
         * 按对象键前缀返回稳定排序的测试对象列表。
         *
         * @param bucket 存储桶
         * @param prefix 可选对象键前缀
         * @return 对象摘要列表
         */
        @Override
        public List<StoredObject> list(String bucket, String prefix) {
            if (!BUCKET.equals(bucket)) {
                return List.of();
            }
            String effectivePrefix = prefix == null ? "" : prefix;
            return objects.keySet().stream()
                    .filter(objectKey -> objectKey.startsWith(effectivePrefix))
                    .sorted()
                    .map(objectKey -> metadata(bucket, objectKey))
                    .toList();
        }

        /**
         * 判断测试对象存储中是否存在指定对象。
         *
         * @param bucket 存储桶
         * @param objectKey 对象键
         * @return 对象存在时返回 true
         */
        @Override
        public boolean exists(String bucket, String objectKey) {
            return BUCKET.equals(bucket) && objects.containsKey(objectKey);
        }

        /**
         * 统计匹配前缀的测试对象总字节数。
         *
         * @param bucket 存储桶
         * @param prefix 可选对象键前缀
         * @return 已用容量和未知的总容量
         */
        @Override
        public StorageCapacity capacity(String bucket, String prefix) {
            long usedBytes = list(bucket, prefix).stream()
                    .mapToLong(StoredObject::size)
                    .sum();
            return new StorageCapacity(usedBytes, null);
        }

        /**
         * 在测试对象存储中复制对象内容。
         *
         * @param sourceBucket 源存储桶
         * @param sourceObjectKey 源对象键
         * @param targetBucket 目标存储桶
         * @param targetObjectKey 目标对象键
         */
        @Override
        public void copy(
                String sourceBucket,
                String sourceObjectKey,
                String targetBucket,
                String targetObjectKey) {
            byte[] sourceContent = objects.get(sourceObjectKey);
            if (!BUCKET.equals(sourceBucket)
                    || !BUCKET.equals(targetBucket)
                    || sourceContent == null) {
                throw new ObjectStorageException(
                        ObjectStorageErrorCode.NOT_FOUND,
                        "测试对象不存在");
            }
            objects.put(targetObjectKey, sourceContent.clone());
        }

        /**
         * 将上传流保存到测试内存对象存储。
         *
         * @param bucket 存储桶
         * @param objectKey 对象键
         * @param inputStream 内容流
         * @param contentLength 内容字节数
         * @param contentType 内容类型
         * @return 对象元数据
         */
        @Override
        public StoredObject save(
                String bucket,
                String objectKey,
                InputStream inputStream,
                long contentLength,
                String contentType) {
            if (!BUCKET.equals(bucket)) {
                throw new ObjectStorageException(
                        ObjectStorageErrorCode.INVALID_REQUEST,
                        "测试对象存储桶无效");
            }
            try {
                byte[] content = inputStream.readAllBytes();
                objects.put(objectKey, content);
                return new StoredObject(
                        StorageType.MINIO,
                        bucket,
                        objectKey,
                        contentType,
                        content.length,
                        "test-etag");
            } catch (IOException exception) {
                throw new IllegalStateException("测试对象存储读取失败", exception);
            }
        }

        /**
         * 打开测试对象读取流。
         *
         * @param bucket 存储桶
         * @param objectKey 对象键
         * @return 对象读取流
         */
        @Override
        public InputStream open(String bucket, String objectKey) {
            return new ByteArrayInputStream(objects.get(objectKey));
        }

        /**
         * 返回测试对象元数据。
         *
         * @param bucket 存储桶
         * @param objectKey 对象键
         * @return 对象元数据
         */
        @Override
        public StoredObject metadata(String bucket, String objectKey) {
            byte[] content = objects.get(objectKey);
            return new StoredObject(
                    StorageType.MINIO,
                    BUCKET,
                    objectKey,
                    MediaType.APPLICATION_OCTET_STREAM_VALUE,
                    content.length,
                    "test-etag");
        }

        /**
         * 删除测试对象。
         *
         * @param bucket 存储桶
         * @param objectKey 对象键
         */
        @Override
        public void delete(String bucket, String objectKey) {
            if (failNextDelete.compareAndSet(true, false)) {
                throw new ObjectStorageException(
                        ObjectStorageErrorCode.UNAVAILABLE,
                        "测试对象存储删除失败");
            }
            objects.remove(objectKey);
        }

        /**
         * 让下一次删除调用失败一次。
         */
        void failNextDelete() {
            failNextDelete.set(true);
        }

        /**
         * 返回指定对象内容供测试断言。
         *
         * @param objectKey 对象键
         * @return 对象内容
         */
        byte[] content(String objectKey) {
            return objects.get(objectKey);
        }
    }

    static final class TestEmbeddingModelClient implements EmbeddingModelClient {

        /**
         * 声明测试客户端对应 OpenAI-compatible 供应商。
         *
         * @return 供应商类型
         */
        @Override
        public ProviderType providerType() {
            return ProviderType.OPENAI_COMPATIBLE;
        }

        /**
         * 声明测试客户端只支持 Embedding。
         *
         * @return 模型能力
         */
        @Override
        public Set<ModelCapability> supportedCapabilities() {
            return Set.of(ModelCapability.EMBEDDING);
        }

        /**
         * 按输入顺序返回固定 1024 维向量。
         *
         * @param config 模型运行配置
         * @param request Embedding 请求
         * @return 固定向量结果
         */
        @Override
        public EmbeddingResult embed(
                ModelClientConfig config,
                EmbeddingRequest request) {
            List<EmbeddingItem> items = new ArrayList<>();
            for (int index = 0; index < request.inputs().size(); index++) {
                List<Double> vector =
                        new ArrayList<>(Collections.nCopies(1024, 0.0D));
                vector.set(0, 1.0D);
                items.add(new EmbeddingItem(index, vector));
            }
            return new EmbeddingResult(items);
        }
    }
}
