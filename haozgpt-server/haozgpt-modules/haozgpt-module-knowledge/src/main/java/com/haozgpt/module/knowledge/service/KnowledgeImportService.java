package com.haozgpt.module.knowledge.service;

import com.haozgpt.module.knowledge.document.ChunkStrategy;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.ConfirmationRecord;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.ImportBatchRecord;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.ImportFileRecord;
import com.haozgpt.module.knowledge.repository.KnowledgeImportRepository.PreviewItemRecord;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository;
import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.module.system.api.ExternalServiceConfigurationApi;
import com.haozgpt.module.system.api.ExternalServiceConfigurationSnapshot;
import com.haozgpt.module.system.api.ModelRuntimeConfiguration;
import com.haozgpt.module.system.api.ModelRuntimeConfigurationService;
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
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

/**
 * 知识库四步导入的批次管理服务。
 */
@Service
public class KnowledgeImportService {

    private static final int MAX_PREVIEW_PAGE_SIZE = 100;

    private final KnowledgeImportRepository importRepository;
    private final KnowledgeRepository knowledgeRepository;
    private final ObjectStorage objectStorage;
    private final DocumentUploadValidator uploadValidator;
    private final CurrentAdministratorApi currentAdministratorApi;
    private final ModelRuntimeConfigurationService modelConfigurationService;
    private final ExternalServiceConfigurationApi externalServiceConfigurationApi;
    private final ObjectMapper objectMapper;
    private final Duration batchExpiry;

    /**
     * 创建知识导入服务。
     *
     * @param importRepository 导入仓储
     * @param knowledgeRepository 知识库仓储
     * @param objectStorage 对象存储端口
     * @param uploadValidator 上传校验器
     * @param currentAdministratorApi 当前管理员接口
     * @param modelConfigurationService 模型配置服务
     * @param externalServiceConfigurationApi 外部服务配置接口
     * @param objectMapper JSON 编解码器
     * @param expiryHours 暂存批次过期小时数
     */
    public KnowledgeImportService(
            KnowledgeImportRepository importRepository,
            KnowledgeRepository knowledgeRepository,
            ObjectStorage objectStorage,
            DocumentUploadValidator uploadValidator,
            CurrentAdministratorApi currentAdministratorApi,
            ModelRuntimeConfigurationService modelConfigurationService,
            ExternalServiceConfigurationApi externalServiceConfigurationApi,
            ObjectMapper objectMapper,
            @Value("${haozgpt.knowledge.import.batch-expiry-hours:24}")
            long expiryHours) {
        this.importRepository = importRepository;
        this.knowledgeRepository = knowledgeRepository;
        this.objectStorage = objectStorage;
        this.uploadValidator = uploadValidator;
        this.currentAdministratorApi = currentAdministratorApi;
        this.modelConfigurationService = modelConfigurationService;
        this.externalServiceConfigurationApi = externalServiceConfigurationApi;
        this.objectMapper = objectMapper;
        this.batchExpiry = Duration.ofHours(Math.max(1, expiryHours));
    }

    /**
     * 创建一个空导入批次。
     *
     * @param knowledgeBaseId 知识库主键
     * @return 批次视图
     */
    public ImportBatchView createBatch(long knowledgeBaseId) {
        requireActiveKnowledgeBase(knowledgeBaseId);
        long ownerId = currentAdministratorApi.currentAdministratorId();
        long batchId = importRepository.createBatch(
                knowledgeBaseId,
                ownerId,
                Instant.now().plus(batchExpiry));
        return getBatch(batchId);
    }

    /**
     * 恢复当前管理员拥有的导入批次。
     *
     * @param batchId 批次主键
     * @return 批次视图
     */
    public ImportBatchView getBatch(long batchId) {
        return toView(requireOwnedBatch(batchId));
    }

    /**
     * 将多份文件流式暂存到对象存储。
     *
     * @param batchId 批次主键
     * @param files 上传文件
     * @return 更新后的批次
     */
    public ImportBatchView addFiles(long batchId, List<MultipartFile> files) {
        ImportBatchRecord batch = requireMutableBatch(batchId);
        if (files == null || files.isEmpty()) {
            throw invalid("至少选择一份文件");
        }
        List<String> validationErrors = new ArrayList<>();
        for (MultipartFile file : files) {
            try {
                uploadValidator.validate(
                        file.getOriginalFilename(),
                        file.getContentType(),
                        file.getSize());
            } catch (HaozGptProblemException exception) {
                validationErrors.add(
                        "%s：%s".formatted(
                                safeFileName(file.getOriginalFilename()),
                                exception.getMessage()));
            }
        }
        if (!validationErrors.isEmpty()) {
            throw invalid(String.join("；", validationErrors));
        }
        int fileOrder = importRepository.findFiles(batchId).stream()
                        .mapToInt(ImportFileRecord::fileOrder)
                        .max()
                        .orElse(0)
                + 1;
        List<Long> storedFileIds = new ArrayList<>();
        try {
            for (MultipartFile file : files) {
                storedFileIds.add(storeFile(batch, fileOrder++, file));
            }
        } catch (RuntimeException exception) {
            cleanupStoredFiles(batchId, storedFileIds);
            throw exception;
        }
        return getBatch(batchId);
    }

    /**
     * 移除一份未确认的暂存文件。
     *
     * @param batchId 批次主键
     * @param fileId 文件主键
     */
    public void removeFile(long batchId, long fileId) {
        requireMutableBatch(batchId);
        ImportFileRecord file = importRepository.findFile(batchId, fileId)
                .orElseThrow(() -> notFound("暂存文件不存在"));
        try {
            objectStorage.delete(file.bucket(), file.objectKey());
        } catch (ObjectStorageException exception) {
            throw storageUnavailable("暂存文件删除失败，请稍后重试");
        }
        if (!importRepository.deleteFile(batchId, fileId)) {
            throw conflict("暂存文件状态已变化，请刷新后重试");
        }
    }

    /**
     * 保存处理参数并使旧预览失效。
     *
     * @param batchId 批次主键
     * @param command 参数命令
     * @return 更新后的批次
     */
    public ImportBatchView saveParameters(
            long batchId,
            ImportParametersCommand command) {
        requireMutableBatch(batchId);
        KnowledgeImportParameters parameters = toParameters(command);
        validateQaModel(parameters);
        ParserConfiguration parser = validateParser(command);
        try {
            if (parser.isDefaultLocal()) {
                importRepository.updateParameters(
                        batchId,
                        parameters.processingMode(),
                        parameters.chunkStrategy().name(),
                        parameters.toJson(objectMapper),
                        parameters.qaModelConfigId());
            } else {
                importRepository.updateParameters(
                        batchId,
                        parameters.processingMode(),
                        parameters.chunkStrategy().name(),
                        parameters.toJson(objectMapper),
                        parameters.qaModelConfigId(),
                        parser.parserType(),
                        parser.serviceConfigurationId(),
                        parser.fallbackPolicy(),
                        parser.snapshotJson());
            }
            return getBatch(batchId);
        } catch (IllegalStateException exception) {
            throw conflict(exception.getMessage());
        }
    }

    /**
     * 幂等创建当前参数代次的预览任务。
     *
     * @param batchId 批次主键
     * @return 更新后的批次
     */
    public ImportBatchView startPreview(long batchId) {
        requireMutableBatch(batchId);
        try {
            importRepository.createPreviewJobs(batchId);
            return getBatch(batchId);
        } catch (IllegalStateException exception) {
            throw conflict(exception.getMessage());
        }
    }

    /**
     * 分页读取当前批次预览。
     *
     * @param batchId 批次主键
     * @param fileId 文件主键，可为空
     * @param page 页码
     * @param size 每页数量
     * @return 预览页
     */
    public PreviewPageView getPreview(
            long batchId,
            Long fileId,
            int page,
            int size) {
        ImportBatchRecord batch = requireOwnedBatch(batchId);
        if (page <= 0 || size <= 0 || size > MAX_PREVIEW_PAGE_SIZE) {
            throw invalid("预览页码或每页数量不合法");
        }
        if (batch.previewGeneration() <= 0) {
            throw previewNotReady("当前批次尚未生成预览");
        }
        if (fileId != null && importRepository.findFile(batchId, fileId).isEmpty()) {
            throw notFound("暂存文件不存在");
        }
        var preview = importRepository.findPreview(
                batch.id(),
                fileId,
                batch.previewGeneration(),
                page,
                size);
        return new PreviewPageView(
                preview.items().stream().map(this::toPreviewView).toList(),
                preview.total(),
                preview.page(),
                preview.size(),
                batch.previewGeneration(),
                batch.status());
    }

    /**
     * 幂等确认当前成功预览并排入正式索引任务。
     *
     * @param batchId 批次主键
     * @param idempotencyKey 客户端幂等键
     * @return 确认结果
     */
    public ConfirmationView confirmBatch(
            long batchId,
            String idempotencyKey) {
        String normalizedKey;
        try {
            normalizedKey = UUID.fromString(idempotencyKey == null
                            ? ""
                            : idempotencyKey.strip())
                    .toString();
        } catch (IllegalArgumentException exception) {
            throw invalid("Idempotency-Key 必须是 UUID");
        }
        ImportBatchRecord batch = requireOwnedBatch(batchId);
        if (!"CONFIRMED".equals(batch.status())
                && batch.expiresAt().isBefore(Instant.now())) {
            throw expired("导入批次已经过期");
        }
        if (!List.of("READY", "CONFIRMED").contains(batch.status())) {
            throw confirmConflict("只有预览完成的批次才能确认上传");
        }
        try {
            ConfirmationRecord confirmation = importRepository.confirmBatch(
                    batchId,
                    currentAdministratorApi.currentAdministratorId(),
                    normalizedKey,
                    Instant.now());
            return new ConfirmationView(
                    confirmation.batchId(),
                    confirmation.knowledgeBaseId(),
                    "CONFIRMED",
                    confirmation.targetIndexVersion(),
                    confirmation.documentIds(),
                    confirmation.confirmedAt());
        } catch (IllegalArgumentException exception) {
            throw notFound("导入批次不存在");
        } catch (IllegalStateException exception) {
            if ("导入批次已经过期".equals(exception.getMessage())) {
                throw expired(exception.getMessage());
            }
            throw confirmConflict(exception.getMessage());
        }
    }

    /**
     * 放弃未确认批次并清理暂存对象。
     *
     * @param batchId 批次主键
     */
    public void abandonBatch(long batchId) {
        requireMutableBatch(batchId);
        List<ImportFileRecord> files = importRepository.findFiles(batchId);
        for (ImportFileRecord file : files) {
            try {
                objectStorage.delete(file.bucket(), file.objectKey());
            } catch (ObjectStorageException exception) {
                throw storageUnavailable("暂存文件清理失败，请稍后重试");
            }
        }
        try {
            importRepository.abandonBatch(batchId);
        } catch (IllegalStateException exception) {
            throw conflict(exception.getMessage());
        }
    }

    /**
     * 保存一份暂存文件并登记元数据。
     *
     * @param batch 批次记录
     * @param fileOrder 文件顺序
     * @param file 上传文件
     */
    private long storeFile(
            ImportBatchRecord batch,
            int fileOrder,
            MultipartFile file) {
        String fileName = file.getOriginalFilename();
        String contentType = file.getContentType();
        long contentLength = file.getSize();
        String objectKey = "knowledge-import/%d/%s"
                .formatted(batch.id(), UUID.randomUUID());
        StoredObject storedObject;
        long byteCount;
        String contentHash;
        try (CountingDigestInputStream uploadStream =
                new CountingDigestInputStream(file.getInputStream())) {
            storedObject = objectStorage.save(
                    objectKey,
                    uploadStream,
                    contentLength,
                    contentType);
            byteCount = uploadStream.byteCount();
            contentHash = uploadStream.hexDigest();
        } catch (IOException | ObjectStorageException exception) {
            throw storageUnavailable("暂存文件上传失败，请稍后重试");
        }
        if (byteCount != contentLength) {
            deleteQuietly(storedObject.bucket(), storedObject.objectKey());
            throw invalid("上传文件大小与声明不一致");
        }
        try {
            return importRepository.insertFile(
                    batch.id(),
                    fileOrder,
                    fileName,
                    storedObject.storageType().name(),
                    storedObject.bucket(),
                    storedObject.objectKey(),
                    storedObject.contentType(),
                    storedObject.size(),
                    contentHash);
        } catch (DataIntegrityViolationException exception) {
            deleteQuietly(storedObject.bucket(), storedObject.objectKey());
            throw conflict("同一批次不能重复上传相同文件");
        } catch (RuntimeException exception) {
            deleteQuietly(storedObject.bucket(), storedObject.objectKey());
            throw exception;
        }
    }

    /**
     * 清理本次请求中已经登记的文件，避免多文件上传部分成功。
     *
     * @param batchId 批次主键
     * @param fileIds 本次已经登记的文件
     */
    private void cleanupStoredFiles(long batchId, List<Long> fileIds) {
        for (Long fileId : fileIds) {
            importRepository.findFile(batchId, fileId).ifPresent(file -> {
                deleteQuietly(file.bucket(), file.objectKey());
                importRepository.deleteFile(batchId, fileId);
            });
        }
    }

    /**
     * 返回可用于错误提示的文件名。
     *
     * @param fileName 原始文件名
     * @return 非空文件名
     */
    private String safeFileName(String fileName) {
        return fileName == null || fileName.isBlank() ? "未命名文件" : fileName.strip();
    }

    /**
     * 将接口命令转换为规范化参数。
     *
     * @param command 参数命令
     * @return 规范化参数
     */
    private KnowledgeImportParameters toParameters(ImportParametersCommand command) {
        if (command == null || command.chunkStrategy() == null) {
            throw invalid("导入参数不能为空");
        }
        try {
            return new KnowledgeImportParameters(
                    command.processingMode(),
                    ChunkStrategy.valueOf(command.chunkStrategy().trim().toUpperCase()),
                    command.maxTokens(),
                    command.overlapTokens(),
                    KnowledgeImportParameters.parseDelimiterText(command.delimiterText()),
                    command.qaModelConfigId());
        } catch (IllegalArgumentException exception) {
            throw invalid(exception.getMessage());
        }
    }

    /**
     * 校验 QA 模式使用启用的对话模型。
     *
     * @param parameters 规范化参数
     */
    private void validateQaModel(KnowledgeImportParameters parameters) {
        if (!parameters.isQaMode()) {
            return;
        }
        ModelRuntimeConfiguration model =
                modelConfigurationService.resolve(parameters.qaModelConfigId());
        if (!"CHAT".equals(model.capability())) {
            throw invalid("问答对提取只能使用对话模型");
        }
    }

    /**
     * 校验并固定文档解析器选择。
     *
     * @param command 导入参数命令
     * @return 规范化解析器配置
     */
    private ParserConfiguration validateParser(ImportParametersCommand command) {
        String parserType = normalizeChoice(command.parserType(), "LOCAL");
        String fallbackPolicy = normalizeChoice(
                command.parserFallbackPolicy(),
                "FAIL");
        if (!List.of("LOCAL", "MINERU").contains(parserType)) {
            throw invalid("文档解析器只支持 LOCAL 或 MINERU");
        }
        if (!List.of("FAIL", "LOCAL").contains(fallbackPolicy)) {
            throw invalid("解析失败策略只支持 FAIL 或 LOCAL");
        }
        if ("LOCAL".equals(parserType)) {
            if (command.parserServiceConfigId() != null) {
                throw invalid("本地解析器不能绑定外部服务配置");
            }
            return new ParserConfiguration(
                    "LOCAL",
                    null,
                    fallbackPolicy,
                    "{}");
        }
        Long configurationId = command.parserServiceConfigId();
        if (configurationId == null || configurationId <= 0) {
            throw invalid("MinerU 解析器必须选择已启用的服务配置");
        }
        ExternalServiceConfigurationSnapshot snapshot =
                externalServiceConfigurationApi.snapshot(
                        configurationId,
                        "MINERU");
        return new ParserConfiguration(
                "MINERU",
                configurationId,
                fallbackPolicy,
                objectMapper.writeValueAsString(snapshot));
    }

    /**
     * 规范化可选枚举文本。
     *
     * @param value 原始值
     * @param fallback 默认值
     * @return 大写枚举值
     */
    private String normalizeChoice(String value, String fallback) {
        return value == null || value.isBlank()
                ? fallback
                : value.strip().toUpperCase();
    }

    /**
     * 查询当前管理员拥有的批次。
     *
     * @param batchId 批次主键
     * @return 批次记录
     */
    private ImportBatchRecord requireOwnedBatch(long batchId) {
        long ownerId = currentAdministratorApi.currentAdministratorId();
        return importRepository.findOwnedBatch(batchId, ownerId)
                .orElseThrow(() -> notFound("导入批次不存在"));
    }

    /**
     * 查询仍允许编辑的批次。
     *
     * @param batchId 批次主键
     * @return 批次记录
     */
    private ImportBatchRecord requireMutableBatch(long batchId) {
        ImportBatchRecord batch = requireOwnedBatch(batchId);
        if (batch.expiresAt().isBefore(Instant.now())) {
            throw expired("导入批次已经过期");
        }
        if (!List.of("DRAFT", "CONFIGURED", "PREVIEW_FAILED", "READY")
                .contains(batch.status())) {
            throw conflict("当前批次状态不允许修改");
        }
        return batch;
    }

    /**
     * 校验知识库存在且未归档。
     *
     * @param knowledgeBaseId 知识库主键
     */
    private void requireActiveKnowledgeBase(long knowledgeBaseId) {
        knowledgeRepository.findKnowledgeBase(knowledgeBaseId)
                .filter(record -> "ACTIVE".equals(record.status()))
                .orElseThrow(() -> notFound("知识库不存在或已归档"));
    }

    /**
     * 将批次记录转换为接口视图。
     *
     * @param batch 批次记录
     * @return 批次视图
     */
    private ImportBatchView toView(ImportBatchRecord batch) {
        KnowledgeImportParameters parameters = KnowledgeImportParameters.fromJson(
                objectMapper,
                batch.processingMode(),
                batch.chunkStrategy(),
                batch.processingParameters(),
                batch.qaModelConfigId());
        return new ImportBatchView(
                batch.id(),
                batch.knowledgeBaseId(),
                batch.status(),
                parameters.processingMode(),
                parameters.chunkStrategy().name(),
                parameters.maxTokens(),
                parameters.overlapTokens(),
                parameters.delimiters(),
                parameters.qaModelConfigId(),
                batch.parserType(),
                batch.parserServiceConfigId(),
                batch.parserFallbackPolicy(),
                batch.previewGeneration(),
                batch.errorSummary(),
                batch.expiresAt(),
                batch.createdAt(),
                batch.updatedAt(),
                importRepository.findFiles(batch.id()).stream()
                        .map(this::toFileView)
                        .toList());
    }

    /**
     * 将暂存文件转换为接口视图。
     *
     * @param file 暂存文件
     * @return 文件视图
     */
    private ImportFileView toFileView(ImportFileRecord file) {
        return new ImportFileView(
                file.id(),
                file.fileOrder(),
                file.fileName(),
                file.contentType(),
                file.contentSize(),
                file.contentHash(),
                file.validationStatus(),
                file.previewStatus(),
                file.previewGeneration(),
                file.previewItemCount(),
                file.qaPairCount(),
                file.errorSummary(),
                file.updatedAt());
    }

    /**
     * 将预览记录转换为接口视图。
     *
     * @param item 预览记录
     * @return 预览项视图
     */
    private PreviewItemView toPreviewView(PreviewItemRecord item) {
        return new PreviewItemView(
                item.id(),
                item.fileId(),
                item.itemType(),
                item.itemNumber(),
                item.sourceChunkNumber(),
                item.headingPath(),
                item.pageNumber(),
                item.tokenCount(),
                item.content(),
                item.question(),
                item.answer(),
                item.sourceExcerpt(),
                item.validationStatus(),
                item.errorSummary());
    }

    /**
     * 尽力删除未登记成功的对象。
     *
     * @param bucket 存储桶
     * @param objectKey 对象键
     */
    private void deleteQuietly(String bucket, String objectKey) {
        try {
            objectStorage.delete(bucket, objectKey);
        } catch (ObjectStorageException ignored) {
            // 原业务错误仍是主失败，遗留对象由过期清理任务兜底。
        }
    }

    /**
     * 创建参数校验错误。
     *
     * @param detail 错误说明
     * @return 业务异常
     */
    private HaozGptProblemException invalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "invalid-knowledge-import",
                "知识导入参数无效",
                detail);
    }

    /**
     * 创建资源不存在错误。
     *
     * @param detail 错误说明
     * @return 业务异常
     */
    private HaozGptProblemException notFound(String detail) {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "knowledge-import-not-found",
                "知识导入资源不存在",
                detail);
    }

    /**
     * 创建状态冲突错误。
     *
     * @param detail 错误说明
     * @return 业务异常
     */
    private HaozGptProblemException conflict(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "knowledge-import-state-conflict",
                "知识导入状态冲突",
                detail);
    }

    /**
     * 创建确认上传冲突错误。
     *
     * @param detail 错误说明
     * @return 业务异常
     */
    private HaozGptProblemException confirmConflict(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "knowledge-import-confirm-conflict",
                "知识导入确认冲突",
                detail);
    }

    /**
     * 创建导入批次过期错误。
     *
     * @param detail 错误说明
     * @return 业务异常
     */
    private HaozGptProblemException expired(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "knowledge-import-expired",
                "知识导入批次已过期",
                detail);
    }

    /**
     * 创建预览尚未生成错误。
     *
     * @param detail 错误说明
     * @return 业务异常
     */
    private HaozGptProblemException previewNotReady(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "knowledge-preview-not-ready",
                "知识导入预览尚未生成",
                detail);
    }

    /**
     * 创建对象存储不可用错误。
     *
     * @param detail 错误说明
     * @return 业务异常
     */
    private HaozGptProblemException storageUnavailable(String detail) {
        return new HaozGptProblemException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "knowledge-import-storage-unavailable",
                "知识导入暂存失败",
                detail);
    }

    public record ImportParametersCommand(
            String processingMode,
            String chunkStrategy,
            int maxTokens,
            int overlapTokens,
            String delimiterText,
            Long qaModelConfigId,
            String parserType,
            Long parserServiceConfigId,
            String parserFallbackPolicy) {

        /**
         * 为旧调用方保留本地解析器默认命令。
         *
         * @param processingMode 处理方式
         * @param chunkStrategy 分块策略
         * @param maxTokens 最大分片 Token 数
         * @param overlapTokens 重叠 Token 数
         * @param delimiterText 分隔符文本
         * @param qaModelConfigId QA 模型主键
         */
        public ImportParametersCommand(
                String processingMode,
                String chunkStrategy,
                int maxTokens,
                int overlapTokens,
                String delimiterText,
                Long qaModelConfigId) {
            this(
                    processingMode,
                    chunkStrategy,
                    maxTokens,
                    overlapTokens,
                    delimiterText,
                    qaModelConfigId,
                    "LOCAL",
                    null,
                    "FAIL");
        }
    }

    public record ImportBatchView(
            long id,
            long knowledgeBaseId,
            String status,
            String processingMode,
            String chunkStrategy,
            int maxTokens,
            int overlapTokens,
            List<String> delimiters,
            Long qaModelConfigId,
            String parserType,
            Long parserServiceConfigId,
            String parserFallbackPolicy,
            long previewGeneration,
            String errorSummary,
            Instant expiresAt,
            Instant createdAt,
            Instant updatedAt,
            List<ImportFileView> files) {

        /**
         * 为旧调用方保留本地解析器默认批次视图。
         *
         * @param id 批次主键
         * @param knowledgeBaseId 知识库主键
         * @param status 批次状态
         * @param processingMode 处理方式
         * @param chunkStrategy 分块策略
         * @param maxTokens 最大分片 Token 数
         * @param overlapTokens 重叠 Token 数
         * @param delimiters 分隔符
         * @param qaModelConfigId QA 模型主键
         * @param previewGeneration 预览代次
         * @param errorSummary 错误摘要
         * @param expiresAt 过期时间
         * @param createdAt 创建时间
         * @param updatedAt 更新时间
         * @param files 暂存文件
         */
        public ImportBatchView(
                long id,
                long knowledgeBaseId,
                String status,
                String processingMode,
                String chunkStrategy,
                int maxTokens,
                int overlapTokens,
                List<String> delimiters,
                Long qaModelConfigId,
                long previewGeneration,
                String errorSummary,
                Instant expiresAt,
                Instant createdAt,
                Instant updatedAt,
                List<ImportFileView> files) {
            this(
                    id,
                    knowledgeBaseId,
                    status,
                    processingMode,
                    chunkStrategy,
                    maxTokens,
                    overlapTokens,
                    delimiters,
                    qaModelConfigId,
                    "LOCAL",
                    null,
                    "FAIL",
                    previewGeneration,
                    errorSummary,
                    expiresAt,
                    createdAt,
                    updatedAt,
                    files);
        }
    }

    private record ParserConfiguration(
            String parserType,
            Long serviceConfigurationId,
            String fallbackPolicy,
            String snapshotJson) {

        /**
         * 判断是否为历史调用方使用的默认本地解析配置。
         *
         * @return 默认本地配置时返回 true
         */
        private boolean isDefaultLocal() {
            return "LOCAL".equals(parserType)
                    && serviceConfigurationId == null
                    && "FAIL".equals(fallbackPolicy);
        }
    }

    public record ImportFileView(
            long id,
            int fileOrder,
            String fileName,
            String contentType,
            long contentSize,
            String contentHash,
            String validationStatus,
            String previewStatus,
            long previewGeneration,
            int previewItemCount,
            int qaPairCount,
            String errorSummary,
            Instant updatedAt) {
    }

    public record PreviewPageView(
            List<PreviewItemView> items,
            long total,
            int page,
            int size,
            long generation,
            String batchStatus) {
    }

    public record PreviewItemView(
            long id,
            long fileId,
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

    public record ConfirmationView(
            long batchId,
            long knowledgeBaseId,
            String status,
            long targetIndexVersion,
            List<Long> documentIds,
            Instant confirmedAt) {
    }

    private static final class CountingDigestInputStream extends FilterInputStream {

        private final MessageDigest messageDigest;
        private final DigestInputStream digestInputStream;
        private long byteCount;

        /**
         * 创建同时统计字节和计算 SHA-256 的输入流。
         *
         * @param inputStream 原始输入流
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
         * 读取一个字节并累计长度。
         *
         * @return 字节或 -1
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
         * 读取一段字节并累计长度。
         *
         * @param buffer 目标缓冲区
         * @param offset 写入起点
         * @param length 最大读取长度
         * @return 实际读取长度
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
         * 返回实际读取字节数。
         *
         * @return 字节数
         */
        private long byteCount() {
            return byteCount;
        }

        /**
         * 返回 SHA-256 十六进制摘要。
         *
         * @return 文件摘要
         */
        private String hexDigest() {
            return HexFormat.of().formatHex(messageDigest.digest());
        }
    }
}
