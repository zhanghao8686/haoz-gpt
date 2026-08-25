package com.haozgpt.module.knowledge.service;

import com.haozgpt.module.knowledge.repository.KnowledgeImportJobRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeJobRepository;
import com.haozgpt.module.system.api.OperationsTaskContributor;
import com.haozgpt.module.system.api.OperationsTaskContributor.CancelResult;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskContribution;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskQuery;
import com.haozgpt.module.system.api.OperationsTaskContributor.TaskStatusCounts;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 向 System 运行总览贡献知识处理和导入任务。
 */
@Component
public class KnowledgeOperationsTaskContributor
        implements OperationsTaskContributor {

    private static final String KNOWLEDGE_JOB = "KNOWLEDGE_JOB";
    private static final String KNOWLEDGE_IMPORT_JOB =
            "KNOWLEDGE_IMPORT_JOB";
    private static final Set<String> SUPPORTED_TYPES =
            Set.of(KNOWLEDGE_JOB, KNOWLEDGE_IMPORT_JOB);

    private final KnowledgeJobRepository jobRepository;
    private final KnowledgeImportJobRepository importJobRepository;

    /**
     * 创建知识任务贡献者。
     *
     * @param jobRepository 知识处理任务仓储
     * @param importJobRepository 知识导入任务仓储
     */
    public KnowledgeOperationsTaskContributor(
            KnowledgeJobRepository jobRepository,
            KnowledgeImportJobRepository importJobRepository) {
        this.jobRepository = jobRepository;
        this.importJobRepository = importJobRepository;
    }

    /**
     * 返回 Knowledge 模块负责的任务类型。
     *
     * @return 任务类型
     */
    @Override
    public Set<String> supportedTypes() {
        return SUPPORTED_TYPES;
    }

    /**
     * 查询知识处理和导入任务贡献。
     *
     * @param query 统一查询条件
     * @return Knowledge 模块贡献
     */
    @Override
    public OperationTaskContribution query(OperationTaskQuery query) {
        List<OperationTaskContribution> contributions = new ArrayList<>();
        if (query.type() == null || KNOWLEDGE_JOB.equals(query.type())) {
            contributions.add(jobRepository.findOperationTasks(query));
        }
        if (query.type() == null
                || KNOWLEDGE_IMPORT_JOB.equals(query.type())) {
            contributions.add(importJobRepository.findOperationTasks(query));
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
     * 取消知识处理或导入任务。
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
        if (KNOWLEDGE_IMPORT_JOB.equals(type)) {
            return importJobRepository.cancelOperationTask(
                    id,
                    administratorId,
                    reason);
        }
        return jobRepository.cancelOperationTask(
                id,
                administratorId,
                reason);
    }
}
