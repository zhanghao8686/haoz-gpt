package com.haozgpt.module.system.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.system.repository.OperationTaskRepository;
import com.haozgpt.module.system.repository.StorageGovernanceRepository;
import com.haozgpt.module.system.repository.StorageGovernanceRepository.StorageCleanupRecord;
import com.haozgpt.module.system.repository.StorageGovernanceRepository.StorageIssueRecord;
import com.haozgpt.module.system.repository.StorageGovernanceRepository.StoragePage;
import com.haozgpt.module.system.repository.StorageGovernanceRepository.StorageScanRecord;
import com.haozgpt.module.system.service.StorageGovernanceService.CleanupApprovalCommand;
import com.haozgpt.module.system.service.StorageGovernanceService.StorageScanCommand;
import com.haozgpt.storage.core.port.ObjectStorage;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

@ExtendWith(MockitoExtension.class)
class StorageGovernanceServiceTest {

    private static final Instant NOW =
            Instant.parse("2026-08-21T08:00:00Z");

    @Mock
    private StorageGovernanceRepository repository;

    @Mock
    private OperationTaskRepository taskRepository;

    @Mock
    private ObjectStorage objectStorage;

    private StorageGovernanceService service;

    /**
     * 创建固定时钟的存储治理服务。
     */
    @BeforeEach
    void setUp() {
        when(objectStorage.defaultBucket()).thenReturn("haozgpt");
        service = new StorageGovernanceService(
                repository,
                taskRepository,
                objectStorage,
                new ObjectMapper(),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    /**
     * 验证扫描创建限制类型和受管 Bucket，并关联真实扫描主键。
     */
    @Test
    void validatesAndCreatesManagedStorageScan() {
        when(taskRepository.create(
                eq("STORAGE_SCAN"),
                eq("STORAGE_SCAN"),
                eq("PENDING"),
                any(),
                eq(NOW),
                eq(7L))).thenReturn(21L);
        when(repository.createScan(
                21L,
                "CONSISTENCY",
                "haozgpt",
                "documents/")).thenReturn(11L);
        when(taskRepository.linkResource(
                21L,
                "STORAGE_SCAN",
                "11")).thenReturn(true);

        var created = service.createScan(
                7L,
                new StorageScanCommand(
                        " consistency ",
                        null,
                        " documents/ "));

        assertThat(created.id()).isEqualTo(11L);
        assertThat(created.operationTaskId()).isEqualTo(21L);
        assertThat(created.scanType()).isEqualTo("CONSISTENCY");
        assertThat(created.bucket()).isEqualTo("haozgpt");
        assertThatThrownBy(() -> service.createScan(
                7L,
                new StorageScanCommand(
                        "SOURCE_SYNC",
                        null,
                        null)))
                .isInstanceOfSatisfying(
                        HaozGptProblemException.class,
                        exception -> assertThat(exception.type())
                                .isEqualTo("storage-scan-invalid"));
        assertThatThrownBy(() -> service.createScan(
                7L,
                new StorageScanCommand(
                        "SNAPSHOT",
                        "foreign-bucket",
                        null)))
                .isInstanceOfSatisfying(
                        HaozGptProblemException.class,
                        exception -> assertThat(exception.type())
                                .isEqualTo("storage-scan-invalid"));
    }

    /**
     * 验证问题分页参数、问题类型和状态在服务信任边界校验。
     */
    @Test
    void validatesIssuePaginationAndFilters() {
        when(repository.findIssues("ORPHAN", "OPEN", 0, 20))
                .thenReturn(new StoragePage<>(List.of(), 0));

        var page = service.listIssues(
                " orphan ",
                " open ",
                1,
                20);

        assertThat(page.total()).isZero();
        verify(repository).findIssues("ORPHAN", "OPEN", 0, 20);
        assertThatThrownBy(() ->
                service.listIssues("UNKNOWN", null, 1, 20))
                .isInstanceOf(HaozGptProblemException.class);
        assertThatThrownBy(() ->
                service.listIssues(null, null, 0, 20))
                .isInstanceOf(HaozGptProblemException.class);
        assertThatThrownBy(() ->
                service.listIssues(null, null, 1, 101))
                .isInstanceOf(HaozGptProblemException.class);
    }

    /**
     * 验证扫描和清理列表同样使用服务端分页与状态白名单。
     */
    @Test
    void listsScansAndCleanupsWithValidatedPagination() {
        when(repository.findScans(20, 20)).thenReturn(
                new StoragePage<>(
                        List.of(scanRecord()),
                        21));
        when(repository.findCleanups("FAILED", 0, 20))
                .thenReturn(new StoragePage<>(
                        List.of(cleanup(
                                31L,
                                "FAILED",
                                7L,
                                NOW.atOffset(ZoneOffset.UTC),
                                51L)),
                        1));

        var scans = service.listScans(2, 20);
        var cleanups = service.listCleanups(
                " failed ",
                1,
                20);

        assertThat(scans.total()).isEqualTo(21);
        assertThat(scans.totalPages()).isEqualTo(2);
        assertThat(cleanups.items())
                .singleElement()
                .satisfies(cleanup ->
                        assertThat(cleanup.status())
                                .isEqualTo("FAILED"));
        assertThatThrownBy(() ->
                service.listCleanups("UNKNOWN", 1, 20))
                .isInstanceOf(HaozGptProblemException.class);
    }

    /**
     * 验证极大页码不会发生整数回绕，并稳定返回 400 查询错误。
     */
    @Test
    void rejectsPaginationOffsetOverflowBeforeRepositoryQuery() {
        assertThatThrownBy(() ->
                service.listScans(Integer.MAX_VALUE, 100))
                .isInstanceOfSatisfying(
                        HaozGptProblemException.class,
                        exception -> {
                            assertThat(exception.status().value())
                                    .isEqualTo(400);
                            assertThat(exception.type())
                                    .isEqualTo("storage-query-invalid");
                        });
        assertThatThrownBy(() ->
                service.listIssues(
                        null,
                        null,
                        Integer.MAX_VALUE,
                        100))
                .isInstanceOf(HaozGptProblemException.class);
        assertThatThrownBy(() ->
                service.listCleanups(
                        null,
                        Integer.MAX_VALUE,
                        100))
                .isInstanceOf(HaozGptProblemException.class);
        verify(repository, never()).findScans(anyInt(), anyInt());
        verify(repository, never()).findIssues(
                any(),
                any(),
                anyInt(),
                anyInt());
        verify(repository, never()).findCleanups(
                any(),
                anyInt(),
                anyInt());
    }

    /**
     * 验证只有开放孤儿问题允许申请，重复申请幂等返回现有记录。
     */
    @Test
    void createsCleanupOnlyForOpenOrphanAndIsIdempotent() {
        StorageCleanupRecord cleanup = cleanup(
                31L,
                "PENDING",
                null,
                null,
                null);
        when(repository.createCleanupRequest(
                41L,
                "清理无引用对象",
                7L)).thenReturn(Optional.of(cleanup));

        var created = service.createCleanup(
                41L,
                7L,
                " 清理无引用对象 ");
        var repeated = service.createCleanup(
                41L,
                7L,
                " 清理无引用对象 ");

        assertThat(created.id()).isEqualTo(31L);
        assertThat(repeated.id()).isEqualTo(31L);

        when(repository.createCleanupRequest(
                42L,
                "错误申请",
                7L)).thenReturn(Optional.empty());
        when(repository.findIssue(42L)).thenReturn(Optional.of(
                issue(42L, "MISSING", "OPEN")));
        assertThatThrownBy(() -> service.createCleanup(
                42L,
                7L,
                "错误申请"))
                .isInstanceOfSatisfying(
                        HaozGptProblemException.class,
                        exception -> assertThat(exception.type())
                                .isEqualTo("storage-cleanup-conflict"));
    }

    /**
     * 验证批准创建到期任务，拒绝不创建任务，重复同一决定保持幂等。
     */
    @Test
    void approvesOrRejectsCleanupWithRetentionRules() {
        StorageCleanupRecord pending = cleanup(
                31L,
                "PENDING",
                null,
                null,
                null);
        OffsetDateTime retentionUntil =
                NOW.plusSeconds(2 * 86_400)
                        .atOffset(ZoneOffset.UTC);
        StorageCleanupRecord waiting = cleanup(
                31L,
                "WAITING_RETENTION",
                7L,
                retentionUntil,
                51L);
        when(repository.findCleanup(31L)).thenReturn(
                Optional.of(pending),
                Optional.of(waiting),
                Optional.of(waiting));
        when(taskRepository.create(
                eq("STORAGE_CLEANUP"),
                eq("STORAGE_CLEANUP_REQUEST"),
                eq("31"),
                any(),
                eq(retentionUntil.toInstant()),
                eq(7L))).thenReturn(51L);
        when(repository.approveCleanup(
                31L,
                7L,
                "批准清理",
                retentionUntil.toInstant(),
                51L,
                NOW)).thenReturn(true);

        var approved = service.decideCleanup(
                31L,
                7L,
                new CleanupApprovalCommand(
                        true,
                        " 批准清理 ",
                        2));
        var repeated = service.decideCleanup(
                31L,
                7L,
                new CleanupApprovalCommand(
                        true,
                        "重复批准",
                        2));

        assertThat(approved.status()).isEqualTo("WAITING_RETENTION");
        assertThat(approved.retentionUntil())
                .isEqualTo(retentionUntil);
        assertThat(repeated.status()).isEqualTo("WAITING_RETENTION");
        verify(taskRepository).create(
                eq("STORAGE_CLEANUP"),
                eq("STORAGE_CLEANUP_REQUEST"),
                eq("31"),
                any(),
                eq(retentionUntil.toInstant()),
                eq(7L));

        assertThatThrownBy(() -> service.decideCleanup(
                31L,
                7L,
                new CleanupApprovalCommand(
                        true,
                        null,
                        0)))
                .isInstanceOfSatisfying(
                        HaozGptProblemException.class,
                        exception -> assertThat(exception.type())
                                .isEqualTo("storage-cleanup-invalid"));

        StorageCleanupRecord rejectPending = cleanup(
                32L,
                "PENDING",
                null,
                null,
                null);
        StorageCleanupRecord rejected = cleanup(
                32L,
                "REJECTED",
                8L,
                null,
                null);
        when(repository.findCleanup(32L)).thenReturn(
                Optional.of(rejectPending),
                Optional.of(rejected));
        when(repository.rejectCleanup(
                32L,
                8L,
                "证据不足",
                NOW)).thenReturn(true);

        assertThat(service.decideCleanup(
                        32L,
                        8L,
                        new CleanupApprovalCommand(
                                false,
                                " 证据不足 ",
                                null))
                .status()).isEqualTo("REJECTED");
        verify(taskRepository, never()).create(
                eq("STORAGE_CLEANUP"),
                eq("STORAGE_CLEANUP_REQUEST"),
                eq("32"),
                any(),
                any(),
                anyLong());
    }

    /**
     * 创建固定问题记录。
     *
     * @param id 问题主键
     * @param issueType 问题类型
     * @param status 问题状态
     * @return 问题记录
     */
    private StorageIssueRecord issue(
            long id,
            String issueType,
            String status) {
        OffsetDateTime now = NOW.atOffset(ZoneOffset.UTC);
        return new StorageIssueRecord(
                id,
                11L,
                issueType,
                "MINIO",
                "haozgpt",
                "documents/object.pdf",
                12L,
                "KNOWLEDGE",
                "KNOWLEDGE_DOCUMENT",
                "9",
                status,
                null,
                null,
                null,
                now,
                now);
    }

    /**
     * 创建固定扫描记录。
     *
     * @return 扫描记录
     */
    private StorageScanRecord scanRecord() {
        OffsetDateTime now = NOW.atOffset(ZoneOffset.UTC);
        return new StorageScanRecord(
                11L,
                21L,
                "SNAPSHOT",
                "MINIO",
                "haozgpt",
                null,
                "haozgpt",
                "system/manifests/11.jsonl",
                "a".repeat(64),
                2,
                30,
                0,
                0,
                0,
                now,
                now);
    }

    /**
     * 创建固定清理申请记录。
     *
     * @param id 清理申请主键
     * @param status 申请状态
     * @param decisionByUserId 审批管理员
     * @param retentionUntil 保留截止时间
     * @param operationTaskId 运维任务主键
     * @return 清理申请记录
     */
    private StorageCleanupRecord cleanup(
            long id,
            String status,
            Long decisionByUserId,
            OffsetDateTime retentionUntil,
            Long operationTaskId) {
        OffsetDateTime now = NOW.atOffset(ZoneOffset.UTC);
        return new StorageCleanupRecord(
                id,
                41L,
                status,
                "清理无引用对象",
                7L,
                decisionByUserId,
                decisionByUserId == null ? null : "审批备注",
                decisionByUserId == null ? null : now,
                retentionUntil,
                operationTaskId,
                null,
                null,
                now,
                now,
                "ORPHAN",
                "haozgpt",
                "documents/orphan.pdf",
                12L);
    }
}
