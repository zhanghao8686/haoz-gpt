package com.haozgpt.module.system.api;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;

/**
 * 各业务模块向运行总览贡献任务事实和取消能力的最小端口。
 */
public interface OperationsTaskContributor {

    /**
     * 返回当前贡献者负责的稳定任务类型。
     *
     * @return 任务类型集合
     */
    Set<String> supportedTypes();

    /**
     * 查询当前模块的任务详情和汇总计数。
     *
     * @param query 统一查询条件
     * @return 当前模块贡献结果
     */
    OperationTaskContribution query(OperationTaskQuery query);

    /**
     * 请求取消当前模块的一条任务。
     *
     * @param type 任务类型
     * @param id 任务主键
     * @param administratorId 取消管理员主键
     * @param reason 取消原因
     * @return 稳定取消结果
     */
    CancelResult cancel(
            String type,
            long id,
            long administratorId,
            String reason);

    enum OperationTaskState {
        QUEUED,
        RUNNING,
        FAILED,
        CANCELLED,
        COMPLETED
    }

    enum CancelDecision {
        ACCEPTED,
        IDEMPOTENT,
        NOT_FOUND,
        INVALID_STATE
    }

    record OperationTaskQuery(
            String type,
            OffsetDateTime from,
            OffsetDateTime to,
            OperationTaskState state,
            int limit) {

        /**
         * 将统一状态转换为各任务表使用的底层状态。
         *
         * @return 底层状态或空
         */
        public String sourceStatus() {
            if (state == null) {
                return null;
            }
            return switch (state) {
                case QUEUED -> "PENDING";
                case COMPLETED -> "SUCCEEDED";
                default -> state.name();
            };
        }
    }

    record OperationTask(
            String type,
            long id,
            OperationTaskState state,
            String sourceStatus,
            String stage,
            Long progressCurrent,
            Long progressTotal,
            String resourceType,
            String resourceId,
            OffsetDateTime createdAt,
            OffsetDateTime startedAt,
            OffsetDateTime completedAt,
            OffsetDateTime updatedAt,
            String errorSummary,
            boolean cancellable) {
    }

    record TaskStatusCounts(
            long queued,
            long running,
            long failed,
            long cancelled,
            long completed) {

        /**
         * 合并另一组任务状态计数。
         *
         * @param other 另一组计数
         * @return 合并后的计数
         */
        public TaskStatusCounts plus(TaskStatusCounts other) {
            return new TaskStatusCounts(
                    queued + other.queued,
                    running + other.running,
                    failed + other.failed,
                    cancelled + other.cancelled,
                    completed + other.completed);
        }

        /**
         * 创建全零计数。
         *
         * @return 全零计数
         */
        public static TaskStatusCounts empty() {
            return new TaskStatusCounts(0, 0, 0, 0, 0);
        }
    }

    record OperationTaskContribution(
            List<OperationTask> items,
            long total,
            TaskStatusCounts counts,
            long modelFailureCount) {
    }

    record CancelResult(
            CancelDecision decision,
            OperationTask task) {
    }
}
