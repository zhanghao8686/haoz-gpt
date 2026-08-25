package com.haozgpt.module.system.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.system.api.StorageReferenceContributor;
import com.haozgpt.module.system.api.StorageReferenceContributor.StorageReference;
import com.haozgpt.module.system.repository.OperationTaskRepository;
import com.haozgpt.module.system.repository.OperationTaskRepository.OperationTaskRecord;
import com.haozgpt.module.system.repository.StorageGovernanceRepository;
import com.haozgpt.module.system.repository.StorageGovernanceRepository.StorageCleanupRecord;
import com.haozgpt.module.system.repository.StorageGovernanceRepository.StorageScanRecord;
import com.haozgpt.storage.core.exception.ObjectStorageErrorCode;
import com.haozgpt.storage.core.exception.ObjectStorageException;
import com.haozgpt.storage.core.model.StorageType;
import com.haozgpt.storage.core.model.StoredObject;
import com.haozgpt.storage.core.port.ObjectStorage;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

@ExtendWith(MockitoExtension.class)
class StorageGovernanceWorkerTest {

    private static final Instant NOW =
            Instant.parse("2026-08-21T10:00:00Z");

    @Mock
    private StorageGovernanceRepository repository;

    @Mock
    private OperationTaskRepository taskRepository;

    @Mock
    private ObjectStorage objectStorage;

    @Mock
    private StorageReferenceContributor contributor;

    private StorageGovernanceWorker worker;

    /**
     * 创建固定时钟和 Worker 标识的测试对象。
     */
    @BeforeEach
    void setUp() {
        worker = new StorageGovernanceWorker(
                repository,
                taskRepository,
                objectStorage,
                List.of(contributor),
                new ObjectMapper(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                "worker-a");
    }

    /**
     * 验证一致性扫描先取引用再列对象，准确生成缺失和孤儿问题。
     */
    @Test
    void reconcilesReferencesBeforeListingAndWritesManifestAfterListing()
            throws Exception {
        OperationTaskRecord task = task(21L, "STORAGE_SCAN");
        StorageScanRecord scan = scan(
                11L,
                21L,
                "CONSISTENCY",
                null);
        when(taskRepository.claimNext(
                "STORAGE_SCAN",
                "worker-a",
                NOW,
                Duration.ofMinutes(5))).thenReturn(Optional.of(task));
        when(repository.findScanByTaskId(21L))
                .thenReturn(Optional.of(scan));
        when(contributor.currentReferences()).thenReturn(List.of(
                reference(
                        "9",
                        "documents/existing.pdf",
                        10L),
                reference(
                        "10",
                        "documents/missing.pdf",
                        20L)));
        String manifestKey =
                "system/storage-governance/manifests/21/11.jsonl";
        when(objectStorage.list("haozgpt", null))
                .thenReturn(List.of(
                        stored(manifestKey, 100L),
                        stored("documents/orphan.pdf", 20L),
                        stored("documents/existing.pdf", 10L)));
        AtomicReference<String> manifest = new AtomicReference<>();
        when(objectStorage.save(
                eq("haozgpt"),
                eq(manifestKey),
                any(InputStream.class),
                anyLong(),
                eq("application/x-ndjson")))
                .thenAnswer(invocation -> {
                    InputStream inputStream = invocation.getArgument(2);
                    manifest.set(new String(
                            inputStream.readAllBytes(),
                            StandardCharsets.UTF_8));
                    return new StoredObject(
                            StorageType.MINIO,
                            "haozgpt",
                            manifestKey,
                            "application/x-ndjson",
                            manifest.get().getBytes(
                                    StandardCharsets.UTF_8).length,
                            "etag");
                });
        when(repository.completeScan(
                eq(11L),
                eq(21L),
                eq("worker-a"),
                eq("haozgpt"),
                eq(manifestKey),
                any(),
                eq(2L),
                eq(30L),
                eq(2L),
                eq(1L),
                eq(1L),
                eq(NOW),
                argThat(issues -> issues.size() == 2
                        && issues.stream().anyMatch(issue ->
                                "MISSING".equals(issue.issueType())
                                        && "documents/missing.pdf"
                                        .equals(issue.objectKey())
                                        && "10".equals(
                                        issue.resourceId()))
                        && issues.stream().anyMatch(issue ->
                                "ORPHAN".equals(issue.issueType())
                                        && "documents/orphan.pdf"
                                        .equals(issue.objectKey())
                                        && issue.resourceId() == null))))
                .thenReturn(true);
        when(taskRepository.isOwnedAndRunning(21L, "worker-a", NOW))
                .thenReturn(true);

        worker.processNext();

        InOrder order = inOrder(contributor, objectStorage);
        order.verify(contributor).currentReferences();
        order.verify(
                objectStorage,
                org.mockito.Mockito.times(2))
                .list("haozgpt", null);
        order.verify(contributor).currentReferences();
        order.verify(objectStorage).save(
                eq("haozgpt"),
                eq(manifestKey),
                any(InputStream.class),
                anyLong(),
                eq("application/x-ndjson"));
        assertThat(manifest.get())
                .contains("documents/existing.pdf")
                .contains("documents/orphan.pdf")
                .doesNotContain(manifestKey);
        assertThat(manifest.get().indexOf("documents/existing.pdf"))
                .isLessThan(manifest.get().indexOf(
                        "documents/orphan.pdf"));
        verify(taskRepository, never()).succeed(
                anyLong(),
                any(),
                any(),
                anyLong(),
                any(),
                any(),
                any());
    }

    /**
     * 验证一致性扫描期间引用发生变化时不发布瞬时问题。
     */
    @Test
    void rejectsConsistencyScanWhenReferencesAreUnstable() {
        OperationTaskRecord task = task(25L, "STORAGE_SCAN");
        StorageScanRecord scan = scan(
                15L,
                25L,
                "CONSISTENCY",
                null);
        when(taskRepository.claimNext(
                "STORAGE_SCAN",
                "worker-a",
                NOW,
                Duration.ofMinutes(5))).thenReturn(Optional.of(task));
        when(repository.findScanByTaskId(25L))
                .thenReturn(Optional.of(scan));
        StorageReference existing = reference(
                "9",
                "documents/existing.pdf",
                10L);
        when(contributor.currentReferences()).thenReturn(
                List.of(existing),
                List.of(
                        existing,
                        reference(
                                "10",
                                "documents/new.pdf",
                                20L)));
        when(objectStorage.list("haozgpt", null))
                .thenReturn(List.of(stored(
                        "documents/existing.pdf",
                        10L)));
        when(taskRepository.fail(
                25L,
                "worker-a",
                "SCANNING",
                "storage-scan-failed",
                NOW)).thenReturn(true);

        worker.processNext();

        verify(objectStorage, never()).save(
                any(),
                any(),
                any(InputStream.class),
                anyLong(),
                any());
        verify(repository, never()).completeScan(
                anyLong(),
                anyLong(),
                any(),
                any(),
                any(),
                any(),
                anyLong(),
                anyLong(),
                anyLong(),
                anyLong(),
                anyLong(),
                any(),
                any());
        verify(taskRepository).fail(
                25L,
                "worker-a",
                "SCANNING",
                "storage-scan-failed",
                NOW);
    }

    /**
     * 验证一致性扫描期间对象清单发生变化时不发布瞬时问题。
     */
    @Test
    void rejectsConsistencyScanWhenObjectsAreUnstable() {
        OperationTaskRecord task = task(26L, "STORAGE_SCAN");
        StorageScanRecord scan = scan(
                16L,
                26L,
                "CONSISTENCY",
                null);
        when(taskRepository.claimNext(
                "STORAGE_SCAN",
                "worker-a",
                NOW,
                Duration.ofMinutes(5))).thenReturn(Optional.of(task));
        when(repository.findScanByTaskId(26L))
                .thenReturn(Optional.of(scan));
        when(contributor.currentReferences()).thenReturn(List.of(
                reference(
                        "9",
                        "documents/existing.pdf",
                        10L)));
        when(objectStorage.list("haozgpt", null)).thenReturn(
                List.of(stored(
                        "documents/existing.pdf",
                        10L)),
                List.of(
                        stored(
                                "documents/existing.pdf",
                                10L),
                        stored(
                                "documents/new.pdf",
                                20L)));
        when(taskRepository.fail(
                26L,
                "worker-a",
                "SCANNING",
                "storage-scan-failed",
                NOW)).thenReturn(true);

        worker.processNext();

        verify(objectStorage, never()).save(
                any(),
                any(),
                any(InputStream.class),
                anyLong(),
                any());
        verify(repository, never()).completeScan(
                anyLong(),
                anyLong(),
                any(),
                any(),
                any(),
                any(),
                anyLong(),
                anyLong(),
                anyLong(),
                anyLong(),
                anyLong(),
                any(),
                any());
        verify(taskRepository).fail(
                26L,
                "worker-a",
                "SCANNING",
                "storage-scan-failed",
                NOW);
    }

    /**
     * 验证快照扫描只保存清单和容量，不读取业务引用也不生成问题。
     */
    @Test
    void snapshotDoesNotGenerateConsistencyIssues() {
        OperationTaskRecord task = task(22L, "STORAGE_SCAN");
        StorageScanRecord scan = scan(
                12L,
                22L,
                "SNAPSHOT",
                null);
        when(taskRepository.claimNext(
                "STORAGE_SCAN",
                "worker-a",
                NOW,
                Duration.ofMinutes(5))).thenReturn(Optional.of(task));
        when(repository.findScanByTaskId(22L))
                .thenReturn(Optional.of(scan));
        when(objectStorage.list("haozgpt", null))
                .thenReturn(List.of(stored("orphan.bin", 12L)));
        when(objectStorage.save(
                eq("haozgpt"),
                any(),
                any(InputStream.class),
                anyLong(),
                eq("application/x-ndjson")))
                .thenReturn(stored(
                        "system/storage-governance/manifests/22/12.jsonl",
                        100L));
        when(repository.completeScan(
                eq(12L),
                eq(22L),
                eq("worker-a"),
                eq("haozgpt"),
                any(),
                any(),
                eq(1L),
                eq(12L),
                eq(0L),
                eq(0L),
                eq(0L),
                eq(NOW),
                eq(List.of()))).thenReturn(true);
        when(taskRepository.isOwnedAndRunning(22L, "worker-a", NOW))
                .thenReturn(true);

        worker.processNext();

        verify(contributor, never()).currentReferences();
        verify(taskRepository, never()).succeed(
                anyLong(),
                any(),
                any(),
                anyLong(),
                any(),
                any(),
                any());
    }

    /**
     * 验证对象容量溢出时不写错误扫描汇总，并保存稳定失败摘要。
     */
    @Test
    void failsScanWhenObjectCapacityOverflows() {
        OperationTaskRecord task = task(24L, "STORAGE_SCAN");
        StorageScanRecord scan = scan(
                14L,
                24L,
                "SNAPSHOT",
                null);
        when(taskRepository.claimNext(
                "STORAGE_SCAN",
                "worker-a",
                NOW,
                Duration.ofMinutes(5))).thenReturn(Optional.of(task));
        when(repository.findScanByTaskId(24L))
                .thenReturn(Optional.of(scan));
        when(objectStorage.list("haozgpt", null))
                .thenReturn(List.of(
                        stored("large.bin", Long.MAX_VALUE),
                        stored("overflow.bin", 1L)));
        when(taskRepository.isOwnedAndRunning(24L, "worker-a", NOW))
                .thenReturn(true);
        when(taskRepository.fail(
                24L,
                "worker-a",
                "SCANNING",
                "storage-scan-failed",
                NOW)).thenReturn(true);

        worker.processNext();

        verify(taskRepository).fail(
                24L,
                "worker-a",
                "SCANNING",
                "storage-scan-failed",
                NOW);
        verify(repository, never()).completeScan(
                anyLong(),
                anyLong(),
                any(),
                any(),
                any(),
                any(),
                anyLong(),
                anyLong(),
                anyLong(),
                anyLong(),
                anyLong(),
                any(),
                any());
    }

    /**
     * 验证对象列举期间租约过期后不再写入当前扫描清单。
     */
    @Test
    void refusesManifestWriteAfterLeaseExpiresDuringListing() {
        Instant expiredAt = NOW.plus(Duration.ofMinutes(6));
        Clock advancingClock = org.mockito.Mockito.mock(Clock.class);
        when(advancingClock.instant()).thenReturn(NOW, expiredAt);
        StorageGovernanceWorker delayedWorker = new StorageGovernanceWorker(
                repository,
                taskRepository,
                objectStorage,
                List.of(contributor),
                new ObjectMapper(),
                advancingClock,
                "worker-a");
        OperationTaskRecord task = task(23L, "STORAGE_SCAN");
        StorageScanRecord scan = scan(
                13L,
                23L,
                "SNAPSHOT",
                null);
        when(taskRepository.claimNext(
                "STORAGE_SCAN",
                "worker-a",
                NOW,
                Duration.ofMinutes(5))).thenReturn(Optional.of(task));
        when(repository.findScanByTaskId(23L))
                .thenReturn(Optional.of(scan));
        when(objectStorage.list("haozgpt", null))
                .thenReturn(List.of(stored("large.bin", 12L)));
        when(taskRepository.isOwnedAndRunning(
                23L,
                "worker-a",
                expiredAt)).thenReturn(false);

        delayedWorker.processNext();

        verify(taskRepository).isOwnedAndRunning(
                23L,
                "worker-a",
                expiredAt);
        verify(objectStorage, never()).save(
                any(),
                any(InputStream.class),
                anyLong(),
                any());
    }

    /**
     * 验证未审批或未到保留期的清理任务即使被错误领取也不能删除。
     */
    @Test
    void refusesCleanupThatIsNotReady() {
        prepareCleanupTask(cleanup(
                "PENDING",
                null,
                null));
        when(repository.markCleanupRunning(
                31L,
                51L,
                "worker-a",
                NOW)).thenReturn(false);
        when(taskRepository.fail(
                51L,
                "worker-a",
                "VALIDATING",
                "storage-cleanup-not-ready",
                NOW)).thenReturn(true);

        worker.processNext();

        verify(objectStorage, never()).delete(any(), any());
    }

    /**
     * 验证异常数据下非孤儿清理记录也绝不进入对象删除。
     */
    @Test
    void refusesDeletionForNonOrphanCleanup() {
        prepareCleanupTask(cleanup(
                "WAITING_RETENTION",
                NOW.atOffset(ZoneOffset.UTC),
                51L,
                "MISSING"));
        when(repository.markCleanupRunning(
                31L,
                51L,
                "worker-a",
                NOW)).thenReturn(true);

        worker.processNext();

        verify(objectStorage, never()).delete(any(), any());
        verify(repository).failCleanup(
                31L,
                51L,
                "worker-a",
                "VALIDATING",
                "storage-cleanup-not-orphan",
                NOW,
                false);
    }

    /**
     * 验证管理员取消后即使引用快照为空也不能进入对象删除。
     */
    @Test
    void refusesDeletionAfterTaskCancellation() {
        prepareCleanupTask(cleanup(
                "WAITING_RETENTION",
                NOW.atOffset(ZoneOffset.UTC),
                51L));
        when(repository.markCleanupRunning(
                31L,
                51L,
                "worker-a",
                NOW)).thenReturn(true);
        when(contributor.currentReferences()).thenReturn(List.of());
        when(taskRepository.isOwnedAndRunning(51L, "worker-a", NOW))
                .thenReturn(false);

        worker.processNext();

        verify(objectStorage, never()).delete(any(), any());
        verify(repository, never()).failCleanup(
                anyLong(),
                anyLong(),
                any(),
                any(),
                any(),
                any(),
                eq(false));
    }

    /**
     * 验证刷新引用期间租约过期后，重领任务仍可完成清理。
     */
    @Test
    void retriesCleanupAfterLeaseExpiresDuringReferenceRefresh() {
        Instant expiredAt = NOW.plus(Duration.ofMinutes(6));
        Instant reclaimedAt = expiredAt.plusSeconds(1);
        Clock advancingClock = org.mockito.Mockito.mock(Clock.class);
        when(advancingClock.instant()).thenReturn(
                NOW,
                expiredAt,
                reclaimedAt,
                reclaimedAt,
                reclaimedAt);
        StorageGovernanceWorker delayedWorker = new StorageGovernanceWorker(
                repository,
                taskRepository,
                objectStorage,
                List.of(contributor),
                new ObjectMapper(),
                advancingClock,
                "worker-a");
        when(taskRepository.claimNext(
                "STORAGE_SCAN",
                "worker-a",
                NOW,
                Duration.ofMinutes(5))).thenReturn(Optional.empty());
        when(taskRepository.claimNext(
                "STORAGE_CLEANUP",
                "worker-a",
                NOW,
                Duration.ofMinutes(5))).thenReturn(Optional.of(
                        task(51L, "STORAGE_CLEANUP")));
        when(taskRepository.claimNext(
                "STORAGE_SCAN",
                "worker-a",
                reclaimedAt,
                Duration.ofMinutes(5))).thenReturn(Optional.empty());
        when(taskRepository.claimNext(
                "STORAGE_CLEANUP",
                "worker-a",
                reclaimedAt,
                Duration.ofMinutes(5))).thenReturn(Optional.of(
                        task(51L, "STORAGE_CLEANUP")));
        when(repository.findCleanupByTaskId(51L)).thenReturn(
                Optional.of(cleanup(
                        "WAITING_RETENTION",
                        NOW.atOffset(ZoneOffset.UTC),
                        51L)),
                Optional.of(cleanup(
                        "RUNNING",
                        NOW.atOffset(ZoneOffset.UTC),
                        51L)));
        when(repository.markCleanupRunning(
                31L,
                51L,
                "worker-a",
                NOW)).thenReturn(true);
        when(repository.markCleanupRunning(
                31L,
                51L,
                "worker-a",
                reclaimedAt)).thenReturn(true);
        when(contributor.currentReferences()).thenReturn(List.of());
        when(taskRepository.isOwnedAndRunning(
                51L,
                "worker-a",
                expiredAt)).thenReturn(false);
        when(taskRepository.isOwnedAndRunning(
                51L,
                "worker-a",
                reclaimedAt)).thenReturn(true);
        when(repository.markCleanupDeleting(
                31L,
                51L,
                "worker-a",
                reclaimedAt)).thenReturn(true);
        when(repository.completeCleanup(
                eq(31L),
                eq(51L),
                eq("worker-a"),
                any(),
                eq(reclaimedAt))).thenReturn(true);

        delayedWorker.processNext();
        delayedWorker.processNext();

        verify(taskRepository).isOwnedAndRunning(
                51L,
                "worker-a",
                expiredAt);
        verify(repository, never()).failCleanup(
                anyLong(),
                anyLong(),
                any(),
                any(),
                any(),
                any(),
                eq(false));
        verify(objectStorage).delete(
                "haozgpt",
                "documents/orphan.pdf");
    }

    /**
     * 验证引用刷新异常发生在租约过期后时，旧 Worker 不能写入失败终态。
     */
    @Test
    void ignoresReferenceRefreshFailureAfterLeaseExpiry() {
        Instant expiredAt = NOW.plus(Duration.ofMinutes(6));
        Clock advancingClock = org.mockito.Mockito.mock(Clock.class);
        when(advancingClock.instant()).thenReturn(NOW, expiredAt);
        StorageGovernanceWorker delayedWorker = new StorageGovernanceWorker(
                repository,
                taskRepository,
                objectStorage,
                List.of(contributor),
                new ObjectMapper(),
                advancingClock,
                "worker-a");
        when(taskRepository.claimNext(
                "STORAGE_SCAN",
                "worker-a",
                NOW,
                Duration.ofMinutes(5))).thenReturn(Optional.empty());
        when(taskRepository.claimNext(
                "STORAGE_CLEANUP",
                "worker-a",
                NOW,
                Duration.ofMinutes(5))).thenReturn(Optional.of(
                        task(51L, "STORAGE_CLEANUP")));
        when(repository.findCleanupByTaskId(51L)).thenReturn(
                Optional.of(cleanup(
                        "WAITING_RETENTION",
                        NOW.atOffset(ZoneOffset.UTC),
                        51L)));
        when(repository.markCleanupRunning(
                31L,
                51L,
                "worker-a",
                NOW)).thenReturn(true);
        when(contributor.currentReferences())
                .thenThrow(new IllegalStateException("引用刷新失败"));
        when(repository.failCleanup(
                31L,
                51L,
                "worker-a",
                "VALIDATING",
                "storage-cleanup-failed",
                expiredAt,
                false)).thenReturn(false);

        delayedWorker.processNext();

        verify(repository).failCleanup(
                31L,
                51L,
                "worker-a",
                "VALIDATING",
                "storage-cleanup-failed",
                expiredAt,
                false);
        verify(taskRepository, never()).fail(
                eq(51L),
                eq("worker-a"),
                any(),
                any(),
                any());
        verify(objectStorage, never()).delete(any(), any());
    }

    /**
     * 验证对象重新被业务引用时禁止删除，并解决过时孤儿问题。
     */
    @Test
    void refusesDeletionWhenObjectIsReferencedAgain() {
        prepareCleanupTask(cleanup(
                "WAITING_RETENTION",
                NOW.atOffset(ZoneOffset.UTC),
                51L));
        when(repository.markCleanupRunning(
                31L,
                51L,
                "worker-a",
                NOW)).thenReturn(true);
        when(contributor.currentReferences()).thenReturn(List.of(
                reference(
                        "99",
                        "documents/orphan.pdf",
                        12L)));
        when(taskRepository.isOwnedAndRunning(51L, "worker-a", NOW))
                .thenReturn(true);
        when(repository.failCleanup(
                31L,
                51L,
                "worker-a",
                "VALIDATING",
                "storage-object-referenced",
                NOW,
                true)).thenReturn(true);

        worker.processNext();

        verify(objectStorage, never()).delete(any(), any());
    }

    /**
     * 验证删除异常只保存稳定摘要，对象问题重开以允许重新申请。
     */
    @Test
    void preservesObjectAndStableSummaryWhenDeletionFails() {
        prepareCleanupTask(cleanup(
                "WAITING_RETENTION",
                NOW.atOffset(ZoneOffset.UTC),
                51L));
        when(repository.markCleanupRunning(
                31L,
                51L,
                "worker-a",
                NOW)).thenReturn(true);
        when(contributor.currentReferences()).thenReturn(List.of());
        when(taskRepository.isOwnedAndRunning(51L, "worker-a", NOW))
                .thenReturn(true);
        when(repository.markCleanupDeleting(
                31L,
                51L,
                "worker-a",
                NOW)).thenReturn(true);
        org.mockito.Mockito.doThrow(new ObjectStorageException(
                        ObjectStorageErrorCode.UNAVAILABLE,
                        "底层地址和凭证不能泄露"))
                .when(objectStorage)
                .delete("haozgpt", "documents/orphan.pdf");
        when(repository.failCleanup(
                31L,
                51L,
                "worker-a",
                "DELETING",
                "storage-delete-failed",
                NOW,
                false)).thenReturn(true);

        worker.processNext();

        verify(repository).failCleanup(
                31L,
                51L,
                "worker-a",
                "DELETING",
                "storage-delete-failed",
                NOW,
                false);
    }

    /**
     * 验证到期且仍无引用的孤儿对象幂等删除后全部状态成功收敛。
     */
    @Test
    void deletesDueUnreferencedObjectAndCompletesStates() {
        prepareCleanupTask(cleanup(
                "WAITING_RETENTION",
                NOW.atOffset(ZoneOffset.UTC),
                51L));
        when(repository.markCleanupRunning(
                31L,
                51L,
                "worker-a",
                NOW)).thenReturn(true);
        when(contributor.currentReferences()).thenReturn(List.of());
        when(taskRepository.isOwnedAndRunning(51L, "worker-a", NOW))
                .thenReturn(true);
        when(repository.markCleanupDeleting(
                31L,
                51L,
                "worker-a",
                NOW)).thenReturn(true);
        when(repository.completeCleanup(
                eq(31L),
                eq(51L),
                eq("worker-a"),
                any(),
                eq(NOW)))
                .thenReturn(true);

        worker.processNext();

        verify(objectStorage).delete(
                "haozgpt",
                "documents/orphan.pdf");
        verify(repository).completeCleanup(
                eq(31L),
                eq(51L),
                eq("worker-a"),
                any(),
                eq(NOW));
        verify(taskRepository, never()).succeed(
                anyLong(),
                any(),
                any(),
                anyLong(),
                any(),
                any(),
                any());
    }

    /**
     * 验证删除期间租约过期不会写入分裂终态，重领后幂等删除并收敛。
     */
    @Test
    void retriesIdempotentDeletionAfterLeaseExpiresBeforeCompletion() {
        Instant expiredAt = NOW.plus(Duration.ofMinutes(6));
        Instant reclaimedAt = expiredAt.plusSeconds(1);
        Clock advancingClock = org.mockito.Mockito.mock(Clock.class);
        when(advancingClock.instant()).thenReturn(
                NOW,
                NOW,
                expiredAt,
                reclaimedAt,
                reclaimedAt,
                reclaimedAt);
        StorageGovernanceWorker delayedWorker = new StorageGovernanceWorker(
                repository,
                taskRepository,
                objectStorage,
                List.of(contributor),
                new ObjectMapper(),
                advancingClock,
                "worker-a");
        when(taskRepository.claimNext(
                "STORAGE_SCAN",
                "worker-a",
                NOW,
                Duration.ofMinutes(5))).thenReturn(Optional.empty());
        when(taskRepository.claimNext(
                "STORAGE_CLEANUP",
                "worker-a",
                NOW,
                Duration.ofMinutes(5))).thenReturn(Optional.of(
                        task(51L, "STORAGE_CLEANUP")));
        when(taskRepository.claimNext(
                "STORAGE_SCAN",
                "worker-a",
                reclaimedAt,
                Duration.ofMinutes(5))).thenReturn(Optional.empty());
        when(taskRepository.claimNext(
                "STORAGE_CLEANUP",
                "worker-a",
                reclaimedAt,
                Duration.ofMinutes(5))).thenReturn(Optional.of(
                        task(51L, "STORAGE_CLEANUP")));
        when(repository.findCleanupByTaskId(51L)).thenReturn(
                Optional.of(cleanup(
                        "WAITING_RETENTION",
                        NOW.atOffset(ZoneOffset.UTC),
                        51L)),
                Optional.of(cleanup(
                        "RUNNING",
                        NOW.atOffset(ZoneOffset.UTC),
                        51L)));
        when(repository.markCleanupRunning(
                31L,
                51L,
                "worker-a",
                NOW)).thenReturn(true);
        when(repository.markCleanupRunning(
                31L,
                51L,
                "worker-a",
                reclaimedAt)).thenReturn(true);
        when(contributor.currentReferences()).thenReturn(List.of());
        when(taskRepository.isOwnedAndRunning(
                51L,
                "worker-a",
                NOW)).thenReturn(true);
        when(taskRepository.isOwnedAndRunning(
                51L,
                "worker-a",
                reclaimedAt)).thenReturn(true);
        when(repository.markCleanupDeleting(
                31L,
                51L,
                "worker-a",
                NOW)).thenReturn(true);
        when(repository.markCleanupDeleting(
                31L,
                51L,
                "worker-a",
                reclaimedAt)).thenReturn(true);
        when(repository.completeCleanup(
                eq(31L),
                eq(51L),
                eq("worker-a"),
                any(),
                eq(expiredAt))).thenReturn(false);
        when(repository.completeCleanup(
                eq(31L),
                eq(51L),
                eq("worker-a"),
                any(),
                eq(reclaimedAt))).thenReturn(true);

        delayedWorker.processNext();
        delayedWorker.processNext();

        verify(objectStorage, org.mockito.Mockito.times(2)).delete(
                "haozgpt",
                "documents/orphan.pdf");
        verify(repository).completeCleanup(
                eq(31L),
                eq(51L),
                eq("worker-a"),
                any(),
                eq(expiredAt));
        verify(repository).completeCleanup(
                eq(31L),
                eq(51L),
                eq("worker-a"),
                any(),
                eq(reclaimedAt));
        verify(taskRepository, never()).fail(
                eq(51L),
                eq("worker-a"),
                eq("COMPLETING"),
                any(),
                any());
    }

    /**
     * 准备清理任务领取和申请查询。
     *
     * @param cleanup 清理申请
     */
    private void prepareCleanupTask(StorageCleanupRecord cleanup) {
        when(taskRepository.claimNext(
                "STORAGE_SCAN",
                "worker-a",
                NOW,
                Duration.ofMinutes(5))).thenReturn(Optional.empty());
        when(taskRepository.claimNext(
                "STORAGE_CLEANUP",
                "worker-a",
                NOW,
                Duration.ofMinutes(5))).thenReturn(Optional.of(
                        task(51L, "STORAGE_CLEANUP")));
        when(repository.findCleanupByTaskId(51L))
                .thenReturn(Optional.of(cleanup));
    }

    /**
     * 创建测试运维任务。
     *
     * @param id 任务主键
     * @param type 任务类型
     * @return 运维任务
     */
    private OperationTaskRecord task(long id, String type) {
        OffsetDateTime now = NOW.atOffset(ZoneOffset.UTC);
        return new OperationTaskRecord(
                id,
                type,
                type,
                Long.toString(id),
                "RUNNING",
                null,
                0,
                null,
                1,
                now,
                now,
                now.plusMinutes(5),
                "worker-a",
                null,
                null,
                null,
                null,
                now,
                null,
                now,
                now);
    }

    /**
     * 创建测试扫描记录。
     *
     * @param id 扫描主键
     * @param taskId 运维任务主键
     * @param scanType 扫描类型
     * @param prefix 可选前缀
     * @return 扫描记录
     */
    private StorageScanRecord scan(
            long id,
            long taskId,
            String scanType,
            String prefix) {
        return new StorageScanRecord(
                id,
                taskId,
                scanType,
                "MINIO",
                "haozgpt",
                prefix,
                null,
                null,
                null,
                0,
                0,
                0,
                0,
                0,
                null,
                NOW.atOffset(ZoneOffset.UTC));
    }

    /**
     * 创建测试清理申请。
     *
     * @param status 申请状态
     * @param retentionUntil 保留截止时间
     * @param operationTaskId 运维任务主键
     * @return 清理申请
     */
    private StorageCleanupRecord cleanup(
            String status,
            OffsetDateTime retentionUntil,
            Long operationTaskId) {
        return cleanup(
                status,
                retentionUntil,
                operationTaskId,
                "ORPHAN");
    }

    /**
     * 创建指定问题类型的测试清理申请。
     *
     * @param status 申请状态
     * @param retentionUntil 保留截止时间
     * @param operationTaskId 运维任务主键
     * @param issueType 问题类型
     * @return 清理申请
     */
    private StorageCleanupRecord cleanup(
            String status,
            OffsetDateTime retentionUntil,
            Long operationTaskId,
            String issueType) {
        OffsetDateTime now = NOW.atOffset(ZoneOffset.UTC);
        return new StorageCleanupRecord(
                31L,
                41L,
                status,
                "清理孤儿对象",
                7L,
                "PENDING".equals(status) ? null : 8L,
                "审批备注",
                "PENDING".equals(status) ? null : now,
                retentionUntil,
                operationTaskId,
                null,
                null,
                now,
                now,
                issueType,
                "haozgpt",
                "documents/orphan.pdf",
                12L);
    }

    /**
     * 创建测试业务引用。
     *
     * @param resourceId 资源主键
     * @param objectKey 对象 Key
     * @param size 对象大小
     * @return 业务引用
     */
    private StorageReference reference(
            String resourceId,
            String objectKey,
            Long size) {
        return new StorageReference(
                "KNOWLEDGE",
                "KNOWLEDGE_DOCUMENT",
                resourceId,
                "MINIO",
                "haozgpt",
                objectKey,
                size);
    }

    /**
     * 创建测试存储对象。
     *
     * @param objectKey 对象 Key
     * @param size 对象大小
     * @return 存储对象
     */
    private StoredObject stored(String objectKey, long size) {
        return new StoredObject(
                StorageType.MINIO,
                "haozgpt",
                objectKey,
                "application/octet-stream",
                size,
                "etag-" + objectKey);
    }
}
