package com.haozgpt.module.system.service;

import com.haozgpt.module.system.api.StorageReferenceContributor;
import com.haozgpt.module.system.api.StorageReferenceContributor.StorageReference;
import com.haozgpt.module.system.repository.OperationTaskRepository;
import com.haozgpt.module.system.repository.OperationTaskRepository.OperationTaskRecord;
import com.haozgpt.module.system.repository.StorageGovernanceRepository;
import com.haozgpt.module.system.repository.StorageGovernanceRepository.StorageCleanupRecord;
import com.haozgpt.module.system.repository.StorageGovernanceRepository.StorageIssueDraft;
import com.haozgpt.module.system.repository.StorageGovernanceRepository.StorageScanRecord;
import com.haozgpt.storage.core.model.StoredObject;
import com.haozgpt.storage.core.port.ObjectStorage;
import java.io.ByteArrayInputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 使用现有数据库租约串行处理存储扫描和到期清理任务。
 */
@Component
@ConditionalOnProperty(
        name = "haozgpt.storage-governance.worker-enabled",
        havingValue = "true",
        matchIfMissing = true)
public class StorageGovernanceWorker {

    private static final Duration LEASE_DURATION =
            Duration.ofMinutes(5);
    private static final String MANIFEST_PREFIX =
            "system/storage-governance/manifests/";

    private final StorageGovernanceRepository repository;
    private final OperationTaskRepository taskRepository;
    private final ObjectStorage objectStorage;
    private final List<StorageReferenceContributor> contributors;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final String workerId;

    /**
     * 创建使用系统时钟和进程标识的存储治理 Worker。
     *
     * @param repository 存储治理仓储
     * @param taskRepository 运维任务仓储
     * @param objectStorage 对象存储端口
     * @param contributors 各模块对象引用贡献者
     * @param objectMapper JSON 编解码器
     */
    @Autowired
    public StorageGovernanceWorker(
            StorageGovernanceRepository repository,
            OperationTaskRepository taskRepository,
            ObjectStorage objectStorage,
            List<StorageReferenceContributor> contributors,
            ObjectMapper objectMapper) {
        this(
                repository,
                taskRepository,
                objectStorage,
                contributors,
                objectMapper,
                Clock.systemUTC(),
                ManagementFactory.getRuntimeMXBean().getName());
    }

    /**
     * 创建可注入时钟和 Worker 标识的存储治理 Worker。
     *
     * @param repository 存储治理仓储
     * @param taskRepository 运维任务仓储
     * @param objectStorage 对象存储端口
     * @param contributors 各模块对象引用贡献者
     * @param objectMapper JSON 编解码器
     * @param clock 时钟
     * @param workerId Worker 标识
     */
    StorageGovernanceWorker(
            StorageGovernanceRepository repository,
            OperationTaskRepository taskRepository,
            ObjectStorage objectStorage,
            List<StorageReferenceContributor> contributors,
            ObjectMapper objectMapper,
            Clock clock,
            String workerId) {
        this.repository = repository;
        this.taskRepository = taskRepository;
        this.objectStorage = objectStorage;
        this.contributors = List.copyOf(contributors);
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.workerId = workerId;
    }

    /**
     * 每次轮询只处理一条扫描或清理任务。
     */
    @Scheduled(
            fixedDelayString =
                    "${haozgpt.storage-governance.poll-interval:1000}",
            initialDelayString =
                    "${haozgpt.storage-governance.initial-delay:5000}")
    public void processNext() {
        Instant now = clock.instant();
        var scanTask = taskRepository.claimNext(
                "STORAGE_SCAN",
                workerId,
                now,
                LEASE_DURATION);
        if (scanTask.isPresent()) {
            processScan(scanTask.orElseThrow(), now);
            return;
        }
        taskRepository.claimNext(
                        "STORAGE_CLEANUP",
                        workerId,
                        now,
                        LEASE_DURATION)
                .ifPresent(task -> processCleanup(task, now));
    }

    /**
     * 生成对象清单，并在一致性模式下写入准确问题。
     *
     * @param task 已领取扫描任务
     * @param now 当前时间
     */
    private void processScan(
            OperationTaskRecord task,
            Instant now) {
        try {
            StorageScanRecord scan = repository
                    .findScanByTaskId(task.id())
                    .orElseThrow();
            boolean consistency =
                    "CONSISTENCY".equals(scan.scanType());
            List<StorageReference> referencesBefore =
                    consistency
                            ? scopedReferences(
                                    scan.bucket(),
                                    scan.objectPrefix())
                            : List.of();
            String manifestKey = MANIFEST_PREFIX
                    + task.id()
                    + "/"
                    + scan.id()
                    + ".jsonl";
            List<StoredObject> objectsBefore =
                    scopedObjects(scan, manifestKey);
            List<StoredObject> objects =
                    scopedObjects(scan, manifestKey);
            List<StorageReference> references =
                    consistency
                            ? scopedReferences(
                                    scan.bucket(),
                                    scan.objectPrefix())
                            : List.of();
            if (!objectsBefore.equals(objects)
                    || !referencesBefore.equals(references)) {
                throw new IllegalStateException(
                        "存储扫描快照在采集期间发生变化");
            }
            Instant manifestWriteAt = clock.instant();
            if (!taskRepository.isOwnedAndRunning(
                    task.id(),
                    workerId,
                    manifestWriteAt)) {
                return;
            }
            List<StorageIssueDraft> issues =
                    "CONSISTENCY".equals(scan.scanType())
                            ? reconcile(references, objects)
                            : List.of();
            long totalSize = totalSize(objects);
            byte[] manifestBody = manifestBody(objects);
            StoredObject manifest = objectStorage.save(
                    scan.bucket(),
                    manifestKey,
                    new ByteArrayInputStream(manifestBody),
                    manifestBody.length,
                    "application/x-ndjson");
            Instant completedAt = clock.instant();
            long missingCount = issues.stream()
                    .filter(issue -> "MISSING".equals(
                            issue.issueType()))
                    .count();
            long orphanCount = issues.size() - missingCount;
            boolean saved = repository.completeScan(
                    scan.id(),
                    task.id(),
                    workerId,
                    manifest.bucket(),
                    manifest.objectKey(),
                    sha256(manifestBody),
                    objects.size(),
                    totalSize,
                    references.size(),
                    missingCount,
                    orphanCount,
                    completedAt,
                    issues);
            if (!saved) {
                return;
            }
        } catch (RuntimeException exception) {
            taskRepository.fail(
                    task.id(),
                    workerId,
                    "SCANNING",
                    "storage-scan-failed",
                    clock.instant());
        }
    }

    /**
     * 到期后重新获取全部引用，并仅删除仍无引用的孤儿对象。
     *
     * @param task 已领取清理任务
     * @param now 当前时间
     */
    private void processCleanup(
            OperationTaskRecord task,
            Instant now) {
        StorageCleanupRecord cleanup = repository
                .findCleanupByTaskId(task.id())
                .orElse(null);
        if (cleanup == null
                || !repository.markCleanupRunning(
                        cleanup.id(),
                        task.id(),
                        workerId,
                        now)) {
            taskRepository.fail(
                    task.id(),
                    workerId,
                    "VALIDATING",
                    "storage-cleanup-not-ready",
                    now);
            return;
        }
        try {
            if (!"ORPHAN".equals(cleanup.issueType())) {
                failCleanup(
                        task,
                        cleanup,
                        "VALIDATING",
                        "storage-cleanup-not-orphan",
                        now,
                        false);
                return;
            }
            List<StorageReference> currentReferences = allReferences();
            Instant deletionCheckAt = clock.instant();
            if (!taskRepository.isOwnedAndRunning(
                    task.id(),
                    workerId,
                    deletionCheckAt)) {
                return;
            }
            boolean referenced = currentReferences.stream()
                    .anyMatch(reference ->
                            "MINIO".equals(reference.storageType())
                                    && cleanup.bucket().equals(
                                    reference.bucket())
                                    && cleanup.objectKey().equals(
                                    reference.objectKey()));
            if (referenced) {
                failCleanup(
                        task,
                        cleanup,
                        "VALIDATING",
                        "storage-object-referenced",
                        deletionCheckAt,
                        true);
                return;
            }
            if (!repository.markCleanupDeleting(
                    cleanup.id(),
                    task.id(),
                    workerId,
                    deletionCheckAt)) {
                return;
            }
            String resultSummary = writeJson(Map.of(
                    "cleanupRequestId", cleanup.id(),
                    "deleted", true));
            try {
                objectStorage.delete(
                        cleanup.bucket(),
                        cleanup.objectKey());
            } catch (RuntimeException exception) {
                failCleanup(
                        task,
                        cleanup,
                        "DELETING",
                        "storage-delete-failed",
                        clock.instant(),
                        false);
                return;
            }
            Instant completedAt = clock.instant();
            try {
                repository.completeCleanup(
                        cleanup.id(),
                        task.id(),
                        workerId,
                        resultSummary,
                        completedAt);
            } catch (RuntimeException exception) {
                return;
            }
        } catch (RuntimeException exception) {
            failCleanup(
                    task,
                    cleanup,
                    "VALIDATING",
                    "storage-cleanup-failed",
                    clock.instant(),
                    false);
        }
    }

    /**
     * 聚合并筛选当前扫描范围内的有效引用。
     *
     * @param bucket 扫描 Bucket
     * @param prefix 可选对象前缀
     * @return 范围内引用
     */
    private List<StorageReference> scopedReferences(
            String bucket,
            String prefix) {
        return allReferences().stream()
                .filter(reference ->
                        "MINIO".equals(reference.storageType()))
                .filter(reference -> bucket.equals(reference.bucket()))
                .filter(reference -> matchesPrefix(
                        reference.objectKey(),
                        prefix))
                .sorted(Comparator
                        .comparing(StorageReference::module)
                        .thenComparing(
                                StorageReference::resourceType)
                        .thenComparing(
                                StorageReference::resourceId)
                        .thenComparing(
                                StorageReference::storageType)
                        .thenComparing(StorageReference::bucket)
                        .thenComparing(
                                StorageReference::objectKey)
                        .thenComparing(
                                StorageReference::size,
                                Comparator.nullsFirst(
                                        Long::compareTo)))
                .toList();
    }

    /**
     * 列出并规范化当前扫描范围内的对象快照。
     *
     * @param scan 扫描记录
     * @param manifestKey 本次扫描清单 Key
     * @return 稳定排序的对象清单
     */
    private List<StoredObject> scopedObjects(
            StorageScanRecord scan,
            String manifestKey) {
        return objectStorage
                .list(scan.bucket(), scan.objectPrefix())
                .stream()
                .filter(object -> "MINIO".equals(
                        object.storageType().name()))
                .filter(object -> scan.bucket().equals(
                        object.bucket()))
                .filter(object -> matchesPrefix(
                        object.objectKey(),
                        scan.objectPrefix()))
                .filter(object -> !manifestKey.equals(
                        object.objectKey()))
                .sorted(Comparator.comparing(
                        StoredObject::objectKey))
                .toList();
    }

    /**
     * 获取全部模块当前有效对象引用快照。
     *
     * @return 全部有效引用
     */
    private List<StorageReference> allReferences() {
        List<StorageReference> references = new ArrayList<>();
        contributors.forEach(contributor ->
                references.addAll(contributor.currentReferences()));
        return List.copyOf(references);
    }

    /**
     * 对业务引用和对象清单生成缺失及孤儿问题。
     *
     * @param references 有效业务引用
     * @param objects MinIO 对象清单
     * @return 异常问题
     */
    private List<StorageIssueDraft> reconcile(
            List<StorageReference> references,
            List<StoredObject> objects) {
        Map<String, StoredObject> objectsByLocation =
                new LinkedHashMap<>();
        objects.forEach(object -> objectsByLocation.put(
                location(object.bucket(), object.objectKey()),
                object));
        Set<String> referencedLocations = new HashSet<>();
        List<StorageIssueDraft> issues = new ArrayList<>();
        references.forEach(reference -> {
            String location = location(
                    reference.bucket(),
                    reference.objectKey());
            referencedLocations.add(location);
            if (!objectsByLocation.containsKey(location)) {
                issues.add(new StorageIssueDraft(
                        "MISSING",
                        reference.bucket(),
                        reference.objectKey(),
                        reference.size(),
                        reference.module(),
                        reference.resourceType(),
                        reference.resourceId()));
            }
        });
        objectsByLocation.forEach((location, object) -> {
            if (!referencedLocations.contains(location)) {
                issues.add(new StorageIssueDraft(
                        "ORPHAN",
                        object.bucket(),
                        object.objectKey(),
                        object.size(),
                        null,
                        null,
                        null));
            }
        });
        issues.sort(Comparator
                .comparing(StorageIssueDraft::issueType)
                .thenComparing(StorageIssueDraft::bucket)
                .thenComparing(StorageIssueDraft::objectKey)
                .thenComparing(
                        issue -> issue.resourceModule() == null
                                ? ""
                                : issue.resourceModule())
                .thenComparing(
                        issue -> issue.resourceType() == null
                                ? ""
                                : issue.resourceType())
                .thenComparing(
                        issue -> issue.resourceId() == null
                                ? ""
                                : issue.resourceId()));
        return List.copyOf(issues);
    }

    /**
     * 精确累加对象容量，避免长整型回绕成错误负数。
     *
     * @param objects 对象清单
     * @return 对象总字节数
     */
    private long totalSize(List<StoredObject> objects) {
        long total = 0;
        for (StoredObject object : objects) {
            total = Math.addExact(total, object.size());
        }
        return total;
    }

    /**
     * 生成稳定排序的 JSONL 清单正文。
     *
     * @param objects 对象清单
     * @return UTF-8 JSONL 字节
     */
    private byte[] manifestBody(List<StoredObject> objects) {
        StringBuilder body = new StringBuilder();
        objects.forEach(object -> body.append(writeJson(
                        new ManifestEntry(
                                object.storageType().name(),
                                object.bucket(),
                                object.objectKey(),
                                object.contentType(),
                                object.size(),
                                object.etag())))
                .append('\n'));
        return body.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 将清理失败同时写入申请、问题和任务状态。
     *
     * @param task 运维任务
     * @param cleanup 清理申请
     * @param stage 失败阶段
     * @param errorSummary 稳定错误摘要
     * @param now 当前时间
     * @param issueResolved 是否解决过时问题
     */
    private void failCleanup(
            OperationTaskRecord task,
            StorageCleanupRecord cleanup,
            String stage,
            String errorSummary,
            Instant now,
            boolean issueResolved) {
        repository.failCleanup(
                cleanup.id(),
                task.id(),
                workerId,
                stage,
                errorSummary,
                now,
                issueResolved);
    }

    /**
     * 判断对象 Key 是否属于可选前缀。
     *
     * @param objectKey 对象 Key
     * @param prefix 可选前缀
     * @return 是否匹配
     */
    private boolean matchesPrefix(
            String objectKey,
            String prefix) {
        return prefix == null || objectKey.startsWith(prefix);
    }

    /**
     * 生成 Bucket 和对象 Key 的内部比较键。
     *
     * @param bucket Bucket
     * @param objectKey 对象 Key
     * @return 比较键
     */
    private String location(
            String bucket,
            String objectKey) {
        return bucket + '\0' + objectKey;
    }

    /**
     * 计算清单正文 SHA-256。
     *
     * @param value 清单正文
     * @return 小写十六进制哈希
     */
    private String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256")
                            .digest(value));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(
                    "运行环境不支持 SHA-256",
                    exception);
        }
    }

    /**
     * 序列化稳定非敏感 JSON。
     *
     * @param value 待序列化值
     * @return JSON 文本
     */
    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException(
                    "存储治理 JSON 序列化失败",
                    exception);
        }
    }

    private record ManifestEntry(
            String storageType,
            String bucket,
            String objectKey,
            String contentType,
            long size,
            String etag) {
    }
}
