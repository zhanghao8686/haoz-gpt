package com.haozgpt.module.system.service;

import com.haozgpt.module.system.api.ArchiveResourceContributor;
import com.haozgpt.module.system.api.ArchiveResourceContributor.ArchivePayload;
import com.haozgpt.module.system.api.ArchiveResourceContributor.ArchiveResourceReference;
import com.haozgpt.module.system.api.ArchiveResourceContributor.ArchiveSelection;
import com.haozgpt.module.system.api.ArchiveResourceContributor.PurgeResult;
import com.haozgpt.module.system.api.ArchiveResourceContributor.RestoreResult;
import com.haozgpt.module.system.repository.ArchiveRepository;
import com.haozgpt.module.system.repository.ArchiveRepository.ArchiveBatchRecord;
import com.haozgpt.module.system.repository.ArchiveRepository.ArchiveItemRecord;
import com.haozgpt.module.system.repository.OperationTaskRepository;
import com.haozgpt.module.system.repository.OperationTaskRepository.OperationTaskRecord;
import com.haozgpt.storage.core.port.ObjectStorage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 使用数据库租约完成版本化归档、热数据清理和依赖感知恢复。
 */
@Component
@ConditionalOnProperty(
        name = "haozgpt.archive.worker-enabled",
        havingValue = "true")
public class ArchiveWorker {

    private static final int FORMAT_VERSION = 1;
    private static final Duration LEASE_DURATION =
            Duration.ofMinutes(5);
    private static final String EXPORT_VERIFICATION_ERROR =
            "archive-export-verification-failed";
    private static final String RESTORE_VERIFICATION_ERROR =
            "archive-restore-verification-failed";

    private final ArchiveRepository repository;
    private final OperationTaskRepository taskRepository;
    private final ArchiveService archiveService;
    private final ObjectStorage objectStorage;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final String workerId;

    /**
     * 创建使用系统时钟和进程标识的归档 Worker。
     *
     * @param repository 归档仓储
     * @param taskRepository 运维任务仓储
     * @param archiveService 归档贡献器注册服务
     * @param objectStorage 对象存储端口
     * @param objectMapper JSON 编解码器
     */
    @Autowired
    public ArchiveWorker(
            ArchiveRepository repository,
            OperationTaskRepository taskRepository,
            ArchiveService archiveService,
            ObjectStorage objectStorage,
            ObjectMapper objectMapper) {
        this(
                repository,
                taskRepository,
                archiveService,
                objectStorage,
                objectMapper,
                Clock.systemUTC(),
                ManagementFactory.getRuntimeMXBean().getName());
    }

    /**
     * 创建可注入时钟和 Worker 标识的归档 Worker。
     *
     * @param repository 归档仓储
     * @param taskRepository 运维任务仓储
     * @param archiveService 归档贡献器注册服务
     * @param objectStorage 对象存储端口
     * @param objectMapper JSON 编解码器
     * @param clock 时钟
     * @param workerId Worker 标识
     */
    ArchiveWorker(
            ArchiveRepository repository,
            OperationTaskRepository taskRepository,
            ArchiveService archiveService,
            ObjectStorage objectStorage,
            ObjectMapper objectMapper,
            Clock clock,
            String workerId) {
        this.repository = repository;
        this.taskRepository = taskRepository;
        this.archiveService = archiveService;
        this.objectStorage = objectStorage;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.workerId = workerId;
    }

    /**
     * 每次轮询优先处理一条归档任务，再处理一条恢复任务。
     */
    @Scheduled(
            fixedDelayString =
                    "${haozgpt.archive.poll-interval:1000}",
            initialDelayString =
                    "${haozgpt.archive.initial-delay:5000}")
    public void processNext() {
        archiveService.scheduleNextDuePolicy();
        Instant now = clock.instant();
        Optional<OperationTaskRecord> exportTask =
                taskRepository.claimNext(
                        "ARCHIVE_EXPORT",
                        workerId,
                        now,
                        LEASE_DURATION);
        if (exportTask.isPresent()) {
            processExport(exportTask.orElseThrow());
            return;
        }
        taskRepository.claimNext(
                        "ARCHIVE_RESTORE",
                        workerId,
                        now,
                        LEASE_DURATION)
                .ifPresent(this::processRestore);
    }

    /**
     * 处理归档导出、校验和热数据清理。
     *
     * @param task 已领取导出任务
     */
    private void processExport(OperationTaskRecord task) {
        long batchId;
        try {
            batchId = parseBatchId(task);
        } catch (ArchiveWorkException exception) {
            failTask(task, exception);
            return;
        }
        try {
            ArchiveBatchRecord batch = repository.findBatch(batchId)
                    .orElseThrow(() -> workError(
                            "archive-batch-missing",
                            "PREPARING"));
            switch (batch.status()) {
                case "APPROVED", "EXPORTING" ->
                        exportAndPurge(task, batch);
                case "VERIFIED", "PURGING" ->
                        resumePurge(task, batch);
                case "SUCCEEDED" ->
                        completeExportTask(
                                task,
                                batch.id(),
                                batch.itemCount());
                default -> throw workError(
                        "archive-batch-state-invalid",
                        "PREPARING");
            }
        } catch (LeaseLostException ignored) {
            // 旧 Worker 丢失租约后不再写入任何业务或任务状态。
        } catch (ArchiveWorkException exception) {
            failExport(task, batchId, exception);
        } catch (RuntimeException exception) {
            failExport(
                    task,
                    batchId,
                    workError(
                            "archive-export-failed",
                            "EXPORTING"));
        }
    }

    /**
     * 从热数据生成版本化对象和清单，再进入清理阶段。
     *
     * @param task 已领取任务
     * @param batch 归档批次
     */
    private void exportAndPurge(
            OperationTaskRecord task,
            ArchiveBatchRecord batch) {
        Instant now = clock.instant();
        requireTaskMutation(taskRepository.updateProgress(
                task.id(),
                workerId,
                "EXPORTING",
                0,
                batch.itemCount(),
                now));
        requireBatchMutation(
                repository.beginExport(
                        batch.id(),
                        task.id(),
                        workerId,
                        now),
                task,
                "archive-batch-state-invalid",
                "EXPORTING");
        requireBatchMutation(
                repository.resetItemsForExport(
                        batch.id(),
                        task.id(),
                        workerId,
                        now),
                task,
                "archive-batch-state-invalid",
                "EXPORTING");

        ArchiveResourceContributor contributor =
                archiveService.requireContributor(batch.resourceType());
        int limit = archiveService.selectionLimit(
                batch.selectionConfigJson());
        Instant cutoff;
        try {
            cutoff = batch.createdAt()
                    .toInstant()
                    .minus(Duration.ofDays(batch.retentionDays()));
        } catch (ArithmeticException exception) {
            throw workError(
                    "archive-cutoff-invalid",
                    "EXPORTING");
        }
        List<ArchivePayload> payloads = contributor.export(
                        new ArchiveSelection(
                                batch.resourceType(),
                                cutoff,
                                limit))
                .stream()
                .sorted(Comparator
                        .comparingInt(ArchivePayload::restoreOrder)
                        .thenComparing(ArchivePayload::resourceType)
                        .thenComparing(ArchivePayload::resourceId))
                .toList();
        List<ArchivedObject> archivedObjects =
                new ArrayList<>(payloads.size());
        long totalBytes = 0;
        for (ArchivePayload payload : payloads) {
            if (!batch.resourceType().equals(payload.resourceType())) {
                throw workError(
                        "archive-resource-type-mismatch",
                        "EXPORTING");
            }
            ensureLease(task);
            ArchivedObject archivedObject =
                    saveAndVerifyPayload(batch, task, payload);
            archivedObjects.add(archivedObject);
            try {
                totalBytes = Math.addExact(
                        totalBytes,
                        archivedObject.payloadSize());
            } catch (ArithmeticException exception) {
                throw workError(
                        "archive-size-overflow",
                        "EXPORTING");
            }
        }

        ArchiveManifest manifest = new ArchiveManifest(
                FORMAT_VERSION,
                batch.id(),
                archivedObjects.stream()
                        .map(ArchivedObject::manifestItem)
                        .toList());
        byte[] manifestBody = writeJsonBytes(manifest);
        String manifestKey = manifestKey(batch);
        objectStorage.save(
                batch.archiveBucket(),
                manifestKey,
                new ByteArrayInputStream(manifestBody),
                manifestBody.length,
                "application/json");
        verifyExactObject(
                batch.archiveBucket(),
                manifestKey,
                manifestBody,
                EXPORT_VERIFICATION_ERROR);
        ArchiveManifest storedManifest = readManifest(
                manifestBody,
                EXPORT_VERIFICATION_ERROR);
        if (!manifest.equals(storedManifest)) {
            throw workError(
                    EXPORT_VERIFICATION_ERROR,
                    "VERIFYING");
        }
        ensureLease(task);
        requireBatchMutation(
                repository.verifyBatch(
                        batch.id(),
                        task.id(),
                        workerId,
                        batch.archiveBucket(),
                        manifestKey,
                        sha256(manifestBody),
                        archivedObjects.size(),
                        totalBytes,
                        clock.instant()),
                task,
                "archive-batch-verification-conflict",
                "VERIFYING");
        purgeBatch(task, batch.id(), archivedObjects);
    }

    /**
     * 从已验证清单恢复中断的热数据清理。
     *
     * @param task 已领取任务
     * @param batch 已验证或清理中批次
     */
    private void resumePurge(
            OperationTaskRecord task,
            ArchiveBatchRecord batch) {
        List<ArchiveItemRecord> items =
                repository.findAllItems(batch.id());
        List<ArchivedObject> archivedObjects =
                verifyStoredBatch(
                        batch,
                        items,
                        EXPORT_VERIFICATION_ERROR);
        purgeBatch(task, batch.id(), archivedObjects);
    }

    /**
     * 设置不可取消阶段并逐条幂等清理热数据。
     *
     * @param task 已领取任务
     * @param batchId 批次主键
     * @param archivedObjects 已验证对象
     */
    private void purgeBatch(
            OperationTaskRecord task,
            long batchId,
            List<ArchivedObject> archivedObjects) {
        Instant now = clock.instant();
        requireTaskMutation(taskRepository.updateProgress(
                task.id(),
                workerId,
                "ARCHIVE_PURGE",
                0,
                (long) archivedObjects.size(),
                now));
        requireBatchMutation(
                repository.beginPurge(
                        batchId,
                        task.id(),
                        workerId,
                        now),
                task,
                "archive-batch-state-invalid",
                "ARCHIVE_PURGE");
        for (ArchivedObject archivedObject : archivedObjects) {
            ensureLease(task);
            ArchiveEnvelope envelope = readEnvelope(
                    archivedObject.archiveBucket(),
                    archivedObject.archiveObjectKey(),
                    archivedObject.payloadHash(),
                    archivedObject.payloadSize(),
                    EXPORT_VERIFICATION_ERROR);
            ArchiveResourceContributor contributor =
                    archiveService.requireContributor(
                            envelope.resourceType());
            PurgeResult result = contributor.purge(
                    envelope.resourceType(),
                    envelope.resourceId(),
                    envelope.payloadJson());
            if (result == PurgeResult.CONFLICT) {
                throw workError(
                        "archive-purge-conflict",
                        "ARCHIVE_PURGE");
            }
            ensureOwnedAfterMutation(task);
        }
        requireBatchMutation(
                repository.completeBatch(
                        batchId,
                        task.id(),
                        workerId,
                        clock.instant()),
                task,
                "archive-batch-completion-conflict",
                "ARCHIVE_PURGE");
        completeExportTask(
                task,
                batchId,
                archivedObjects.size());
    }

    /**
     * 处理整批或选择性恢复，并递归补齐跨批次父资源。
     *
     * @param task 已领取恢复任务
     */
    private void processRestore(OperationTaskRecord task) {
        try {
            long batchId = parseBatchId(task);
            ArchiveBatchRecord batch = repository.findBatch(batchId)
                    .orElseThrow(() -> workError(
                            "archive-batch-missing",
                            "PREPARING"));
            requireVerifiedManifest(
                    batch,
                    RESTORE_VERIFICATION_ERROR);
            List<ArchiveItemRecord> items =
                    repository.findAllItems(batch.id());
            verifyRestoreManifest(batch, items);
            Set<String> requestedIds =
                    restoreResourceIds(
                            taskRepository.requestJson(task.id()));
            List<ArchiveItemRecord> selectedItems = items.stream()
                    .filter(item -> requestedIds.isEmpty()
                            || requestedIds.contains(
                            item.resourceId()))
                    .toList();
            if (!requestedIds.isEmpty()
                    && selectedItems.size() != requestedIds.size()) {
                throw workError(
                        "archive-restore-selection-invalid",
                        "PREPARING");
            }
            List<RestoreObject> selected = selectedItems.stream()
                    .map(this::verifyRestoreObject)
                    .toList();
            requireTaskMutation(taskRepository.updateProgress(
                    task.id(),
                    workerId,
                    "RESTORING",
                    0,
                    (long) selected.size(),
                    clock.instant()));
            Set<ResourceKey> visiting = new HashSet<>();
            Set<ResourceKey> restored = new HashSet<>();
            Set<Long> verifiedBatches = new HashSet<>();
            verifiedBatches.add(batch.id());
            for (RestoreObject restoreObject : selected) {
                restoreRecursively(
                        task,
                        restoreObject,
                        visiting,
                        restored,
                        verifiedBatches);
            }
            requireTaskMutation(taskRepository.succeed(
                    task.id(),
                    workerId,
                    "COMPLETED",
                    selected.size(),
                    (long) selected.size(),
                    writeJson(new RestoreSummary(
                            batchId,
                            selected.size())),
                    clock.instant()));
        } catch (LeaseLostException ignored) {
            // 恢复动作完成后若租约丢失，由新 Worker 幂等收敛状态。
        } catch (ArchiveWorkException exception) {
            failTask(task, exception);
        } catch (RuntimeException exception) {
            failTask(
                    task,
                    workError(
                            "archive-restore-failed",
                            "RESTORING"));
        }
    }

    /**
     * 递归恢复一条归档项及其可定位的父资源。
     *
     * @param task 当前恢复任务
     * @param restoreObject 待恢复项
     * @param visiting 当前递归路径
     * @param restored 已完成资源
     * @param verifiedBatches 已验证清单的批次主键
     */
    private void restoreRecursively(
            OperationTaskRecord task,
            RestoreObject restoreObject,
            Set<ResourceKey> visiting,
            Set<ResourceKey> restored,
            Set<Long> verifiedBatches) {
        ResourceKey key = new ResourceKey(
                restoreObject.item().resourceType(),
                restoreObject.item().resourceId());
        if (restored.contains(key)) {
            return;
        }
        if (!visiting.add(key)) {
            throw workError(
                    "archive-restore-dependency-cycle",
                    "RESTORING");
        }
        try {
            ensureLease(task);
            requireBatchMutation(
                    repository.markItemRestoring(
                            restoreObject.item().id(),
                            task.id(),
                            workerId,
                            clock.instant()),
                    task,
                    "archive-restore-state-conflict",
                    "RESTORING");
            ArchiveResourceContributor contributor =
                    archiveService.requireContributor(
                            key.resourceType());
            List<ArchiveResourceReference> parents =
                    contributor.parentResources(
                            key.resourceType(),
                            restoreObject.envelope().payloadJson());
            for (ArchiveResourceReference parent : parents) {
                repository.findLatestVerifiedItem(
                                parent.resourceType(),
                                parent.resourceId())
                        .map(item -> verifyParentRestoreObject(
                                item,
                                verifiedBatches))
                        .ifPresent(parentObject ->
                                restoreRecursively(
                                        task,
                                        parentObject,
                                        visiting,
                                        restored,
                                        verifiedBatches));
            }
            ensureLease(task);
            RestoreResult result = contributor.restore(
                    key.resourceType(),
                    key.resourceId(),
                    restoreObject.envelope().payloadJson());
            if (result == RestoreResult.CONFLICT) {
                throw workError(
                        "archive-restore-conflict",
                        "RESTORING");
            }
            ensureOwnedAfterMutation(task);
            requireBatchMutation(
                    repository.markItemRestored(
                            restoreObject.item().id(),
                            task.id(),
                            workerId,
                            clock.instant()),
                    task,
                    "archive-restore-state-conflict",
                    "RESTORING");
            restored.add(key);
        } catch (ArchiveWorkException exception) {
            if (taskRepository.isOwnedAndRunning(
                    task.id(),
                    workerId,
                    clock.instant())) {
                repository.markItemRestoreFailed(
                        restoreObject.item().id(),
                        task.id(),
                        workerId,
                        exception.errorCode(),
                        clock.instant());
            }
            throw exception;
        } finally {
            visiting.remove(key);
        }
    }

    /**
     * 保存并复读校验单条版本化归档对象。
     *
     * @param batch 归档批次
     * @param task 当前任务
     * @param payload 业务负载
     * @return 已验证对象
     */
    private ArchivedObject saveAndVerifyPayload(
            ArchiveBatchRecord batch,
            OperationTaskRecord task,
            ArchivePayload payload) {
        ArchiveEnvelope envelope = new ArchiveEnvelope(
                FORMAT_VERSION,
                payload.resourceType(),
                payload.resourceId(),
                payload.restoreOrder(),
                payload.occurredAt().toString(),
                payload.payloadJson());
        byte[] body = writeJsonBytes(envelope);
        String objectKey = itemKey(batch, payload);
        objectStorage.save(
                batch.archiveBucket(),
                objectKey,
                new ByteArrayInputStream(body),
                body.length,
                "application/json");
        verifyExactObject(
                batch.archiveBucket(),
                objectKey,
                body,
                EXPORT_VERIFICATION_ERROR);
        ArchiveEnvelope storedEnvelope = readEnvelope(
                body,
                EXPORT_VERIFICATION_ERROR);
        if (!envelope.equals(storedEnvelope)) {
            throw workError(
                    EXPORT_VERIFICATION_ERROR,
                    "VERIFYING");
        }
        ensureLease(task);
        String hash = sha256(body);
        requireBatchMutation(
                repository.saveItem(
                        batch.id(),
                        task.id(),
                        workerId,
                        payload.resourceType(),
                        payload.resourceId(),
                        payload.restoreOrder(),
                        objectKey,
                        hash,
                        body.length,
                        clock.instant()),
                task,
                "archive-item-state-conflict",
                "EXPORTING");
        return new ArchivedObject(
                batch.archiveBucket(),
                objectKey,
                hash,
                body.length,
                envelope);
    }

    /**
     * 校验已保存批次清单和全部条目对象。
     *
     * @param batch 已校验批次
     * @param items 数据库归档项
     * @param errorCode 校验错误码
     * @return 已校验对象
     */
    private List<ArchivedObject> verifyStoredBatch(
            ArchiveBatchRecord batch,
            List<ArchiveItemRecord> items,
            String errorCode) {
        requireVerifiedManifest(batch, errorCode);
        ArchiveManifest expectedManifest = new ArchiveManifest(
                FORMAT_VERSION,
                batch.id(),
                items.stream()
                        .map(ArchiveWorker::manifestItem)
                        .toList());
        verifyManifest(batch, expectedManifest, errorCode);
        return items.stream()
                .map(item -> {
                    ArchiveEnvelope envelope =
                            readEnvelope(item, errorCode);
                    return new ArchivedObject(
                            item.archiveBucket(),
                            item.archiveObjectKey(),
                            item.payloadHash(),
                            item.payloadSize(),
                            envelope);
                })
                .toList();
    }

    /**
     * 校验恢复批次清单，不读取条目对象正文。
     *
     * @param batch 恢复批次
     * @param items 数据库归档项
     */
    private void verifyRestoreManifest(
            ArchiveBatchRecord batch,
            List<ArchiveItemRecord> items) {
        ArchiveManifest expectedManifest = new ArchiveManifest(
                FORMAT_VERSION,
                batch.id(),
                items.stream()
                        .map(ArchiveWorker::manifestItem)
                        .toList());
        verifyManifest(
                batch,
                expectedManifest,
                RESTORE_VERIFICATION_ERROR);
    }

    /**
     * 校验并加载一条已选择的恢复对象。
     *
     * @param item 已选择归档项
     * @return 已校验恢复对象
     */
    private RestoreObject verifyRestoreObject(
            ArchiveItemRecord item) {
        return new RestoreObject(
                item,
                readEnvelope(
                        item,
                        RESTORE_VERIFICATION_ERROR));
    }

    /**
     * 校验跨批次父资源对象。
     *
     * @param item 父资源归档项
     * @param verifiedBatches 已验证清单的批次主键
     * @return 已校验父资源
     */
    private RestoreObject verifyParentRestoreObject(
            ArchiveItemRecord item,
            Set<Long> verifiedBatches) {
        if (!verifiedBatches.contains(item.batchId())) {
            ArchiveBatchRecord parentBatch = repository
                    .findBatch(item.batchId())
                    .orElseThrow(() -> workError(
                            RESTORE_VERIFICATION_ERROR,
                            "VERIFYING"));
            requireVerifiedManifest(
                    parentBatch,
                    RESTORE_VERIFICATION_ERROR);
            verifyRestoreManifest(
                    parentBatch,
                    repository.findAllItems(parentBatch.id()));
            verifiedBatches.add(parentBatch.id());
        }
        return new RestoreObject(
                item,
                readEnvelope(
                        item,
                        RESTORE_VERIFICATION_ERROR));
    }

    /**
     * 读取归档对象并校验 Envelope 与数据库归档项一致。
     *
     * @param item 数据库归档项
     * @param errorCode 校验错误码
     * @return 已校验 Envelope
     */
    private ArchiveEnvelope readEnvelope(
            ArchiveItemRecord item,
            String errorCode) {
        ArchiveEnvelope envelope = readEnvelope(
                item.archiveBucket(),
                item.archiveObjectKey(),
                item.payloadHash(),
                item.payloadSize(),
                errorCode);
        if (!item.resourceType().equals(envelope.resourceType())
                || !item.resourceId().equals(envelope.resourceId())
                || item.restoreOrder() != envelope.restoreOrder()) {
            throw workError(errorCode, "VERIFYING");
        }
        return envelope;
    }

    /**
     * 复读并比较批次清单。
     *
     * @param batch 归档批次
     * @param expectedManifest 预期清单
     * @param errorCode 校验错误码
     */
    private void verifyManifest(
            ArchiveBatchRecord batch,
            ArchiveManifest expectedManifest,
            String errorCode) {
        byte[] manifestBody = readVerifiedBytes(
                batch.manifestBucket(),
                batch.manifestObjectKey(),
                batch.manifestHash(),
                null,
                errorCode);
        ArchiveManifest storedManifest =
                readManifest(manifestBody, errorCode);
        if (!expectedManifest.equals(storedManifest)) {
            throw workError(errorCode, "VERIFYING");
        }
    }

    /**
     * 读取并校验归档对象 Envelope。
     *
     * @param bucket Bucket
     * @param objectKey 对象 Key
     * @param expectedHash 预期哈希
     * @param expectedSize 预期字节数
     * @param errorCode 校验错误码
     * @return 归档 Envelope
     */
    private ArchiveEnvelope readEnvelope(
            String bucket,
            String objectKey,
            String expectedHash,
            long expectedSize,
            String errorCode) {
        byte[] body = readVerifiedBytes(
                bucket,
                objectKey,
                expectedHash,
                expectedSize,
                errorCode);
        return readEnvelope(body, errorCode);
    }

    /**
     * 从已读取字节解析并校验 Envelope 字段。
     *
     * @param body 对象字节
     * @param errorCode 校验错误码
     * @return 归档 Envelope
     */
    private ArchiveEnvelope readEnvelope(
            byte[] body,
            String errorCode) {
        try {
            ArchiveEnvelope envelope = objectMapper.readValue(
                    body,
                    ArchiveEnvelope.class);
            if (envelope.formatVersion() != FORMAT_VERSION
                    || envelope.resourceType() == null
                    || envelope.resourceType().isBlank()
                    || envelope.resourceId() == null
                    || envelope.resourceId().isBlank()
                    || envelope.restoreOrder() < 0
                    || envelope.occurredAt() == null
                    || envelope.occurredAt().isBlank()
                    || envelope.payloadJson() == null
                    || envelope.payloadJson().isBlank()) {
                throw workError(errorCode, "VERIFYING");
            }
            return envelope;
        } catch (JacksonException exception) {
            throw workError(errorCode, "VERIFYING");
        }
    }

    /**
     * 从已读取字节解析并校验版本化清单。
     *
     * @param body 清单字节
     * @param errorCode 校验错误码
     * @return 归档清单
     */
    private ArchiveManifest readManifest(
            byte[] body,
            String errorCode) {
        try {
            ArchiveManifest manifest = objectMapper.readValue(
                    body,
                    ArchiveManifest.class);
            if (manifest.formatVersion() != FORMAT_VERSION
                    || manifest.batchId() <= 0
                    || manifest.items() == null) {
                throw workError(errorCode, "VERIFYING");
            }
            return manifest;
        } catch (JacksonException exception) {
            throw workError(errorCode, "VERIFYING");
        }
    }

    /**
     * 读取对象并校验大小和 SHA-256。
     *
     * @param bucket Bucket
     * @param objectKey 对象 Key
     * @param expectedHash 预期哈希
     * @param expectedSize 可选预期字节数
     * @param errorCode 校验错误码
     * @return 对象字节
     */
    private byte[] readVerifiedBytes(
            String bucket,
            String objectKey,
            String expectedHash,
            Long expectedSize,
            String errorCode) {
        byte[] body = readObject(bucket, objectKey, errorCode);
        if ((expectedSize != null && body.length != expectedSize)
                || !sha256(body).equals(expectedHash)) {
            throw workError(errorCode, "VERIFYING");
        }
        return body;
    }

    /**
     * 复读对象并与刚写入字节逐字节比较。
     *
     * @param bucket Bucket
     * @param objectKey 对象 Key
     * @param expectedBody 预期字节
     * @param errorCode 校验错误码
     */
    private void verifyExactObject(
            String bucket,
            String objectKey,
            byte[] expectedBody,
            String errorCode) {
        byte[] actual = readObject(bucket, objectKey, errorCode);
        if (!Arrays.equals(expectedBody, actual)) {
            throw workError(errorCode, "VERIFYING");
        }
    }

    /**
     * 安全读取对象全部字节。
     *
     * @param bucket Bucket
     * @param objectKey 对象 Key
     * @param errorCode 校验错误码
     * @return 对象字节
     */
    private byte[] readObject(
            String bucket,
            String objectKey,
            String errorCode) {
        try (InputStream inputStream =
                     objectStorage.open(bucket, objectKey)) {
            if (inputStream == null) {
                throw workError(errorCode, "VERIFYING");
            }
            return inputStream.readAllBytes();
        } catch (IOException exception) {
            throw workError(errorCode, "VERIFYING");
        }
    }

    /**
     * 校验批次已经保存完整清单并完成复读验证。
     *
     * @param batch 归档批次
     * @param errorCode 校验错误码
     */
    private void requireVerifiedManifest(
            ArchiveBatchRecord batch,
            String errorCode) {
        if (batch.verifiedAt() == null
                || batch.manifestBucket() == null
                || batch.manifestObjectKey() == null
                || batch.manifestHash() == null) {
            throw workError(errorCode, "VERIFYING");
        }
    }

    /**
     * 续租失败时立即停止后续动作。
     *
     * @param task 当前任务
     */
    private void ensureLease(OperationTaskRecord task) {
        if (!taskRepository.renewLease(
                task.id(),
                workerId,
                clock.instant(),
                LEASE_DURATION)) {
            throw new LeaseLostException();
        }
    }

    /**
     * 数据变更返回后再次确认租约仍属于当前 Worker。
     *
     * @param task 当前任务
     */
    private void ensureOwnedAfterMutation(OperationTaskRecord task) {
        if (!taskRepository.isOwnedAndRunning(
                task.id(),
                workerId,
                clock.instant())) {
            throw new LeaseLostException();
        }
    }

    /**
     * 校验任务条件更新成功。
     *
     * @param updated 更新结果
     */
    private void requireTaskMutation(boolean updated) {
        if (!updated) {
            throw new LeaseLostException();
        }
    }

    /**
     * 区分批次状态冲突和任务租约丢失。
     *
     * @param updated 更新结果
     * @param task 当前任务
     * @param errorCode 状态冲突错误码
     * @param stage 当前阶段
     */
    private void requireBatchMutation(
            boolean updated,
            OperationTaskRecord task,
            String errorCode,
            String stage) {
        if (updated) {
            return;
        }
        if (!taskRepository.isOwnedAndRunning(
                task.id(),
                workerId,
                clock.instant())) {
            throw new LeaseLostException();
        }
        throw workError(errorCode, stage);
    }

    /**
     * 归档失败时只由仍持有租约的 Worker 写入批次和任务状态。
     *
     * @param task 当前任务
     * @param batchId 批次主键
     * @param exception 稳定归档错误
     */
    private void failExport(
            OperationTaskRecord task,
            long batchId,
            ArchiveWorkException exception) {
        Instant now = clock.instant();
        repository.failBatch(
                batchId,
                task.id(),
                workerId,
                exception.errorCode(),
                now);
        taskRepository.fail(
                task.id(),
                workerId,
                exception.stage(),
                exception.errorCode(),
                now);
    }

    /**
     * 恢复或准备失败时只更新当前任务。
     *
     * @param task 当前任务
     * @param exception 稳定错误
     */
    private void failTask(
            OperationTaskRecord task,
            ArchiveWorkException exception) {
        taskRepository.fail(
                task.id(),
                workerId,
                exception.stage(),
                exception.errorCode(),
                clock.instant());
    }

    /**
     * 幂等收敛归档任务成功状态。
     *
     * @param task 当前任务
     * @param batchId 批次主键
     * @param itemCount 条目数
     */
    private void completeExportTask(
            OperationTaskRecord task,
            long batchId,
            long itemCount) {
        requireTaskMutation(taskRepository.succeed(
                task.id(),
                workerId,
                "COMPLETED",
                itemCount,
                itemCount,
                writeJson(new ExportSummary(
                        batchId,
                        itemCount)),
                clock.instant()));
    }

    /**
     * 从任务关联资源读取归档批次主键。
     *
     * @param task 运维任务
     * @return 批次主键
     */
    private long parseBatchId(OperationTaskRecord task) {
        try {
            long batchId = Long.parseLong(task.resourceId());
            if (batchId <= 0) {
                throw new NumberFormatException();
            }
            return batchId;
        } catch (RuntimeException exception) {
            throw workError(
                    "archive-batch-id-invalid",
                    "PREPARING");
        }
    }

    /**
     * 读取恢复任务中的可选资源主键。
     *
     * @param requestJson 请求 JSON
     * @return 去重资源主键
     */
    private Set<String> restoreResourceIds(String requestJson) {
        try {
            RestoreRequest request = objectMapper.readValue(
                    requestJson,
                    RestoreRequest.class);
            if (request.resourceIds() == null
                    || request.resourceIds().isEmpty()) {
                return Set.of();
            }
            LinkedHashSet<String> ids = new LinkedHashSet<>();
            for (String resourceId : request.resourceIds()) {
                if (resourceId == null || resourceId.isBlank()) {
                    throw workError(
                            "archive-restore-selection-invalid",
                            "PREPARING");
                }
                ids.add(resourceId);
            }
            return Set.copyOf(ids);
        } catch (JacksonException exception) {
            throw workError(
                    "archive-restore-selection-invalid",
                    "PREPARING");
        }
    }

    /**
     * 生成确定性归档对象 Key。
     *
     * @param batch 归档批次
     * @param payload 归档负载
     * @return 对象 Key
     */
    private String itemKey(
            ArchiveBatchRecord batch,
            ArchivePayload payload) {
        String identityHash = sha256(
                (payload.resourceType()
                        + ":"
                        + payload.resourceId())
                        .getBytes(StandardCharsets.UTF_8));
        return batch.archivePrefix()
                + "/"
                + batch.id()
                + "/items/"
                + payload.restoreOrder()
                + "-"
                + payload.resourceType()
                        .toLowerCase(Locale.ROOT)
                + "-"
                + identityHash
                + ".json";
    }

    /**
     * 生成确定性批次清单 Key。
     *
     * @param batch 归档批次
     * @return 清单 Key
     */
    private String manifestKey(ArchiveBatchRecord batch) {
        return batch.archivePrefix()
                + "/"
                + batch.id()
                + "/manifest.json";
    }

    /**
     * 将归档项转换为清单条目。
     *
     * @param item 归档项
     * @return 清单条目
     */
    private static ManifestItem manifestItem(
            ArchiveItemRecord item) {
        return new ManifestItem(
                item.resourceType(),
                item.resourceId(),
                item.restoreOrder(),
                item.archiveObjectKey(),
                item.payloadHash(),
                item.payloadSize());
    }

    /**
     * 序列化版本化归档 JSON。
     *
     * @param value 待序列化值
     * @return JSON 字节
     */
    private byte[] writeJsonBytes(Object value) {
        try {
            return objectMapper.writeValueAsBytes(value);
        } catch (JacksonException exception) {
            throw workError(
                    "archive-json-write-failed",
                    "EXPORTING");
        }
    }

    /**
     * 序列化非敏感任务结果。
     *
     * @param value 结果对象
     * @return JSON 文本
     */
    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException(
                    "归档任务结果序列化失败",
                    exception);
        }
    }

    /**
     * 计算 SHA-256 小写十六进制摘要。
     *
     * @param body 原始字节
     * @return 哈希
     */
    private String sha256(byte[] body) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256")
                            .digest(body));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(
                    "运行环境缺少 SHA-256",
                    exception);
        }
    }

    /**
     * 创建稳定归档工作错误。
     *
     * @param errorCode 错误码
     * @param stage 阶段
     * @return 工作错误
     */
    private ArchiveWorkException workError(
            String errorCode,
            String stage) {
        return new ArchiveWorkException(errorCode, stage);
    }

    private record ArchiveEnvelope(
            int formatVersion,
            String resourceType,
            String resourceId,
            int restoreOrder,
            String occurredAt,
            String payloadJson) {
    }

    private record ArchiveManifest(
            int formatVersion,
            long batchId,
            List<ManifestItem> items) {
    }

    private record ManifestItem(
            String resourceType,
            String resourceId,
            int restoreOrder,
            String archiveObjectKey,
            String payloadHash,
            long payloadSize) {
    }

    private record ArchivedObject(
            String archiveBucket,
            String archiveObjectKey,
            String payloadHash,
            long payloadSize,
            ArchiveEnvelope envelope) {

        /**
         * 转换为批次清单条目。
         *
         * @return 清单条目
         */
        private ManifestItem manifestItem() {
            return new ManifestItem(
                    envelope.resourceType(),
                    envelope.resourceId(),
                    envelope.restoreOrder(),
                    archiveObjectKey,
                    payloadHash,
                    payloadSize);
        }
    }

    private record RestoreObject(
            ArchiveItemRecord item,
            ArchiveEnvelope envelope) {
    }

    private record ResourceKey(
            String resourceType,
            String resourceId) {
    }

    private record RestoreRequest(List<String> resourceIds) {
    }

    private record ExportSummary(
            long batchId,
            long itemCount) {
    }

    private record RestoreSummary(
            long batchId,
            long restoredCount) {
    }

    private static final class ArchiveWorkException
            extends RuntimeException {

        private final String errorCode;
        private final String stage;

        /**
         * 创建稳定归档工作错误。
         *
         * @param errorCode 错误码
         * @param stage 阶段
         */
        private ArchiveWorkException(
                String errorCode,
                String stage) {
            this.errorCode = errorCode;
            this.stage = stage;
        }

        /**
         * 返回稳定错误码。
         *
         * @return 错误码
         */
        private String errorCode() {
            return errorCode;
        }

        /**
         * 返回失败阶段。
         *
         * @return 阶段
         */
        private String stage() {
            return stage;
        }
    }

    private static final class LeaseLostException
            extends RuntimeException {
    }
}
