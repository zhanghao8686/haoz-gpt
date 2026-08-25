package com.haozgpt.module.system.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.system.api.ArchiveResourceContributor;
import com.haozgpt.module.system.api.ArchiveResourceContributor.ArchivePayload;
import com.haozgpt.module.system.api.ArchiveResourceContributor.ArchiveResourceReference;
import com.haozgpt.module.system.api.ArchiveResourceContributor.PurgeResult;
import com.haozgpt.module.system.api.ArchiveResourceContributor.RestoreResult;
import com.haozgpt.module.system.repository.ArchiveRepository;
import com.haozgpt.module.system.repository.ArchiveRepository.ArchiveBatchRecord;
import com.haozgpt.module.system.repository.ArchiveRepository.ArchiveItemRecord;
import com.haozgpt.module.system.repository.OperationTaskRepository;
import com.haozgpt.module.system.repository.OperationTaskRepository.OperationTaskRecord;
import com.haozgpt.storage.core.model.StorageType;
import com.haozgpt.storage.core.model.StoredObject;
import com.haozgpt.storage.core.port.ObjectStorage;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import tools.jackson.databind.ObjectMapper;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ArchiveWorkerTest {

    private static final Instant NOW =
            Instant.parse("2026-08-22T04:00:00Z");
    private static final Duration LEASE_DURATION =
            Duration.ofMinutes(5);

    @Mock
    private ArchiveRepository repository;

    @Mock
    private OperationTaskRepository taskRepository;

    @Mock
    private ArchiveService archiveService;

    @Mock
    private ObjectStorage objectStorage;

    @Mock
    private ArchiveResourceContributor contributor;

    @Mock
    private ArchiveResourceContributor parentContributor;

    private ObjectMapper objectMapper;
    private Map<String, byte[]> objects;
    private ArchiveWorker worker;

    /**
     * 创建固定时钟、内存对象存储行为和 Worker。
     */
    @BeforeEach
    void setUp() throws Exception {
        objectMapper = new ObjectMapper();
        objects = new HashMap<>();
        when(objectStorage.save(
                anyString(),
                anyString(),
                any(InputStream.class),
                anyLong(),
                anyString())).thenAnswer(invocation -> {
                    String bucket = invocation.getArgument(0);
                    String objectKey = invocation.getArgument(1);
                    InputStream inputStream = invocation.getArgument(2);
                    String contentType = invocation.getArgument(4);
                    byte[] body = inputStream.readAllBytes();
                    objects.put(location(bucket, objectKey), body);
                    return new StoredObject(
                            StorageType.MINIO,
                            bucket,
                            objectKey,
                            contentType,
                            body.length,
                            "etag");
                });
        when(objectStorage.open(anyString(), anyString()))
                .thenAnswer(invocation -> new ByteArrayInputStream(
                        objects.get(location(
                                invocation.getArgument(0),
                                invocation.getArgument(1)))));
        worker = new ArchiveWorker(
                repository,
                taskRepository,
                archiveService,
                objectStorage,
                objectMapper,
                Clock.fixed(NOW, ZoneOffset.UTC),
                "worker-a");
    }

    /**
     * 验证对象和清单复读校验完成后才进入不可逆清理。
     */
    @Test
    void verifiesVersionedObjectsAndManifestBeforePurging() {
        OperationTaskRecord task = task(21L, "ARCHIVE_EXPORT", "11");
        ArchiveBatchRecord batch = batch(
                11L,
                "APPROVED",
                null,
                null,
                null);
        ArchivePayload payload = new ArchivePayload(
                "AGENT_RUN",
                "41",
                10,
                NOW.minus(Duration.ofDays(40)),
                "{\"run\":{\"id\":41}}");
        prepareExport(task, batch, payload);
        when(contributor.purge(
                "AGENT_RUN",
                "41",
                payload.payloadJson())).thenReturn(PurgeResult.PURGED);
        when(repository.completeBatch(
                11L,
                21L,
                "worker-a",
                NOW)).thenReturn(true);
        when(taskRepository.succeed(
                21L,
                "worker-a",
                "COMPLETED",
                1L,
                1L,
                "{\"batchId\":11,\"itemCount\":1}",
                NOW)).thenReturn(true);

        worker.processNext();

        String itemBody = objects.entrySet().stream()
                .filter(entry -> entry.getKey().contains("/items/"))
                .map(entry -> new String(
                        entry.getValue(),
                        StandardCharsets.UTF_8))
                .findFirst()
                .orElseThrow();
        String manifestBody = objects.entrySet().stream()
                .filter(entry -> entry.getKey().endsWith("/manifest.json"))
                .map(entry -> new String(
                        entry.getValue(),
                        StandardCharsets.UTF_8))
                .findFirst()
                .orElseThrow();
        assertThat(itemBody).contains("\"formatVersion\":1");
        assertThat(manifestBody).contains("\"formatVersion\":1");

        InOrder order = inOrder(
                objectStorage,
                repository,
                taskRepository,
                contributor);
        order.verify(objectStorage).save(
                eq("archive-bucket"),
                anyString(),
                any(InputStream.class),
                anyLong(),
                eq("application/json"));
        order.verify(objectStorage).open(
                eq("archive-bucket"),
                anyString());
        order.verify(repository).verifyBatch(
                eq(11L),
                eq(21L),
                eq("worker-a"),
                eq("archive-bucket"),
                anyString(),
                anyString(),
                eq(1L),
                anyLong(),
                eq(NOW));
        order.verify(taskRepository).updateProgress(
                21L,
                "worker-a",
                "ARCHIVE_PURGE",
                0L,
                1L,
                NOW);
        order.verify(repository).beginPurge(
                11L,
                21L,
                "worker-a",
                NOW);
        order.verify(contributor).purge(
                "AGENT_RUN",
                "41",
                payload.payloadJson());
        order.verify(repository).completeBatch(
                11L,
                21L,
                "worker-a",
                NOW);
    }

    /**
     * 验证冷存储复读内容不一致时热数据保持不变。
     */
    @Test
    void doesNotPurgeWhenColdObjectVerificationFails() {
        OperationTaskRecord task = task(22L, "ARCHIVE_EXPORT", "12");
        ArchiveBatchRecord batch = batch(
                12L,
                "APPROVED",
                null,
                null,
                null);
        ArchivePayload payload = new ArchivePayload(
                "AGENT_RUN",
                "42",
                10,
                NOW.minus(Duration.ofDays(40)),
                "{\"run\":{\"id\":42}}");
        prepareExport(task, batch, payload);
        when(objectStorage.open(
                eq("archive-bucket"),
                anyString())).thenReturn(new ByteArrayInputStream(
                        "{}".getBytes(StandardCharsets.UTF_8)));
        when(repository.failBatch(
                12L,
                22L,
                "worker-a",
                "archive-export-verification-failed",
                NOW)).thenReturn(true);
        when(taskRepository.fail(
                22L,
                "worker-a",
                "VERIFYING",
                "archive-export-verification-failed",
                NOW)).thenReturn(true);

        worker.processNext();

        verify(contributor, never()).purge(
                anyString(),
                anyString(),
                anyString());
        verify(repository, never()).beginPurge(
                anyLong(),
                anyLong(),
                anyString(),
                any());
        verify(repository).failBatch(
                12L,
                22L,
                "worker-a",
                "archive-export-verification-failed",
                NOW);
    }

    /**
     * 验证租约失效后旧 Worker 不进入清理且不写失败状态。
     */
    @Test
    void stopsWithoutPurgingOrUpdatingAfterLeaseLoss() {
        OperationTaskRecord task = task(23L, "ARCHIVE_EXPORT", "13");
        ArchiveBatchRecord batch = batch(
                13L,
                "APPROVED",
                null,
                null,
                null);
        ArchivePayload payload = new ArchivePayload(
                "AGENT_RUN",
                "43",
                10,
                NOW.minus(Duration.ofDays(40)),
                "{\"run\":{\"id\":43}}");
        prepareExport(task, batch, payload);
        when(taskRepository.updateProgress(
                23L,
                "worker-a",
                "ARCHIVE_PURGE",
                0L,
                1L,
                NOW)).thenReturn(false);

        worker.processNext();

        verify(repository, never()).beginPurge(
                anyLong(),
                anyLong(),
                anyString(),
                any());
        verify(contributor, never()).purge(
                anyString(),
                anyString(),
                anyString());
        verify(repository, never()).failBatch(
                anyLong(),
                anyLong(),
                anyString(),
                anyString(),
                any());
        verify(taskRepository, never()).fail(
                anyLong(),
                anyString(),
                anyString(),
                anyString(),
                any());
    }

    /**
     * 验证对象 Envelope 标识与数据库归档项不一致时禁止清理。
     */
    @Test
    void rejectsEnvelopeIdentityMismatchBeforePurging() throws Exception {
        OperationTaskRecord task = task(31L, "ARCHIVE_EXPORT", "21");
        StoredEnvelope stored = storedEnvelope(
                "archive-bucket",
                "archive/21/items/run.json",
                "AGENT_RUN",
                "99",
                10,
                "{\"run\":{\"id\":99}}");
        OffsetDateTime now = NOW.atOffset(ZoneOffset.UTC);
        ArchiveItemRecord item = new ArchiveItemRecord(
                91L,
                21L,
                "AGENT_RUN",
                "41",
                10,
                stored.objectKey(),
                stored.hash(),
                stored.size(),
                "NOT_REQUESTED",
                null,
                null,
                now,
                now,
                "archive-bucket");
        byte[] manifest = manifestBody(21L, List.of(item));
        String manifestKey = "archive/21/manifest.json";
        objects.put(location("archive-bucket", manifestKey), manifest);
        ArchiveBatchRecord batch = batch(
                21L,
                "VERIFIED",
                manifestKey,
                sha256(manifest),
                NOW.minusSeconds(60));

        when(taskRepository.claimNext(
                "ARCHIVE_EXPORT",
                "worker-a",
                NOW,
                LEASE_DURATION)).thenReturn(Optional.of(task));
        when(repository.findBatch(21L)).thenReturn(Optional.of(batch));
        when(repository.findAllItems(21L)).thenReturn(List.of(item));
        when(taskRepository.updateProgress(
                31L,
                "worker-a",
                "ARCHIVE_PURGE",
                0L,
                1L,
                NOW)).thenReturn(true);
        when(repository.beginPurge(
                21L,
                31L,
                "worker-a",
                NOW)).thenReturn(true);
        when(taskRepository.renewLease(
                31L,
                "worker-a",
                NOW,
                LEASE_DURATION)).thenReturn(true);
        when(taskRepository.isOwnedAndRunning(
                31L,
                "worker-a",
                NOW)).thenReturn(true);
        when(archiveService.requireContributor("AGENT_RUN"))
                .thenReturn(contributor);
        when(contributor.purge(
                "AGENT_RUN",
                "99",
                "{\"run\":{\"id\":99}}")).thenReturn(PurgeResult.PURGED);
        when(repository.completeBatch(
                21L,
                31L,
                "worker-a",
                NOW)).thenReturn(true);
        when(taskRepository.succeed(
                31L,
                "worker-a",
                "COMPLETED",
                1L,
                1L,
                "{\"batchId\":21,\"itemCount\":1}",
                NOW)).thenReturn(true);
        when(repository.failBatch(
                21L,
                31L,
                "worker-a",
                "archive-export-verification-failed",
                NOW)).thenReturn(true);
        when(taskRepository.fail(
                31L,
                "worker-a",
                "VERIFYING",
                "archive-export-verification-failed",
                NOW)).thenReturn(true);

        worker.processNext();

        verify(contributor, never()).purge(
                anyString(),
                anyString(),
                anyString());
        verify(repository).failBatch(
                21L,
                31L,
                "worker-a",
                "archive-export-verification-failed",
                NOW);
    }

    /**
     * 验证选择恢复会跨批次递归恢复父运行并保持幂等。
     */
    @Test
    void restoresArchivedParentBeforeSelectedChildAcrossBatches()
            throws Exception {
        OperationTaskRecord task = task(
                31L,
                "ARCHIVE_RESTORE",
                "11");
        String childPayload = "{\"id\":501,\"run_id\":41}";
        String parentPayload = "{\"run\":{\"id\":41}}";
        StoredEnvelope child = storedEnvelope(
                "archive-bucket",
                "archive/11/items/child.json",
                "AGENT_MESSAGE",
                "501",
                20,
                childPayload);
        StoredEnvelope parent = storedEnvelope(
                "archive-bucket",
                "archive/9/items/parent.json",
                "AGENT_RUN",
                "41",
                10,
                parentPayload);
        ArchiveItemRecord childItem = item(
                91L,
                11L,
                child,
                "NOT_REQUESTED");
        ArchiveItemRecord parentItem = item(
                81L,
                9L,
                parent,
                "NOT_REQUESTED");
        byte[] manifest = manifestBody(11L, List.of(childItem));
        String manifestKey = "archive/11/manifest.json";
        objects.put(
                location("archive-bucket", manifestKey),
                manifest);
        ArchiveBatchRecord batch = batch(
                11L,
                "SUCCEEDED",
                manifestKey,
                sha256(manifest),
                NOW.minusSeconds(60));
        byte[] parentManifest = manifestBody(9L, List.of(parentItem));
        String parentManifestKey = "archive/9/manifest.json";
        objects.put(
                location("archive-bucket", parentManifestKey),
                parentManifest);
        ArchiveBatchRecord parentBatch = batch(
                9L,
                "SUCCEEDED",
                parentManifestKey,
                sha256(parentManifest),
                NOW.minusSeconds(120));

        when(taskRepository.claimNext(
                "ARCHIVE_EXPORT",
                "worker-a",
                NOW,
                LEASE_DURATION)).thenReturn(Optional.empty());
        when(taskRepository.claimNext(
                "ARCHIVE_RESTORE",
                "worker-a",
                NOW,
                LEASE_DURATION)).thenReturn(Optional.of(task));
        when(taskRepository.requestJson(31L))
                .thenReturn("{\"resourceIds\":[\"501\"]}");
        when(repository.findBatch(11L))
                .thenReturn(Optional.of(batch));
        when(repository.findAllItems(11L))
                .thenReturn(List.of(childItem));
        when(repository.findLatestVerifiedItem(
                "AGENT_RUN",
                "41")).thenReturn(Optional.of(parentItem));
        when(repository.findBatch(9L))
                .thenReturn(Optional.of(parentBatch));
        when(repository.findAllItems(9L))
                .thenReturn(List.of(parentItem));
        when(archiveService.requireContributor("AGENT_MESSAGE"))
                .thenReturn(contributor);
        when(archiveService.requireContributor("AGENT_RUN"))
                .thenReturn(parentContributor);
        when(contributor.parentResources(
                "AGENT_MESSAGE",
                childPayload)).thenReturn(List.of(
                        new ArchiveResourceReference(
                                "AGENT_RUN",
                                "41")));
        when(parentContributor.parentResources(
                "AGENT_RUN",
                parentPayload)).thenReturn(List.of());
        when(taskRepository.updateProgress(
                31L,
                "worker-a",
                "RESTORING",
                0L,
                1L,
                NOW)).thenReturn(true);
        when(taskRepository.renewLease(
                31L,
                "worker-a",
                NOW,
                LEASE_DURATION)).thenReturn(true);
        when(taskRepository.isOwnedAndRunning(
                31L,
                "worker-a",
                NOW)).thenReturn(true);
        when(repository.markItemRestoring(
                anyLong(),
                eq(31L),
                eq("worker-a"),
                eq(NOW))).thenReturn(true);
        when(repository.markItemRestored(
                anyLong(),
                eq(31L),
                eq("worker-a"),
                eq(NOW))).thenReturn(true);
        when(parentContributor.restore(
                "AGENT_RUN",
                "41",
                parentPayload)).thenReturn(RestoreResult.RESTORED);
        when(contributor.restore(
                "AGENT_MESSAGE",
                "501",
                childPayload)).thenReturn(RestoreResult.IDEMPOTENT);
        when(taskRepository.succeed(
                31L,
                "worker-a",
                "COMPLETED",
                1L,
                1L,
                "{\"batchId\":11,\"restoredCount\":1}",
                NOW)).thenReturn(true);

        worker.processNext();

        InOrder order = inOrder(parentContributor, contributor);
        order.verify(parentContributor).restore(
                "AGENT_RUN",
                "41",
                parentPayload);
        order.verify(contributor).restore(
                "AGENT_MESSAGE",
                "501",
                childPayload);
        verify(repository).markItemRestored(
                81L,
                31L,
                "worker-a",
                NOW);
        verify(repository).markItemRestored(
                91L,
                31L,
                "worker-a",
                NOW);
    }

    /**
     * 验证跨批次父资源所属清单被篡改时不会恢复父子资源。
     */
    @Test
    void rejectsCrossBatchParentWhenParentManifestIsTampered()
            throws Exception {
        OperationTaskRecord task = task(
                33L,
                "ARCHIVE_RESTORE",
                "13");
        String childPayload = "{\"id\":601,\"run_id\":51}";
        String parentPayload = "{\"run\":{\"id\":51}}";
        StoredEnvelope child = storedEnvelope(
                "archive-bucket",
                "archive/13/items/child.json",
                "AGENT_MESSAGE",
                "601",
                20,
                childPayload);
        StoredEnvelope parent = storedEnvelope(
                "archive-bucket",
                "archive/8/items/parent.json",
                "AGENT_RUN",
                "51",
                10,
                parentPayload);
        ArchiveItemRecord childItem = item(
                111L,
                13L,
                child,
                "NOT_REQUESTED");
        ArchiveItemRecord parentItem = item(
                71L,
                8L,
                parent,
                "NOT_REQUESTED");
        byte[] childManifest = manifestBody(13L, List.of(childItem));
        String childManifestKey = "archive/13/manifest.json";
        objects.put(
                location("archive-bucket", childManifestKey),
                childManifest);
        ArchiveBatchRecord childBatch = batch(
                13L,
                "SUCCEEDED",
                childManifestKey,
                sha256(childManifest),
                NOW.minusSeconds(60));
        byte[] parentManifest = manifestBody(8L, List.of(parentItem));
        String parentManifestKey = "archive/8/manifest.json";
        objects.put(
                location("archive-bucket", parentManifestKey),
                "{}".getBytes(StandardCharsets.UTF_8));
        ArchiveBatchRecord parentBatch = batch(
                8L,
                "SUCCEEDED",
                parentManifestKey,
                sha256(parentManifest),
                NOW.minusSeconds(120));

        when(taskRepository.claimNext(
                "ARCHIVE_EXPORT",
                "worker-a",
                NOW,
                LEASE_DURATION)).thenReturn(Optional.empty());
        when(taskRepository.claimNext(
                "ARCHIVE_RESTORE",
                "worker-a",
                NOW,
                LEASE_DURATION)).thenReturn(Optional.of(task));
        when(taskRepository.requestJson(33L))
                .thenReturn("{\"resourceIds\":[\"601\"]}");
        when(repository.findBatch(13L))
                .thenReturn(Optional.of(childBatch));
        when(repository.findAllItems(13L))
                .thenReturn(List.of(childItem));
        when(repository.findLatestVerifiedItem(
                "AGENT_RUN",
                "51")).thenReturn(Optional.of(parentItem));
        when(repository.findBatch(8L))
                .thenReturn(Optional.of(parentBatch));
        when(repository.findAllItems(8L))
                .thenReturn(List.of(parentItem));
        when(archiveService.requireContributor("AGENT_MESSAGE"))
                .thenReturn(contributor);
        when(archiveService.requireContributor("AGENT_RUN"))
                .thenReturn(parentContributor);
        when(contributor.parentResources(
                "AGENT_MESSAGE",
                childPayload)).thenReturn(List.of(
                        new ArchiveResourceReference(
                                "AGENT_RUN",
                                "51")));
        when(parentContributor.parentResources(
                "AGENT_RUN",
                parentPayload)).thenReturn(List.of());
        when(taskRepository.updateProgress(
                33L,
                "worker-a",
                "RESTORING",
                0L,
                1L,
                NOW)).thenReturn(true);
        when(taskRepository.renewLease(
                33L,
                "worker-a",
                NOW,
                LEASE_DURATION)).thenReturn(true);
        when(taskRepository.isOwnedAndRunning(
                33L,
                "worker-a",
                NOW)).thenReturn(true);
        when(repository.markItemRestoring(
                anyLong(),
                eq(33L),
                eq("worker-a"),
                eq(NOW))).thenReturn(true);
        when(repository.markItemRestored(
                anyLong(),
                eq(33L),
                eq("worker-a"),
                eq(NOW))).thenReturn(true);
        when(parentContributor.restore(
                "AGENT_RUN",
                "51",
                parentPayload)).thenReturn(RestoreResult.RESTORED);
        when(contributor.restore(
                "AGENT_MESSAGE",
                "601",
                childPayload)).thenReturn(RestoreResult.RESTORED);
        when(taskRepository.succeed(
                33L,
                "worker-a",
                "COMPLETED",
                1L,
                1L,
                "{\"batchId\":13,\"restoredCount\":1}",
                NOW)).thenReturn(true);
        when(taskRepository.fail(
                33L,
                "worker-a",
                "VERIFYING",
                "archive-restore-verification-failed",
                NOW)).thenReturn(true);

        worker.processNext();

        verify(parentContributor, never()).restore(
                anyString(),
                anyString(),
                anyString());
        verify(contributor, never()).restore(
                anyString(),
                anyString(),
                anyString());
        verify(taskRepository).fail(
                33L,
                "worker-a",
                "VERIFYING",
                "archive-restore-verification-failed",
                NOW);
    }

    /**
     * 验证选择恢复校验完整清单，但不会读取未选择资源对象。
     */
    @Test
    void readsOnlySelectedRestoreObjectsAfterManifestValidation()
            throws Exception {
        OperationTaskRecord task = task(
                32L,
                "ARCHIVE_RESTORE",
                "12");
        String selectedPayload = "{\"id\":501,\"conversation_id\":31}";
        StoredEnvelope selectedEnvelope = storedEnvelope(
                "archive-bucket",
                "archive/12/items/selected.json",
                "AGENT_MESSAGE",
                "501",
                20,
                selectedPayload);
        StoredEnvelope unselectedEnvelope = new StoredEnvelope(
                "archive/12/items/unselected.json",
                "a".repeat(64),
                128L,
                "AGENT_MESSAGE",
                "502",
                20);
        ArchiveItemRecord selectedItem = item(
                101L,
                12L,
                selectedEnvelope,
                "NOT_REQUESTED");
        ArchiveItemRecord unselectedItem = item(
                102L,
                12L,
                unselectedEnvelope,
                "NOT_REQUESTED");
        byte[] manifest = manifestBody(
                12L,
                List.of(selectedItem, unselectedItem));
        String manifestKey = "archive/12/manifest.json";
        objects.put(location("archive-bucket", manifestKey), manifest);
        ArchiveBatchRecord batch = batch(
                12L,
                "SUCCEEDED",
                manifestKey,
                sha256(manifest),
                NOW.minusSeconds(60));

        when(taskRepository.claimNext(
                "ARCHIVE_EXPORT",
                "worker-a",
                NOW,
                LEASE_DURATION)).thenReturn(Optional.empty());
        when(taskRepository.claimNext(
                "ARCHIVE_RESTORE",
                "worker-a",
                NOW,
                LEASE_DURATION)).thenReturn(Optional.of(task));
        when(taskRepository.requestJson(32L))
                .thenReturn("{\"resourceIds\":[\"501\"]}");
        when(repository.findBatch(12L)).thenReturn(Optional.of(batch));
        when(repository.findAllItems(12L))
                .thenReturn(List.of(selectedItem, unselectedItem));
        when(archiveService.requireContributor("AGENT_MESSAGE"))
                .thenReturn(contributor);
        when(contributor.parentResources(
                "AGENT_MESSAGE",
                selectedPayload)).thenReturn(List.of());
        when(taskRepository.updateProgress(
                32L,
                "worker-a",
                "RESTORING",
                0L,
                1L,
                NOW)).thenReturn(true);
        when(taskRepository.renewLease(
                32L,
                "worker-a",
                NOW,
                LEASE_DURATION)).thenReturn(true);
        when(taskRepository.isOwnedAndRunning(
                32L,
                "worker-a",
                NOW)).thenReturn(true);
        when(repository.markItemRestoring(
                101L,
                32L,
                "worker-a",
                NOW)).thenReturn(true);
        when(repository.markItemRestored(
                101L,
                32L,
                "worker-a",
                NOW)).thenReturn(true);
        when(contributor.restore(
                "AGENT_MESSAGE",
                "501",
                selectedPayload)).thenReturn(RestoreResult.RESTORED);
        when(taskRepository.succeed(
                32L,
                "worker-a",
                "COMPLETED",
                1L,
                1L,
                "{\"batchId\":12,\"restoredCount\":1}",
                NOW)).thenReturn(true);

        worker.processNext();

        verify(contributor).restore(
                "AGENT_MESSAGE",
                "501",
                selectedPayload);
        verify(objectStorage, never()).open(
                "archive-bucket",
                unselectedEnvelope.objectKey());
    }

    /**
     * 准备归档导出公共桩。
     *
     * @param task 运维任务
     * @param batch 归档批次
     * @param payload 导出负载
     */
    private void prepareExport(
            OperationTaskRecord task,
            ArchiveBatchRecord batch,
            ArchivePayload payload) {
        when(taskRepository.claimNext(
                "ARCHIVE_EXPORT",
                "worker-a",
                NOW,
                LEASE_DURATION)).thenReturn(Optional.of(task));
        when(repository.findBatch(batch.id()))
                .thenReturn(Optional.of(batch));
        when(archiveService.requireContributor(batch.resourceType()))
                .thenReturn(contributor);
        when(archiveService.selectionLimit(
                batch.selectionConfigJson())).thenReturn(10);
        when(contributor.export(any())).thenReturn(List.of(payload));
        when(taskRepository.updateProgress(
                task.id(),
                "worker-a",
                "EXPORTING",
                0L,
                batch.itemCount(),
                NOW)).thenReturn(true);
        when(repository.beginExport(
                batch.id(),
                task.id(),
                "worker-a",
                NOW)).thenReturn(true);
        when(repository.resetItemsForExport(
                batch.id(),
                task.id(),
                "worker-a",
                NOW)).thenReturn(true);
        when(taskRepository.renewLease(
                task.id(),
                "worker-a",
                NOW,
                LEASE_DURATION)).thenReturn(true);
        when(repository.saveItem(
                eq(batch.id()),
                eq(task.id()),
                eq("worker-a"),
                eq(payload.resourceType()),
                eq(payload.resourceId()),
                eq(payload.restoreOrder()),
                anyString(),
                anyString(),
                anyLong(),
                eq(NOW))).thenReturn(true);
        when(repository.verifyBatch(
                eq(batch.id()),
                eq(task.id()),
                eq("worker-a"),
                eq(batch.archiveBucket()),
                anyString(),
                anyString(),
                eq(1L),
                anyLong(),
                eq(NOW))).thenReturn(true);
        when(taskRepository.updateProgress(
                task.id(),
                "worker-a",
                "ARCHIVE_PURGE",
                0L,
                1L,
                NOW)).thenReturn(true);
        when(repository.beginPurge(
                batch.id(),
                task.id(),
                "worker-a",
                NOW)).thenReturn(true);
        when(taskRepository.isOwnedAndRunning(
                task.id(),
                "worker-a",
                NOW)).thenReturn(true);
    }

    /**
     * 创建已领取运维任务。
     *
     * @param id 任务主键
     * @param type 任务类型
     * @param batchId 批次主键
     * @return 运维任务
     */
    private OperationTaskRecord task(
            long id,
            String type,
            String batchId) {
        OffsetDateTime now = NOW.atOffset(ZoneOffset.UTC);
        return new OperationTaskRecord(
                id,
                type,
                "ARCHIVE_BATCH",
                batchId,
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
     * 创建归档批次记录。
     *
     * @param id 批次主键
     * @param status 批次状态
     * @param manifestObjectKey 可选清单 Key
     * @param manifestHash 可选清单哈希
     * @param verifiedAt 可选校验时间
     * @return 归档批次
     */
    private ArchiveBatchRecord batch(
            long id,
            String status,
            String manifestObjectKey,
            String manifestHash,
            Instant verifiedAt) {
        OffsetDateTime now = NOW.atOffset(ZoneOffset.UTC);
        return new ArchiveBatchRecord(
                id,
                7L,
                status,
                NOW.minus(Duration.ofDays(40))
                        .atOffset(ZoneOffset.UTC),
                NOW.minus(Duration.ofDays(31))
                        .atOffset(ZoneOffset.UTC),
                1L,
                100L,
                manifestObjectKey == null
                        ? null
                        : "archive-bucket",
                manifestObjectKey,
                manifestHash,
                status.equals("APPROVED") ? id + 10 : 31L,
                7L,
                7L,
                now.minusHours(1),
                verifiedAt == null
                        ? null
                        : verifiedAt.atOffset(ZoneOffset.UTC),
                status.equals("SUCCEEDED") ? now : null,
                null,
                now.minusHours(2),
                now,
                status.equals("SUCCEEDED")
                        ? "AGENT_MESSAGE"
                        : "AGENT_RUN",
                30,
                "{}",
                "archive-bucket",
                "archive");
    }

    /**
     * 写入一个测试归档对象并返回其清单记录。
     *
     * @param bucket Bucket
     * @param objectKey 对象 Key
     * @param resourceType 资源类型
     * @param resourceId 资源主键
     * @param restoreOrder 恢复顺序
     * @param payloadJson 原始负载
     * @return 对象描述
     */
    private StoredEnvelope storedEnvelope(
            String bucket,
            String objectKey,
            String resourceType,
            String resourceId,
            int restoreOrder,
            String payloadJson) throws Exception {
        byte[] body = objectMapper.writeValueAsBytes(Map.of(
                "formatVersion", 1,
                "resourceType", resourceType,
                "resourceId", resourceId,
                "restoreOrder", restoreOrder,
                "occurredAt", NOW.toString(),
                "payloadJson", payloadJson));
        objects.put(location(bucket, objectKey), body);
        return new StoredEnvelope(
                objectKey,
                sha256(body),
                body.length,
                resourceType,
                resourceId,
                restoreOrder);
    }

    /**
     * 创建归档项记录。
     *
     * @param id 归档项主键
     * @param batchId 批次主键
     * @param envelope 对象描述
     * @param restoreStatus 恢复状态
     * @return 归档项
     */
    private ArchiveItemRecord item(
            long id,
            long batchId,
            StoredEnvelope envelope,
            String restoreStatus) {
        OffsetDateTime now = NOW.atOffset(ZoneOffset.UTC);
        return new ArchiveItemRecord(
                id,
                batchId,
                envelope.resourceType(),
                envelope.resourceId(),
                envelope.restoreOrder(),
                envelope.objectKey(),
                envelope.hash(),
                envelope.size(),
                restoreStatus,
                null,
                null,
                now,
                now,
                "archive-bucket");
    }

    /**
     * 生成固定版本的批次清单。
     *
     * @param batchId 批次主键
     * @param items 归档项
     * @return 清单字节
     */
    private byte[] manifestBody(
            long batchId,
            List<ArchiveItemRecord> items) throws Exception {
        List<Map<String, Object>> entries = items.stream()
                .map(item -> Map.<String, Object>of(
                        "resourceType", item.resourceType(),
                        "resourceId", item.resourceId(),
                        "restoreOrder", item.restoreOrder(),
                        "archiveObjectKey", item.archiveObjectKey(),
                        "payloadHash", item.payloadHash(),
                        "payloadSize", item.payloadSize()))
                .toList();
        return objectMapper.writeValueAsBytes(Map.of(
                "formatVersion", 1,
                "batchId", batchId,
                "items", entries));
    }

    /**
     * 计算 SHA-256 小写十六进制摘要。
     *
     * @param body 原始字节
     * @return 哈希
     */
    private String sha256(byte[] body) throws Exception {
        return java.util.HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(body));
    }

    /**
     * 组合内存对象位置。
     *
     * @param bucket Bucket
     * @param objectKey 对象 Key
     * @return 唯一位置
     */
    private String location(String bucket, String objectKey) {
        return bucket + "/" + objectKey;
    }

    private record StoredEnvelope(
            String objectKey,
            String hash,
            long size,
            String resourceType,
            String resourceId,
            int restoreOrder) {
    }
}
