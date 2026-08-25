package com.haozgpt.module.system.service;

import com.haozgpt.module.system.api.OperationsTaskContributor;
import com.haozgpt.module.system.api.OperationsTaskContributor.CancelResult;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskContribution;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskQuery;
import com.haozgpt.module.system.api.OperationsTaskContributor.TaskStatusCounts;
import com.haozgpt.module.system.repository.WebhookRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 贡献 System 自有运维任务和 Webhook 投递事实。
 */
@Component
public class SystemOperationsTaskContributor
        implements OperationsTaskContributor {

    private static final String WEBHOOK_DELIVERY = "WEBHOOK_DELIVERY";
    private static final Set<String> SYSTEM_OPERATION_TYPES = Set.of(
            "STORAGE_SCAN",
            "STORAGE_CLEANUP",
            "ARCHIVE_EXPORT",
            "ARCHIVE_PURGE",
            "ARCHIVE_RESTORE",
            "EXTERNAL_SERVICE_TEST");
    private static final Set<String> SUPPORTED_TYPES = Set.of(
            WEBHOOK_DELIVERY,
            "STORAGE_SCAN",
            "STORAGE_CLEANUP",
            "ARCHIVE_EXPORT",
            "ARCHIVE_PURGE",
            "ARCHIVE_RESTORE",
            "EXTERNAL_SERVICE_TEST");

    private final OperationTaskService operationTaskService;
    private final WebhookRepository webhookRepository;

    /**
     * 创建 System 任务贡献者。
     *
     * @param operationTaskService System 运维任务服务
     * @param webhookRepository Webhook 仓储
     */
    public SystemOperationsTaskContributor(
            OperationTaskService operationTaskService,
            WebhookRepository webhookRepository) {
        this.operationTaskService = operationTaskService;
        this.webhookRepository = webhookRepository;
    }

    /**
     * 返回 System 模块负责的任务类型。
     *
     * @return 任务类型
     */
    @Override
    public Set<String> supportedTypes() {
        return SUPPORTED_TYPES;
    }

    /**
     * 查询 System 运维任务和 Webhook 投递。
     *
     * @param query 统一查询条件
     * @return System 模块贡献
     */
    @Override
    public OperationTaskContribution query(OperationTaskQuery query) {
        List<OperationTaskContribution> contributions = new ArrayList<>();
        if (query.type() == null
                || SYSTEM_OPERATION_TYPES.contains(query.type())) {
            contributions.add(operationTaskService.query(query));
        }
        if (query.type() == null
                || WEBHOOK_DELIVERY.equals(query.type())) {
            contributions.add(webhookRepository.findOperationTasks(query));
        }
        var items = contributions.stream()
                .flatMap(contribution -> contribution.items().stream())
                .sorted(Comparator
                        .comparing(
                                OperationsTaskContributor.OperationTask::createdAt,
                                Comparator.nullsLast(
                                        Comparator.reverseOrder()))
                        .thenComparing(
                                OperationsTaskContributor.OperationTask::type)
                        .thenComparing(
                                OperationsTaskContributor.OperationTask::id,
                                Comparator.reverseOrder()))
                .limit(query.limit())
                .toList();
        long total = contributions.stream()
                .mapToLong(OperationTaskContribution::total)
                .sum();
        TaskStatusCounts counts = contributions.stream()
                .map(OperationTaskContribution::counts)
                .reduce(TaskStatusCounts.empty(), TaskStatusCounts::plus);
        return new OperationTaskContribution(items, total, counts, 0L);
    }

    /**
     * 按任务类型取消 System 模块任务。
     *
     * @param type 任务类型
     * @param id 任务主键
     * @param administratorId 管理员主键
     * @param reason 取消原因
     * @return 取消结果
     */
    @Override
    public CancelResult cancel(
            String type,
            long id,
            long administratorId,
            String reason) {
        if (WEBHOOK_DELIVERY.equals(type)) {
            return webhookRepository.cancelOperationTask(
                    id,
                    administratorId,
                    reason);
        }
        return operationTaskService.cancel(
                type,
                id,
                administratorId,
                reason);
    }
}
