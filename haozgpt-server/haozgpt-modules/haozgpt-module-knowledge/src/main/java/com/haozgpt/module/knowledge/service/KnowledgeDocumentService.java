package com.haozgpt.module.knowledge.service;

import com.haozgpt.module.knowledge.repository.KnowledgeRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository.DocumentRecord;
import com.haozgpt.storage.core.exception.ObjectStorageErrorCode;
import com.haozgpt.storage.core.exception.ObjectStorageException;
import com.haozgpt.storage.core.model.StoredObject;
import com.haozgpt.storage.core.port.ObjectStorage;
import com.haozgpt.web.error.HaozGptProblemException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KnowledgeDocumentService {

    private static final int MAX_ATTEMPTS = 3;

    private final KnowledgeRepository repository;
    private final ObjectStorage objectStorage;
    private final DocumentUploadValidator uploadValidator;

    /**
     * 创建文档上传服务。
     *
     * @param repository 知识库仓储
     * @param objectStorage 对象存储端口
     * @param uploadValidator 上传校验器
     */
    public KnowledgeDocumentService(
            KnowledgeRepository repository,
            ObjectStorage objectStorage,
            DocumentUploadValidator uploadValidator) {
        this.repository = repository;
        this.objectStorage = objectStorage;
        this.uploadValidator = uploadValidator;
    }

    /**
     * 查询知识库下的全部文档。
     *
     * @param knowledgeBaseId 知识库主键
     * @return 文档视图
     */
    public List<DocumentView> listDocuments(long knowledgeBaseId) {
        requireKnowledgeBase(knowledgeBaseId);
        return repository.findDocuments(knowledgeBaseId).stream().map(this::toView).toList();
    }

    /**
     * 流式保存原始文档并创建可恢复处理任务。
     *
     * @param knowledgeBaseId 知识库主键
     * @param fileName 原始文件名
     * @param contentType 内容类型
     * @param contentLength 声明的内容字节数
     * @param inputStream 上传输入流
     * @return 上传后的文档状态
     */
    public DocumentView upload(
            long knowledgeBaseId,
            String fileName,
            String contentType,
            long contentLength,
            InputStream inputStream) {
        requireKnowledgeBase(knowledgeBaseId);
        uploadValidator.validate(fileName, contentType, contentLength);
        String temporaryObjectKey = "pending/" + UUID.randomUUID();
        long documentId = repository.createUploadingDocument(
                knowledgeBaseId,
                fileName,
                contentType,
                contentLength,
                temporaryObjectKey);
        String objectKey = "knowledge/%d/%d/%s"
                .formatted(knowledgeBaseId, documentId, UUID.randomUUID());
        repository.assignObjectKey(documentId, objectKey);

        StoredObject storedObject;
        CountingDigestInputStream uploadStream = new CountingDigestInputStream(inputStream);
        try {
            storedObject = objectStorage.save(
                    objectKey,
                    uploadStream,
                    contentLength,
                    contentType);
        } catch (ObjectStorageException exception) {
            repository.markDocumentFailed(
                    documentId,
                    "UPLOAD",
                    storageErrorSummary(exception.code()));
            throw new HaozGptProblemException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "document-storage-unavailable",
                    "文档上传失败",
                    "原文件保存失败，请稍后重试");
        }

        if (uploadStream.byteCount() != contentLength) {
            deleteQuietly(storedObject.bucket(), storedObject.objectKey());
            repository.markDocumentFailed(documentId, "UPLOAD", "上传文件大小与声明不一致");
            throw new HaozGptProblemException(
                    HttpStatus.BAD_REQUEST,
                    "document-size-mismatch",
                    "文档上传失败",
                    "上传文件大小与声明不一致");
        }

        try {
            repository.completeUpload(
                    documentId,
                    storedObject.storageType().name(),
                    storedObject.bucket(),
                    storedObject.objectKey(),
                    storedObject.contentType(),
                    storedObject.size(),
                    uploadStream.hexDigest());
            long indexVersion = repository.nextIndexVersion(knowledgeBaseId);
            repository.createProcessingJob(documentId, indexVersion);
            return new DocumentView(
                    documentId,
                    knowledgeBaseId,
                    fileName,
                    storedObject.contentType(),
                    storedObject.size(),
                    "PENDING",
                    null,
                    null,
                    false,
                    null,
                    "CHUNK",
                    "LEGACY_DEFAULT",
                    0,
                    0,
                    0,
                    MAX_ATTEMPTS,
                    Instant.now());
        } catch (RuntimeException exception) {
            deleteQuietly(storedObject.bucket(), storedObject.objectKey());
            repository.markDocumentFailed(documentId, "UPLOAD", "文档元数据登记失败");
            throw exception;
        }
    }

    /**
     * 将失败的处理任务重新置为待领取。
     *
     * @param documentId 文档主键
     * @return 更新后的文档状态
     */
    @Transactional
    public DocumentView retry(long documentId) {
        DocumentRecord document = requireDocument(documentId);
        if ("DELETE_FAILED".equals(document.processingStatus())) {
            int updated = repository.retryLatestDeletionJob(documentId);
            if (updated == 0) {
                throw invalidRetry("该文档已达到最多三次删除尝试次数");
            }
            repository.updateDocumentStatus(documentId, "DELETING");
            return toView(repository.findDocument(documentId));
        }
        if (!"FAILED".equals(document.processingStatus())) {
            throw invalidRetry("只有失败文档可以重试");
        }
        if ("UPLOAD".equals(document.failedStage())) {
            throw invalidRetry("原文件未保存，请重新上传");
        }
        int updated = repository.retryLatestJob(documentId);
        if (updated == 0) {
            throw invalidRetry("该文档已达到最多三次处理次数");
        }
        repository.updateDocumentStatus(documentId, "PENDING");
        return toView(repository.findDocument(documentId));
    }

    /**
     * 将稳定状态文档置为删除中并创建异步清理任务。
     *
     * @param documentId 文档主键
     * @return 删除中的文档状态
     */
    @Transactional
    public DocumentView delete(long documentId) {
        DocumentRecord document = requireDocument(documentId);
        if (!List.of("AVAILABLE", "FAILED").contains(document.processingStatus())) {
            throw new HaozGptProblemException(
                    HttpStatus.CONFLICT,
                    "knowledge-document-delete-conflict",
                    "文档暂时无法删除",
                    "只能删除处理完成或处理失败的文档");
        }
        if (!repository.queueDocumentDeletion(documentId)) {
            throw new HaozGptProblemException(
                    HttpStatus.CONFLICT,
                    "knowledge-document-delete-conflict",
                    "文档暂时无法删除",
                    "文档状态已变化，请刷新后重试");
        }
        return toView(repository.findDocument(documentId));
    }

    /**
     * 确保目标知识库存在且未归档。
     *
     * @param knowledgeBaseId 知识库主键
     */
    private void requireKnowledgeBase(long knowledgeBaseId) {
        repository.findKnowledgeBase(knowledgeBaseId)
                .filter(knowledgeBase -> "ACTIVE".equals(knowledgeBase.status()))
                .orElseThrow(() -> new HaozGptProblemException(
                        HttpStatus.NOT_FOUND,
                        "knowledge-base-not-found",
                        "知识库不存在",
                        "知识库不存在或已归档"));
    }

    /**
     * 查询目标文档，并将仓储不存在异常转换为稳定的业务错误。
     *
     * @param documentId 文档主键
     * @return 文档记录
     */
    private DocumentRecord requireDocument(long documentId) {
        try {
            return repository.findDocument(documentId);
        } catch (IllegalArgumentException exception) {
            throw new HaozGptProblemException(
                    HttpStatus.NOT_FOUND,
                    "knowledge-document-not-found",
                    "知识文档不存在",
                    "知识文档不存在");
        }
    }

    /**
     * 将对象存储错误转换为固定脱敏摘要。
     *
     * @param errorCode 对象存储错误码
     * @return 脱敏错误摘要
     */
    private String storageErrorSummary(ObjectStorageErrorCode errorCode) {
        return errorCode == ObjectStorageErrorCode.UNAVAILABLE
                ? "对象存储服务暂时不可用"
                : "原文件保存失败";
    }

    /**
     * 尽力删除已经写入但未能登记的对象。
     *
     * @param bucket 存储桶
     * @param objectKey 对象键
     */
    private void deleteQuietly(String bucket, String objectKey) {
        try {
            objectStorage.delete(bucket, objectKey);
        } catch (ObjectStorageException ignored) {
            // 原数据库错误仍是主失败，遗留对象可由后续运维清理。
        }
    }

    /**
     * 将数据库记录转换为管理页面视图。
     *
     * @param document 文档记录
     * @return 文档视图
     */
    private DocumentView toView(DocumentRecord document) {
        boolean retryable = (("FAILED".equals(document.processingStatus())
                        && !"UPLOAD".equals(document.failedStage()))
                || "DELETE_FAILED".equals(document.processingStatus()))
                && document.attemptCount() < MAX_ATTEMPTS;
        return new DocumentView(
                document.id(),
                document.knowledgeBaseId(),
                document.fileName(),
                document.contentType(),
                document.contentSize(),
                document.processingStatus(),
                document.failedStage(),
                document.errorSummary(),
                retryable,
                document.activeIndexVersion(),
                document.processingMode(),
                document.chunkStrategy(),
                document.qaPairCount(),
                document.chunkCount(),
                document.attemptCount(),
                MAX_ATTEMPTS,
                document.updatedAt());
    }

    /**
     * 创建稳定的失败重试错误。
     *
     * @param detail 错误说明
     * @return 重试错误
     */
    private HaozGptProblemException invalidRetry(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "document-not-retryable",
                "文档无法重试",
                detail);
    }

    public record DocumentView(
            long id,
            long knowledgeBaseId,
            String fileName,
            String contentType,
            long contentSize,
            String processingStatus,
            String failedStage,
            String errorSummary,
            boolean retryable,
            Long activeIndexVersion,
            String processingMode,
            String chunkStrategy,
            int qaPairCount,
            int chunkCount,
            int attemptCount,
            int maxAttempts,
            Instant updatedAt) {
    }

    private static final class CountingDigestInputStream extends FilterInputStream {

        private final MessageDigest messageDigest;
        private final DigestInputStream digestInputStream;
        private long byteCount;

        /**
         * 创建同时统计字节和计算 SHA-256 的上传流。
         *
         * @param inputStream 原始上传流
         */
        private CountingDigestInputStream(InputStream inputStream) {
            super(inputStream);
            try {
                messageDigest = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException exception) {
                throw new IllegalStateException("当前 Java 运行时不支持 SHA-256", exception);
            }
            digestInputStream = new DigestInputStream(inputStream, messageDigest);
        }

        /**
         * 顺序读取一个字节并累计实际长度。
         *
         * @return 当前字节，读完后返回 -1
         */
        @Override
        public int read() throws IOException {
            int value = digestInputStream.read();
            if (value >= 0) {
                byteCount++;
            }
            return value;
        }

        /**
         * 顺序读取一段字节并累计实际长度。
         *
         * @param buffer 目标缓冲区
         * @param offset 写入起点
         * @param length 最大读取长度
         * @return 实际读取长度，读完后返回 -1
         */
        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int count = digestInputStream.read(buffer, offset, length);
            if (count > 0) {
                byteCount += count;
            }
            return count;
        }

        /**
         * 关闭底层上传流。
         */
        @Override
        public void close() throws IOException {
            digestInputStream.close();
        }

        /**
         * 返回对象存储实际消费的字节数。
         *
         * @return 实际字节数
         */
        private long byteCount() {
            return byteCount;
        }

        /**
         * 返回已经完成的 SHA-256 十六进制值。
         *
         * @return 内容哈希
         */
        private String hexDigest() {
            return HexFormat.of().formatHex(messageDigest.digest());
        }
    }
}
