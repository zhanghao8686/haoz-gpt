package com.haozgpt.module.system.service;

import com.haozgpt.module.system.api.OperationsTaskContributor.CancelDecision;
import com.haozgpt.module.system.api.OperationsTaskContributor.CancelResult;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTask;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskContribution;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskQuery;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskState;
import com.haozgpt.module.system.api.OperationsTaskContributor.TaskStatusCounts;
import com.haozgpt.module.system.repository.OperationTaskRepository;
import com.haozgpt.module.system.repository.OperationTaskRepository.OperationTaskRecord;
import org.springframework.stereotype.Service;

/**
 * 提供 System 自有运维任务的统一查询和取消语义。
 */
@Service
public class OperationTaskService {

    private final OperationTaskRepository repository;

    /**
     * 创建运维任务服务。
     *
     * @param repository 运维任务仓储
     */
    public OperationTaskService(OperationTaskRepository repository) {
        this.repository = repository;
    }

    /**
     * 查询 System 自有运维任务贡献。
     *
     * @param query 统一查询条件
     * @return 任务贡献
     */
    public OperationTaskContribution query(OperationTaskQuery query) {
        var page = repository.findTasks(
                query.type(),
                query.from(),
                query.to(),
                query.sourceStatus(),
                query.limit());
        var counts = page.counts();
        return new OperationTaskContribution(
                page.items().stream().map(this::toTask).toList(),
                counts.total(),
                new TaskStatusCounts(
                        counts.queued(),
                        counts.running(),
                        counts.failed(),
                        counts.cancelled(),
                        counts.completed()),
                0L);
    }

    /**
     * 幂等取消一条 System 自有运维任务。
     *
     * @param type 任务类型
     * @param id 任务主键
     * @param administratorId 管理员主键
     * @param reason 取消原因
     * @return 取消结果
     */
    public CancelResult cancel(
            String type,
            long id,
            long administratorId,
            String reason) {
        var existing = repository.findByTypeAndId(type, id);
        if (existing.isEmpty()) {
            return new CancelResult(CancelDecision.NOT_FOUND, null);
        }
        OperationTaskRecord current = existing.orElseThrow();
        if (isTerminal(current.status())) {
            return new CancelResult(
                    CancelDecision.IDEMPOTENT,
                    toTask(current));
        }
        if (!repository.cancel(
                type,
                id,
                administratorId,
                reason)) {
            OperationTaskRecord refreshed = repository
                    .findByTypeAndId(type, id)
                    .orElse(current);
            return isTerminal(refreshed.status())
                    ? new CancelResult(
                            CancelDecision.IDEMPOTENT,
                            toTask(refreshed))
                    : new CancelResult(
                            CancelDecision.INVALID_STATE,
                            toTask(refreshed));
        }
        return new CancelResult(
                CancelDecision.ACCEPTED,
                repository.findByTypeAndId(type, id)
                        .map(this::toTask)
                        .orElseThrow());
    }

    /**
     * 将运维任务记录转换为统一详情。
     *
     * @param record 运维任务记录
     * @return 统一任务详情
     */
    private OperationTask toTask(OperationTaskRecord record) {
        return new OperationTask(
                record.taskType(),
                record.id(),
                state(record.status()),
                record.status(),
                record.stage(),
                record.progressCurrent(),
                record.progressTotal(),
                record.resourceType(),
                record.resourceId(),
                record.createdAt(),
                record.startedAt(),
                record.completedAt(),
                record.updatedAt(),
                record.errorSummary(),
                isCancellable(record));
    }

    /**
     * 转换底层任务状态。
     *
     * @param status 底层状态
     * @return 统一状态
     */
    private OperationTaskState state(String status) {
        return switch (status) {
            case "PENDING" -> OperationTaskState.QUEUED;
            case "RUNNING" -> OperationTaskState.RUNNING;
            case "FAILED" -> OperationTaskState.FAILED;
            case "CANCELLED" -> OperationTaskState.CANCELLED;
            default -> OperationTaskState.COMPLETED;
        };
    }

    /**
     * 判断任务是否已经进入终态。
     *
     * @param status 底层状态
     * @return 是否终态
     */
    private boolean isTerminal(String status) {
        return "SUCCEEDED".equals(status)
                || "FAILED".equals(status)
                || "CANCELLED".equals(status);
    }

    /**
     * 判断任务是否仍处于可取消边界内。
     *
     * @param record 运维任务
     * @return 是否允许取消
     */
    private boolean isCancellable(OperationTaskRecord record) {
        if ("STORAGE_CLEANUP".equals(record.taskType())
                && "DELETING".equals(record.stage())) {
            return false;
        }
        if (("ARCHIVE_EXPORT".equals(record.taskType())
                || "ARCHIVE_PURGE".equals(record.taskType()))
                && ("ARCHIVE_PURGE".equals(record.stage())
                || "PURGING".equals(record.stage()))) {
            return false;
        }
        if ("ARCHIVE_RESTORE".equals(record.taskType())
                && "RESTORING".equals(record.stage())) {
            return false;
        }
        return "PENDING".equals(record.status())
                || "RUNNING".equals(record.status());
    }
}
