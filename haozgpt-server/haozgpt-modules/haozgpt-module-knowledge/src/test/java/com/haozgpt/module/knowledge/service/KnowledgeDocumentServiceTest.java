package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.knowledge.repository.KnowledgeRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository.DocumentRecord;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository.KnowledgeBaseRecord;
import com.haozgpt.storage.core.exception.ObjectStorageErrorCode;
import com.haozgpt.storage.core.exception.ObjectStorageException;
import com.haozgpt.storage.core.model.StorageType;
import com.haozgpt.storage.core.model.StoredObject;
import com.haozgpt.storage.core.port.ObjectStorage;
import com.haozgpt.web.error.HaozGptProblemException;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class KnowledgeDocumentServiceTest {

    private static final byte[] CONTENT =
            "# HaozGPT\n\n可恢复知识处理。".getBytes(StandardCharsets.UTF_8);

    private final KnowledgeRepository repository = mock(KnowledgeRepository.class);
    private final ObjectStorage objectStorage = mock(ObjectStorage.class);
    private final KnowledgeDocumentService service = new KnowledgeDocumentService(
            repository,
            objectStorage,
            new DocumentUploadValidator());

    /**
     * 验证上传成功后对象 Key 按知识库和文档隔离，并创建处理任务。
     */
    @Test
    void uploadsStreamAndCreatesRecoverableJob() throws Exception {
        when(repository.findKnowledgeBase(7L)).thenReturn(Optional.of(activeKnowledgeBase()));
        when(repository.createUploadingDocument(
                        eq(7L), eq("guide.md"), eq("text/markdown"), eq((long) CONTENT.length), any()))
                .thenReturn(41L);
        AtomicReference<String> savedKey = new AtomicReference<>();
        when(objectStorage.save(any(), any(), eq((long) CONTENT.length), eq("text/markdown")))
                .thenAnswer(invocation -> {
                    String objectKey = invocation.getArgument(0);
                    InputStream inputStream = invocation.getArgument(1);
                    savedKey.set(objectKey);
                    assertThat(inputStream.readAllBytes()).isEqualTo(CONTENT);
                    return new StoredObject(
                            StorageType.MINIO,
                            "knowledge",
                            objectKey,
                            "text/markdown",
                            CONTENT.length,
                            "etag-1");
                });
        when(repository.nextIndexVersion(7L)).thenReturn(3L);

        var document = service.upload(
                7L,
                "guide.md",
                "text/markdown",
                CONTENT.length,
                new ByteArrayInputStream(CONTENT));

        assertThat(savedKey.get())
                .startsWith("knowledge/7/41/")
                .doesNotContain("guide.md");
        assertThat(document.id()).isEqualTo(41L);
        assertThat(document.processingStatus()).isEqualTo("PENDING");
        assertThat(document.retryable()).isFalse();
        assertThat(document.attemptCount()).isZero();
        assertThat(document.maxAttempts()).isEqualTo(3);
        assertThat(document)
                .extracting("processingMode", "chunkStrategy", "qaPairCount")
                .containsExactly("CHUNK", "LEGACY_DEFAULT", 0);

        verify(repository).assignObjectKey(41L, savedKey.get());
        ArgumentCaptor<String> hashCaptor = ArgumentCaptor.forClass(String.class);
        verify(repository).completeUpload(
                eq(41L),
                eq(StorageType.MINIO.name()),
                eq("knowledge"),
                eq(savedKey.get()),
                eq("text/markdown"),
                eq((long) CONTENT.length),
                hashCaptor.capture());
        assertThat(hashCaptor.getValue()).hasSize(64);
        verify(repository).createProcessingJob(41L, 3L);
    }

    /**
     * 验证对象存储失败时保留上传失败阶段且不创建处理任务。
     */
    @Test
    void keepsFailedUploadWithoutCreatingJob() {
        when(repository.findKnowledgeBase(7L)).thenReturn(Optional.of(activeKnowledgeBase()));
        when(repository.createUploadingDocument(
                        eq(7L), eq("guide.md"), eq("text/markdown"), eq((long) CONTENT.length), any()))
                .thenReturn(41L);
        doThrow(new ObjectStorageException(
                        ObjectStorageErrorCode.UNAVAILABLE,
                        "对象存储服务不可用"))
                .when(objectStorage)
                .save(any(), any(), eq((long) CONTENT.length), eq("text/markdown"));

        assertThatThrownBy(() -> service.upload(
                        7L,
                        "guide.md",
                        "text/markdown",
                        CONTENT.length,
                        new ByteArrayInputStream(CONTENT)))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessage("原文件保存失败，请稍后重试");

        verify(repository).markDocumentFailed(
                41L,
                "UPLOAD",
                "对象存储服务暂时不可用");
        verify(repository, never()).createProcessingJob(anyLong(), anyLong());
    }

    /**
     * 验证删除请求原子进入删除中状态并创建异步清理任务。
     */
    @Test
    void queuesDocumentDeletion() {
        when(repository.findDocument(41L))
                .thenReturn(document("AVAILABLE", null, null, 3L))
                .thenReturn(document("DELETING", null, null, 3L));
        when(repository.queueDocumentDeletion(41L)).thenReturn(true);

        var result = service.delete(41L);

        assertThat(result.processingStatus()).isEqualTo("DELETING");
        assertThat(result.retryable()).isFalse();
        verify(repository).queueDocumentDeletion(41L);
    }

    /**
     * 验证删除失败文档沿用原重试入口恢复删除任务。
     */
    @Test
    void retriesFailedDocumentDeletion() {
        when(repository.findDocument(41L))
                .thenReturn(document(
                        "DELETE_FAILED",
                        "CLEANING_OBJECT",
                        "对象存储服务暂时不可用",
                        3L))
                .thenReturn(document("DELETING", null, null, 3L));
        when(repository.retryLatestDeletionJob(41L)).thenReturn(1);

        var result = service.retry(41L);

        assertThat(result.processingStatus()).isEqualTo("DELETING");
        verify(repository).retryLatestDeletionJob(41L);
        verify(repository).updateDocumentStatus(41L, "DELETING");
    }

    /**
     * 验证达到最大尝试次数的失败文档不再暴露重试入口。
     */
    @Test
    void hidesRetryAfterMaximumAttempts() {
        when(repository.findKnowledgeBase(7L)).thenReturn(Optional.of(activeKnowledgeBase()));
        when(repository.findDocuments(7L)).thenReturn(java.util.List.of(document(
                "FAILED",
                "INDEXING",
                "任务执行超过最大尝试次数",
                3L,
                3)));

        var result = service.listDocuments(7L).getFirst();

        assertThat(result.retryable()).isFalse();
        assertThat(result.attemptCount()).isEqualTo(3);
        assertThat(result.maxAttempts()).isEqualTo(3);
    }

    /**
     * 验证不存在的文档操作返回稳定的 404 业务错误。
     */
    @Test
    void returnsNotFoundProblemForMissingDocument() {
        when(repository.findDocument(404L))
                .thenThrow(new IllegalArgumentException("知识文档不存在"));

        assertThatThrownBy(() -> service.delete(404L))
                .isInstanceOfSatisfying(HaozGptProblemException.class, exception -> {
                    assertThat(exception.status().value()).isEqualTo(404);
                    assertThat(exception.type()).isEqualTo("knowledge-document-not-found");
                    assertThat(exception.getMessage()).isEqualTo("知识文档不存在");
                });
    }

    /**
     * 创建可上传文档的活动知识库记录。
     *
     * @return 活动知识库
     */
    private KnowledgeBaseRecord activeKnowledgeBase() {
        return new KnowledgeBaseRecord(
                7L,
                "产品知识",
                null,
                3L,
                "ACTIVE",
                null,
                null,
                "IDLE",
                null);
    }

    /**
     * 创建固定文档记录。
     *
     * @param status 文档状态
     * @param failedStage 失败阶段
     * @param errorSummary 错误摘要
     * @param activeIndexVersion 活动索引版本
     * @return 文档记录
     */
    private DocumentRecord document(
            String status,
            String failedStage,
            String errorSummary,
            Long activeIndexVersion) {
        return document(status, failedStage, errorSummary, activeIndexVersion, 0);
    }

    /**
     * 创建带尝试次数的固定文档记录。
     *
     * @param status 文档状态
     * @param failedStage 失败阶段
     * @param errorSummary 错误摘要
     * @param activeIndexVersion 活动索引版本
     * @param attemptCount 已尝试次数
     * @return 文档记录
     */
    private DocumentRecord document(
            String status,
            String failedStage,
            String errorSummary,
            Long activeIndexVersion,
            int attemptCount) {
        return new DocumentRecord(
                41L,
                7L,
                "guide.md",
                "MINIO",
                "knowledge",
                "knowledge/7/41/object",
                "text/markdown",
                32L,
                "hash",
                status,
                failedStage,
                errorSummary,
                activeIndexVersion,
                0,
                null,
                attemptCount);
    }
}
