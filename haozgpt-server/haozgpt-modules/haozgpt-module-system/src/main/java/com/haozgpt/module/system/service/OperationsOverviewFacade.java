package com.haozgpt.module.system.service;

import com.haozgpt.module.system.api.OperationsTaskContributor;
import com.haozgpt.module.system.api.OperationsTaskContributor.CancelDecision;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTask;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskContribution;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskQuery;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskState;
import com.haozgpt.module.system.api.OperationsTaskContributor.TaskStatusCounts;
import com.haozgpt.module.system.repository.OperationsHealthRepository;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 聚合各模块现有任务事实并提供统一取消入口。
 */
@Service
public class OperationsOverviewFacade {

    private static final int MAX_PAGE_SIZE = 100;

    private final List<OperationsTaskContributor> contributors;
    private final OperationsHealthRepository healthRepository;

    /**
     * 创建运行总览 Facade。
     *
     * @param contributors 各模块任务贡献者
     * @param healthRepository 系统健康事实仓储
     */
    public OperationsOverviewFacade(
            List<OperationsTaskContributor> contributors,
            OperationsHealthRepository healthRepository) {
        this.contributors = List.copyOf(contributors);
        this.healthRepository = healthRepository;
    }

    /**
     * 按类型和时间聚合任务统计与全局分页详情。
     *
     * @param type 可选任务类型
     * @param state 可选统一任务状态
     * @param from 可选开始时间
     * @param to 可选结束时间
     * @param page 页码
     * @param size 每页数量
     * @return 运行总览
     */
    public OverviewView overview(
            String type,
            String state,
            OffsetDateTime from,
            OffsetDateTime to,
            int page,
            int size) {
        validatePage(page, size);
        if (from != null && to != null && from.isAfter(to)) {
            throw invalidQuery("开始时间不能晚于结束时间");
        }
        String normalizedType = normalizeType(type);
        OperationTaskState normalizedState = normalizeState(state);
        List<OperationsTaskContributor> selected =
                selectContributors(normalizedType);
        int prefixLimit;
        try {
            prefixLimit = Math.multiplyExact(page, size);
        } catch (ArithmeticException exception) {
            throw invalidQuery("分页范围过大");
        }
        OperationTaskQuery query = new OperationTaskQuery(
                normalizedType,
                from,
                to,
                normalizedState,
                prefixLimit);
        List<OperationTask> mergedItems = new ArrayList<>();
        TaskStatusCounts counts = TaskStatusCounts.empty();
        long total = 0;
        long modelFailureCount = 0;
        for (OperationsTaskContributor contributor : selected) {
            OperationTaskContribution contribution = contributor.query(query);
            mergedItems.addAll(contribution.items());
            counts = counts.plus(contribution.counts());
            total += contribution.total();
            modelFailureCount += contribution.modelFailureCount();
        }
        mergedItems.sort(Comparator
                .comparing(OperationTask::createdAt,
                        Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(OperationTask::type)
                .thenComparing(OperationTask::id, Comparator.reverseOrder()));
        int offset = (page - 1) * size;
        List<OperationTask> pageItems = offset >= mergedItems.size()
                ? List.of()
                : List.copyOf(mergedItems.subList(
                        offset,
                        Math.min(offset + size, mergedItems.size())));
        long totalPages = total == 0 ? 0 : (total + size - 1) / size;
        var flywayHealth = healthRepository.flywayHealth();
        var storageCapacity = healthRepository.storageCapacity();
        return new OverviewView(
                counts,
                new TaskPage(
                        page,
                        size,
                        total,
                        totalPages,
                        pageItems),
                new HealthSummary(
                        modelFailureCount,
                        flywayHealth.status(),
                        flywayHealth.version(),
                        new StorageCapacitySummary(
                                storageCapacity.status(),
                                storageCapacity.usedBytes(),
                                storageCapacity.totalBytes())));
    }

    /**
     * 通过对应模块贡献者取消任务。
     *
     * @param type 任务类型
     * @param id 任务主键
     * @param administratorId 管理员主键
     * @param reason 取消原因
     * @return 取消结果
     */
    public CancellationView cancel(
            String type,
            long id,
            long administratorId,
            String reason) {
        String normalizedType = normalizeType(type);
        if (normalizedType == null) {
            throw unsupportedType();
        }
        String normalizedReason = reason == null ? "" : reason.trim();
        if (normalizedReason.isEmpty()) {
            throw invalidQuery("取消原因不能为空");
        }
        OperationsTaskContributor contributor = contributors.stream()
                .filter(candidate ->
                        candidate.supportedTypes().contains(normalizedType))
                .findFirst()
                .orElseThrow(OperationsOverviewFacade::unsupportedType);
        var result = contributor.cancel(
                normalizedType,
                id,
                administratorId,
                normalizedReason);
        if (result.decision() == CancelDecision.NOT_FOUND) {
            throw new HaozGptProblemException(
                    HttpStatus.NOT_FOUND,
                    "operation-task-not-found",
                    "任务不存在",
                    "没有找到指定运行任务");
        }
        if (result.decision() == CancelDecision.INVALID_STATE) {
            throw new HaozGptProblemException(
                    HttpStatus.CONFLICT,
                    "operation-task-not-cancellable",
                    "任务不可取消",
                    "当前任务类型或状态不支持取消");
        }
        return new CancellationView(
                normalizedType,
                id,
                result.decision() == CancelDecision.IDEMPOTENT,
                result.task());
    }

    /**
     * 选择需要参与本次查询的贡献者。
     *
     * @param type 可选任务类型
     * @return 贡献者列表
     */
    private List<OperationsTaskContributor> selectContributors(String type) {
        if (type == null) {
            return contributors;
        }
        List<OperationsTaskContributor> selected = contributors.stream()
                .filter(contributor ->
                        contributor.supportedTypes().contains(type))
                .toList();
        if (selected.isEmpty()) {
            throw unsupportedType();
        }
        return selected;
    }

    /**
     * 校验分页参数。
     *
     * @param page 页码
     * @param size 每页数量
     */
    private void validatePage(int page, int size) {
        if (page < 1 || size < 1 || size > MAX_PAGE_SIZE) {
            throw invalidQuery("分页参数必须为正数且每页不能超过 100 条");
        }
    }

    /**
     * 规范化可选任务类型。
     *
     * @param type 原始类型
     * @return 大写任务类型或空
     */
    private String normalizeType(String type) {
        if (type == null || type.isBlank()) {
            return null;
        }
        return type.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * 规范化可选统一任务状态。
     *
     * @param state 原始状态
     * @return 统一状态或空
     */
    private OperationTaskState normalizeState(String state) {
        if (state == null || state.isBlank()) {
            return null;
        }
        try {
            return OperationTaskState.valueOf(
                    state.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw invalidQuery("任务状态不支持");
        }
    }

    /**
     * 创建查询参数错误。
     *
     * @param detail 错误说明
     * @return 业务错误
     */
    private HaozGptProblemException invalidQuery(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "operation-query-invalid",
                "运行任务查询无效",
                detail);
    }

    /**
     * 创建不支持任务类型错误。
     *
     * @return 业务错误
     */
    private static HaozGptProblemException unsupportedType() {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "operation-task-type-unsupported",
                "任务类型不支持",
                "当前任务类型不支持统一查询或取消");
    }

    public record OverviewView(
            TaskStatusCounts counts,
            TaskPage tasks,
            HealthSummary health) {
    }

    public record TaskPage(
            int page,
            int size,
            long total,
            long totalPages,
            List<OperationTask> items) {
    }

    public record HealthSummary(
            long modelFailureCount,
            String flywayStatus,
            String flywayVersion,
            StorageCapacitySummary storage) {
    }

    public record StorageCapacitySummary(
            String status,
            Long usedBytes,
            Long totalBytes) {
    }

    public record CancellationView(
            String type,
            long id,
            boolean idempotent,
            OperationTask task) {
    }
}
