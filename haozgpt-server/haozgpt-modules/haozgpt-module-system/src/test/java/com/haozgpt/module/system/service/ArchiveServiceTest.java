package com.haozgpt.module.system.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.system.api.ArchiveResourceContributor;
import com.haozgpt.module.system.api.ArchiveResourceContributor.ArchivePreview;
import com.haozgpt.module.system.api.ArchiveResourceContributor.ArchiveSelection;
import com.haozgpt.module.system.repository.ArchiveRepository;
import com.haozgpt.module.system.repository.ArchiveRepository.ArchiveBatchRecord;
import com.haozgpt.module.system.repository.ArchiveRepository.ArchivePolicyRecord;
import com.haozgpt.module.system.repository.OperationTaskRepository;
import com.haozgpt.module.system.service.ArchiveService.PolicyCommand;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class ArchiveServiceTest {

    private static final Instant NOW =
            Instant.parse("2026-08-22T03:00:00Z");

    /**
     * 验证资源类型按字典序返回，重复注册在启动期被拒绝。
     */
    @Test
    void buildsSortedContributorRegistryAndRejectsDuplicates() {
        var repository = org.mockito.Mockito.mock(ArchiveRepository.class);
        var taskRepository =
                org.mockito.Mockito.mock(OperationTaskRepository.class);
        var first = contributor(Set.of("WEBHOOK_DELIVERY", "AGENT_RUN"));
        var second = contributor(Set.of("KNOWLEDGE_JOB"));

        var service = service(
                repository,
                taskRepository,
                List.of(first, second));

        assertThat(service.resourceTypes()).containsExactly(
                "AGENT_RUN",
                "KNOWLEDGE_JOB",
                "WEBHOOK_DELIVERY");
        assertThatThrownBy(() -> service(
                repository,
                taskRepository,
                List.of(first, contributor(Set.of("AGENT_RUN")))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("重复");
    }

    /**
     * 验证策略校验资源类型、Cron、选择上限和安全对象前缀。
     */
    @Test
    void validatesPolicyAtServiceBoundary() {
        var repository = org.mockito.Mockito.mock(ArchiveRepository.class);
        var taskRepository =
                org.mockito.Mockito.mock(OperationTaskRepository.class);
        var service = service(
                repository,
                taskRepository,
                List.of(contributor(Set.of("AGENT_RUN"))));

        assertThatThrownBy(() -> service.createPolicy(
                7L,
                policy("UNKNOWN", "MANUAL", null, Map.of(), "archive")))
                .isInstanceOf(HaozGptProblemException.class);
        assertThatThrownBy(() -> service.createPolicy(
                7L,
                policy(
                        "AGENT_RUN",
                        "SCHEDULED",
                        "not-a-cron",
                        Map.of(),
                        "archive")))
                .isInstanceOf(HaozGptProblemException.class);
        assertThatThrownBy(() -> service.createPolicy(
                7L,
                policy(
                        "AGENT_RUN",
                        "MANUAL",
                        null,
                        Map.of("limit", 1001),
                        "archive")))
                .isInstanceOf(HaozGptProblemException.class);
        assertThatThrownBy(() -> service.createPolicy(
                7L,
                policy(
                        "AGENT_RUN",
                        "MANUAL",
                        null,
                        Map.of(),
                        "../archive")))
                .isInstanceOf(HaozGptProblemException.class);
    }

    /**
     * 验证预览使用固定时钟计算截止时间并保存同一批次创建时间。
     */
    @Test
    void previewsWithStableCutoffAndConfiguredLimit() {
        var repository = org.mockito.Mockito.mock(ArchiveRepository.class);
        var taskRepository =
                org.mockito.Mockito.mock(OperationTaskRepository.class);
        var contributor = contributor(Set.of("AGENT_RUN"));
        var service = service(
                repository,
                taskRepository,
                List.of(contributor));
        ArchivePolicyRecord policy = policyRecord(
                11L,
                "AGENT_RUN",
                30,
                "{\"limit\":25}");
        ArchivePreview preview = new ArchivePreview(
                2,
                120,
                NOW.minusSeconds(5000),
                NOW.minusSeconds(1000));
        when(repository.findPolicy(11L)).thenReturn(
                java.util.Optional.of(policy));
        when(contributor.preview(new ArchiveSelection(
                "AGENT_RUN",
                NOW.minusSeconds(30L * 86_400),
                25))).thenReturn(preview);
        when(repository.createBatch(
                11L,
                preview,
                7L,
                NOW)).thenReturn(batchRecord(
                        21L,
                        11L,
                        "PREVIEWED",
                        null,
                        NOW));

        var batch = service.preview(11L, 7L);

        assertThat(batch.id()).isEqualTo(21L);
        assertThat(batch.status()).isEqualTo("PREVIEWED");
        verify(repository).createBatch(11L, preview, 7L, NOW);
    }

    /**
     * 验证管理员可停用归档策略并返回最新状态。
     */
    @Test
    void updatesArchivePolicyEnabledState() {
        var repository = org.mockito.Mockito.mock(ArchiveRepository.class);
        var taskRepository =
                org.mockito.Mockito.mock(OperationTaskRepository.class);
        var service = service(repository, taskRepository, List.of());
        ArchivePolicyRecord enabledPolicy = policyRecord(
                11L,
                "AGENT_RUN",
                30,
                "{}");
        ArchivePolicyRecord disabledPolicy = new ArchivePolicyRecord(
                enabledPolicy.id(),
                enabledPolicy.name(),
                enabledPolicy.resourceType(),
                enabledPolicy.retentionDays(),
                enabledPolicy.executionMode(),
                enabledPolicy.scheduleCron(),
                enabledPolicy.selectionConfigJson(),
                enabledPolicy.storageType(),
                enabledPolicy.archiveBucket(),
                enabledPolicy.archivePrefix(),
                false,
                enabledPolicy.createdByUserId(),
                enabledPolicy.createdAt(),
                NOW.atOffset(ZoneOffset.UTC));
        when(repository.findPolicy(11L)).thenReturn(
                java.util.Optional.of(enabledPolicy),
                java.util.Optional.of(disabledPolicy));
        when(repository.updatePolicyEnabled(11L, false, NOW))
                .thenReturn(true);

        var updated = service.setPolicyEnabled(11L, false);

        assertThat(updated.enabled()).isFalse();
        verify(repository).updatePolicyEnabled(11L, false, NOW);
    }

    /**
     * 验证到期定时策略先生成预览，再自动批准导出任务。
     */
    @Test
    void schedulesDuePolicyThroughPreviewAndExecution() {
        var repository = org.mockito.Mockito.mock(ArchiveRepository.class);
        var taskRepository =
                org.mockito.Mockito.mock(OperationTaskRepository.class);
        var contributor = contributor(Set.of("AGENT_RUN"));
        var service = service(
                repository,
                taskRepository,
                List.of(contributor));
        OffsetDateTime updatedAt = NOW.minusSeconds(120)
                .atOffset(ZoneOffset.UTC);
        ArchivePolicyRecord policy = new ArchivePolicyRecord(
                11L,
                "定时运行归档",
                "AGENT_RUN",
                30,
                "SCHEDULED",
                "0 * * * * *",
                "{\"limit\":25}",
                "MINIO",
                "archive-bucket",
                "archive",
                true,
                7L,
                NOW.minusSeconds(3600).atOffset(ZoneOffset.UTC),
                updatedAt);
        ArchivePreview preview = new ArchivePreview(
                2,
                120,
                NOW.minusSeconds(5000),
                NOW.minusSeconds(1000));
        ArchiveBatchRecord batch = batchRecord(
                21L,
                11L,
                "PREVIEWED",
                null,
                NOW);
        when(repository.findEnabledScheduledPolicies(100))
                .thenReturn(List.of(policy));
        when(repository.claimScheduledPolicy(
                11L,
                updatedAt,
                NOW)).thenReturn(true);
        when(contributor.preview(new ArchiveSelection(
                "AGENT_RUN",
                NOW.minusSeconds(30L * 86_400),
                25))).thenReturn(preview);
        when(repository.createBatch(
                11L,
                preview,
                7L,
                NOW)).thenReturn(batch);
        when(taskRepository.create(
                "ARCHIVE_EXPORT",
                "ARCHIVE_BATCH",
                "21",
                "{\"batchId\":21}",
                NOW,
                7L)).thenReturn(31L);
        when(repository.approveBatch(
                21L,
                31L,
                7L,
                NOW)).thenReturn(true);

        assertThat(service.scheduleNextDuePolicy()).isTrue();

        var order = org.mockito.Mockito.inOrder(
                repository,
                contributor,
                taskRepository);
        order.verify(repository).claimScheduledPolicy(
                11L,
                updatedAt,
                NOW);
        order.verify(contributor).preview(new ArchiveSelection(
                "AGENT_RUN",
                NOW.minusSeconds(30L * 86_400),
                25));
        order.verify(repository).createBatch(
                11L,
                preview,
                7L,
                NOW);
        order.verify(taskRepository).create(
                "ARCHIVE_EXPORT",
                "ARCHIVE_BATCH",
                "21",
                "{\"batchId\":21}",
                NOW,
                7L);
        order.verify(repository).approveBatch(
                21L,
                31L,
                7L,
                NOW);
    }

    /**
     * 验证清单已校验但清理失败的批次仍可用于修复性恢复。
     */
    @Test
    void restoresVerifiedFailedBatch() {
        var repository = org.mockito.Mockito.mock(ArchiveRepository.class);
        var taskRepository =
                org.mockito.Mockito.mock(OperationTaskRepository.class);
        var service = service(repository, taskRepository, List.of());
        ArchiveBatchRecord failedBatch = verifiedBatchRecord(
                "FAILED",
                21L);
        ArchiveBatchRecord linkedBatch = verifiedBatchRecord(
                "FAILED",
                31L);
        when(repository.findBatch(21L)).thenReturn(
                java.util.Optional.of(failedBatch),
                java.util.Optional.of(linkedBatch));
        when(taskRepository.create(
                eq("ARCHIVE_RESTORE"),
                eq("ARCHIVE_BATCH"),
                eq("21"),
                eq("{\"resourceIds\":[]}"),
                eq(NOW),
                eq(7L))).thenReturn(31L);
        when(repository.linkRestoreTask(21L, 31L, NOW))
                .thenReturn(true);

        var restored = service.restore(21L, 7L, List.of());

        assertThat(restored.status()).isEqualTo("FAILED");
        assertThat(restored.operationTaskId()).isEqualTo(31L);
        verify(repository).linkRestoreTask(21L, 31L, NOW);
    }

    /**
     * 创建固定资源类型贡献器。
     *
     * @param resourceTypes 资源类型
     * @return 贡献器
     */
    private ArchiveResourceContributor contributor(
            Set<String> resourceTypes) {
        ArchiveResourceContributor contributor =
                org.mockito.Mockito.mock(ArchiveResourceContributor.class);
        when(contributor.supportedResourceTypes()).thenReturn(resourceTypes);
        return contributor;
    }

    /**
     * 创建固定时钟的归档服务。
     *
     * @param repository 归档仓储
     * @param taskRepository 运维任务仓储
     * @param contributors 归档贡献器
     * @return 归档服务
     */
    private ArchiveService service(
            ArchiveRepository repository,
            OperationTaskRepository taskRepository,
            List<ArchiveResourceContributor> contributors) {
        return new ArchiveService(
                repository,
                taskRepository,
                contributors,
                new ObjectMapper(),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    /**
     * 创建归档策略命令。
     *
     * @param resourceType 资源类型
     * @param executionMode 执行方式
     * @param scheduleCron 可选 Cron
     * @param selectionConfig 选择配置
     * @param archivePrefix 归档前缀
     * @return 策略命令
     */
    private PolicyCommand policy(
            String resourceType,
            String executionMode,
            String scheduleCron,
            Map<String, Object> selectionConfig,
            String archivePrefix) {
        return new PolicyCommand(
                "历史运行",
                resourceType,
                30,
                executionMode,
                scheduleCron,
                selectionConfig,
                "MINIO",
                "archive-bucket",
                archivePrefix,
                true);
    }

    /**
     * 创建固定策略记录。
     *
     * @param id 策略主键
     * @param resourceType 资源类型
     * @param retentionDays 保留天数
     * @param selectionConfigJson 选择配置 JSON
     * @return 策略记录
     */
    private ArchivePolicyRecord policyRecord(
            long id,
            String resourceType,
            int retentionDays,
            String selectionConfigJson) {
        OffsetDateTime now = NOW.atOffset(ZoneOffset.UTC);
        return new ArchivePolicyRecord(
                id,
                "历史运行",
                resourceType,
                retentionDays,
                "MANUAL",
                null,
                selectionConfigJson,
                "MINIO",
                "archive-bucket",
                "archive",
                true,
                7L,
                now,
                now);
    }

    /**
     * 创建固定批次记录。
     *
     * @param id 批次主键
     * @param policyId 策略主键
     * @param status 批次状态
     * @param operationTaskId 运维任务主键
     * @param createdAt 创建时间
     * @return 批次记录
     */
    private ArchiveBatchRecord batchRecord(
            long id,
            long policyId,
            String status,
            Long operationTaskId,
            Instant createdAt) {
        OffsetDateTime time = createdAt.atOffset(ZoneOffset.UTC);
        return new ArchiveBatchRecord(
                id,
                policyId,
                status,
                NOW.minusSeconds(5000).atOffset(ZoneOffset.UTC),
                NOW.minusSeconds(1000).atOffset(ZoneOffset.UTC),
                2,
                120L,
                null,
                null,
                null,
                operationTaskId,
                7L,
                null,
                null,
                null,
                null,
                null,
                time,
                time,
                "AGENT_RUN",
                30,
                "{\"limit\":25}",
                "archive-bucket",
                "archive");
    }

    /**
     * 创建清单已校验的归档批次。
     *
     * @param status 批次状态
     * @param operationTaskId 当前任务主键
     * @return 已校验批次
     */
    private ArchiveBatchRecord verifiedBatchRecord(
            String status,
            long operationTaskId) {
        OffsetDateTime now = NOW.atOffset(ZoneOffset.UTC);
        return new ArchiveBatchRecord(
                21L,
                11L,
                status,
                NOW.minusSeconds(5000).atOffset(ZoneOffset.UTC),
                NOW.minusSeconds(1000).atOffset(ZoneOffset.UTC),
                2,
                120L,
                "archive-bucket",
                "archive/21/manifest.json",
                "a".repeat(64),
                operationTaskId,
                7L,
                7L,
                now.minusHours(1),
                now.minusMinutes(30),
                now.minusMinutes(20),
                status.equals("FAILED")
                        ? "archive-purge-conflict"
                        : null,
                now.minusHours(2),
                now,
                "AGENT_RUN",
                30,
                "{\"limit\":25}",
                "archive-bucket",
                "archive");
    }
}
