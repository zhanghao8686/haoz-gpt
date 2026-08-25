package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.repository.AgentRunRepository;
import com.haozgpt.module.agent.repository.EvaluationRepository;
import com.haozgpt.module.system.api.OperationsTaskContributor;
import com.haozgpt.module.system.api.OperationsTaskContributor.CancelDecision;
import com.haozgpt.module.system.api.OperationsTaskContributor.CancelResult;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskContribution;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskQuery;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskState;
import com.haozgpt.module.system.api.OperationsTaskContributor.TaskStatusCounts;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 向 System 运行总览贡献 Agent 运行和评测任务。
 */
@Component
public class AgentOperationsTaskContributor
        implements OperationsTaskContributor {

    private static final String AGENT_RUN = "AGENT_RUN";
    private static final String EVALUATION_RUN = "EVALUATION_RUN";
    private static final Set<String> SUPPORTED_TYPES =
            Set.of(AGENT_RUN, EVALUATION_RUN);

    private final AgentRunRepository agentRunRepository;
    private final EvaluationRepository evaluationRepository;
    private final AgentRunService agentRunService;

    /**
     * 创建 Agent 任务贡献者。
     *
     * @param agentRunRepository Agent 运行仓储
     * @param evaluationRepository 评测仓储
     * @param agentRunService Agent 运行服务
     */
    public AgentOperationsTaskContributor(
            AgentRunRepository agentRunRepository,
            EvaluationRepository evaluationRepository,
            AgentRunService agentRunService) {
        this.agentRunRepository = agentRunRepository;
        this.evaluationRepository = evaluationRepository;
        this.agentRunService = agentRunService;
    }

    /**
     * 返回 Agent 模块负责的任务类型。
     *
     * @return 任务类型
     */
    @Override
    public Set<String> supportedTypes() {
        return SUPPORTED_TYPES;
    }

    /**
     * 查询 Agent 运行和评测任务贡献。
     *
     * @param query 统一查询条件
     * @return Agent 模块贡献
     */
    @Override
    public OperationTaskContribution query(OperationTaskQuery query) {
        List<OperationTaskContribution> contributions = new ArrayList<>();
        if (query.type() == null || AGENT_RUN.equals(query.type())) {
            contributions.add(agentRunRepository.findOperationTasks(query));
        }
        if (query.type() == null || EVALUATION_RUN.equals(query.type())) {
            contributions.add(evaluationRepository.findOperationTasks(query));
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
        long modelFailures = contributions.stream()
                .mapToLong(OperationTaskContribution::modelFailureCount)
                .sum();
        TaskStatusCounts counts = contributions.stream()
                .map(OperationTaskContribution::counts)
                .reduce(TaskStatusCounts.empty(), TaskStatusCounts::plus);
        return new OperationTaskContribution(
                items,
                total,
                counts,
                modelFailures);
    }

    /**
     * 取消 Agent 运行或评测任务。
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
        if (EVALUATION_RUN.equals(type)) {
            CancelResult result = evaluationRepository.cancelOperationTask(
                    id,
                    administratorId);
            if (result.decision() == CancelDecision.ACCEPTED
                    || result.task() != null
                    && result.task().state()
                            == OperationTaskState.CANCELLED) {
                List<Long> activeAgentRunIds =
                        evaluationRepository.findActiveAgentRunIds(id);
                activeAgentRunIds.forEach(activeAgentRunId ->
                        agentRunService.requestAdministrativeCancellation(
                                activeAgentRunId,
                                administratorId,
                                reason));
            }
            return result;
        }
        var existing = agentRunRepository.findOperationTask(id);
        if (existing.isEmpty()) {
            return new CancelResult(CancelDecision.NOT_FOUND, null);
        }
        var task = existing.orElseThrow();
        if (task.state() != OperationTaskState.RUNNING) {
            return new CancelResult(CancelDecision.IDEMPOTENT, task);
        }
        boolean accepted = agentRunService.requestAdministrativeCancellation(
                id,
                administratorId,
                reason);
        var refreshed = agentRunRepository.findOperationTask(id)
                .orElse(task);
        if (accepted) {
            return new CancelResult(CancelDecision.ACCEPTED, refreshed);
        }
        return refreshed.state() == OperationTaskState.RUNNING
                ? new CancelResult(CancelDecision.INVALID_STATE, refreshed)
                : new CancelResult(CancelDecision.IDEMPOTENT, refreshed);
    }
}
