package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.agent.repository.AgentRunRepository;
import com.haozgpt.module.agent.repository.EvaluationRepository;
import com.haozgpt.module.system.api.OperationsTaskContributor.CancelDecision;
import com.haozgpt.module.system.api.OperationsTaskContributor.CancelResult;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTask;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskState;
import java.util.List;
import org.junit.jupiter.api.Test;

class AgentOperationsTaskContributorTest {

    /**
     * 验证取消评测时通过管理员取消链路收敛关联运行。
     */
    @Test
    void cancelsEvaluationAgentRunsWithAdministratorAudit() {
        AgentRunRepository agentRunRepository =
                mock(AgentRunRepository.class);
        EvaluationRepository evaluationRepository =
                mock(EvaluationRepository.class);
        AgentRunService agentRunService = mock(AgentRunService.class);
        when(evaluationRepository.findActiveAgentRunIds(31L))
                .thenReturn(List.of(101L, 102L));
        when(evaluationRepository.cancelOperationTask(31L, 7L))
                .thenReturn(new CancelResult(CancelDecision.ACCEPTED, null));
        AgentOperationsTaskContributor contributor =
                new AgentOperationsTaskContributor(
                        agentRunRepository,
                        evaluationRepository,
                        agentRunService);

        contributor.cancel(
                "EVALUATION_RUN",
                31L,
                7L,
                "停止异常评测");

        var cancellationOrder =
                inOrder(evaluationRepository, agentRunService);
        cancellationOrder.verify(evaluationRepository)
                .cancelOperationTask(31L, 7L);
        cancellationOrder.verify(evaluationRepository)
                .findActiveAgentRunIds(31L);
        cancellationOrder.verify(agentRunService)
                .requestAdministrativeCancellation(
                101L,
                7L,
                "停止异常评测");
        cancellationOrder.verify(agentRunService)
                .requestAdministrativeCancellation(
                102L,
                7L,
                "停止异常评测");
    }

    /**
     * 验证重复取消已取消评测时继续收敛遗留的 Agent 运行。
     */
    @Test
    void retriesLinkedAgentRunCancellationForCancelledEvaluation() {
        AgentRunRepository agentRunRepository =
                mock(AgentRunRepository.class);
        EvaluationRepository evaluationRepository =
                mock(EvaluationRepository.class);
        AgentRunService agentRunService = mock(AgentRunService.class);
        OperationTask cancelledTask = new OperationTask(
                "EVALUATION_RUN",
                31L,
                OperationTaskState.CANCELLED,
                "CANCELLED",
                "COMPLETED",
                1L,
                1L,
                "AGENT",
                "3",
                null,
                null,
                null,
                null,
                null,
                false);
        when(evaluationRepository.cancelOperationTask(31L, 7L))
                .thenReturn(new CancelResult(
                        CancelDecision.IDEMPOTENT,
                        cancelledTask));
        when(evaluationRepository.findActiveAgentRunIds(31L))
                .thenReturn(List.of(101L));
        AgentOperationsTaskContributor contributor =
                new AgentOperationsTaskContributor(
                        agentRunRepository,
                        evaluationRepository,
                        agentRunService);

        contributor.cancel(
                "EVALUATION_RUN",
                31L,
                7L,
                "停止异常评测");

        verify(agentRunService).requestAdministrativeCancellation(
                101L,
                7L,
                "停止异常评测");
    }

    /**
     * 验证重启后重复取消会继续收敛已写入取消请求的运行。
     */
    @Test
    void settlesPreviouslyRequestedAgentRunCancellationAfterRestart() {
        AgentRunRepository agentRunRepository =
                mock(AgentRunRepository.class);
        EvaluationRepository evaluationRepository =
                mock(EvaluationRepository.class);
        AgentRunService agentRunService = mock(AgentRunService.class);
        OperationTask cancellingTask = agentRunTask(
                OperationTaskState.RUNNING,
                "RUNNING",
                false);
        OperationTask cancelledTask = agentRunTask(
                OperationTaskState.CANCELLED,
                "CANCELLED",
                false);
        when(agentRunRepository.findOperationTask(101L))
                .thenReturn(java.util.Optional.of(cancellingTask))
                .thenReturn(java.util.Optional.of(cancelledTask));
        when(agentRunService.requestAdministrativeCancellation(
                        101L,
                        7L,
                        "继续收敛取消请求"))
                .thenReturn(true);
        AgentOperationsTaskContributor contributor =
                new AgentOperationsTaskContributor(
                        agentRunRepository,
                        evaluationRepository,
                        agentRunService);

        CancelResult result = contributor.cancel(
                "AGENT_RUN",
                101L,
                7L,
                "继续收敛取消请求");

        verify(agentRunService).requestAdministrativeCancellation(
                101L,
                7L,
                "继续收敛取消请求");
        assertThat(result.decision()).isEqualTo(CancelDecision.ACCEPTED);
        assertThat(result.task().state())
                .isEqualTo(OperationTaskState.CANCELLED);
    }

    /**
     * 创建 Agent 运行任务。
     *
     * @param state 统一状态
     * @param sourceStatus 来源状态
     * @param cancellable 是否显示取消操作
     * @return Agent 运行任务
     */
    private OperationTask agentRunTask(
            OperationTaskState state,
            String sourceStatus,
            boolean cancellable) {
        return new OperationTask(
                "AGENT_RUN",
                101L,
                state,
                sourceStatus,
                "MODEL_STREAM",
                null,
                null,
                "AGENT",
                "3",
                null,
                null,
                null,
                null,
                null,
                cancellable);
    }
}
