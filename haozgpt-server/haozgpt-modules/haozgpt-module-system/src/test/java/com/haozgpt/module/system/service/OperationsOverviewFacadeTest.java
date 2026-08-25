package com.haozgpt.module.system.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.system.api.OperationsTaskContributor;
import com.haozgpt.module.system.api.OperationsTaskContributor.CancelDecision;
import com.haozgpt.module.system.api.OperationsTaskContributor.CancelResult;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTask;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskContribution;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskQuery;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskState;
import com.haozgpt.module.system.api.OperationsTaskContributor.TaskStatusCounts;
import com.haozgpt.module.system.repository.OperationsHealthRepository;
import com.haozgpt.module.system.repository.OperationsHealthRepository.FlywayHealth;
import com.haozgpt.module.system.repository.OperationsHealthRepository.StorageCapacity;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class OperationsOverviewFacadeTest {

    private OperationsTaskContributor agentContributor;
    private OperationsTaskContributor knowledgeContributor;
    private OperationsHealthRepository healthRepository;
    private OperationsOverviewFacade facade;

    /**
     * 创建三个受控任务来源和健康事实仓储。
     */
    @BeforeEach
    void setUp() {
        agentContributor = mock(OperationsTaskContributor.class);
        knowledgeContributor = mock(OperationsTaskContributor.class);
        healthRepository = mock(OperationsHealthRepository.class);
        when(agentContributor.supportedTypes())
                .thenReturn(Set.of("AGENT_RUN", "EVALUATION_RUN"));
        when(knowledgeContributor.supportedTypes())
                .thenReturn(Set.of("KNOWLEDGE_JOB", "KNOWLEDGE_IMPORT_JOB"));
        when(healthRepository.flywayHealth())
                .thenReturn(new FlywayHealth("READY", "15"));
        when(healthRepository.storageCapacity())
                .thenReturn(new StorageCapacity(
                        "AVAILABLE",
                        2048L,
                        null));
        facade = new OperationsOverviewFacade(
                List.of(agentContributor, knowledgeContributor),
                healthRepository);
    }

    /**
     * 验证总览合并各来源统计，按时间全局分页并保留真实健康摘要。
     */
    @Test
    void aggregatesContributorsWithGlobalPaginationAndHealthSummary() {
        when(agentContributor.query(any())).thenReturn(new OperationTaskContribution(
                List.of(
                        task("AGENT_RUN", 11L, OperationTaskState.RUNNING,
                                "2026-08-21T08:00:00Z", true),
                        task("EVALUATION_RUN", 12L, OperationTaskState.FAILED,
                                "2026-08-21T06:00:00Z", false)),
                2L,
                new TaskStatusCounts(0, 1, 1, 0, 0),
                3L));
        when(knowledgeContributor.query(any())).thenReturn(new OperationTaskContribution(
                List.of(
                        task("KNOWLEDGE_JOB", 21L, OperationTaskState.QUEUED,
                                "2026-08-21T07:00:00Z", true),
                        task("KNOWLEDGE_IMPORT_JOB", 22L, OperationTaskState.COMPLETED,
                                "2026-08-21T05:00:00Z", false)),
                2L,
                new TaskStatusCounts(1, 0, 0, 0, 1),
                0L));

        var overview = facade.overview(
                null,
                null,
                OffsetDateTime.parse("2026-08-21T00:00:00Z"),
                OffsetDateTime.parse("2026-08-22T00:00:00Z"),
                1,
                3);

        assertThat(overview.counts())
                .isEqualTo(new TaskStatusCounts(1, 1, 1, 0, 1));
        assertThat(overview.tasks().total()).isEqualTo(4L);
        assertThat(overview.tasks().items())
                .extracting(OperationTask::id)
                .containsExactly(11L, 21L, 12L);
        assertThat(overview.health().modelFailureCount()).isEqualTo(3L);
        assertThat(overview.health().flywayStatus()).isEqualTo("READY");
        assertThat(overview.health().flywayVersion()).isEqualTo("15");
        assertThat(overview.health().storage().status()).isEqualTo("AVAILABLE");
        assertThat(overview.health().storage().usedBytes()).isEqualTo(2048L);
        assertThat(overview.health().storage().totalBytes()).isNull();
    }

    /**
     * 验证任务类型筛选只访问拥有该类型的贡献者。
     */
    @Test
    void queriesOnlyContributorOwningSelectedType() {
        when(knowledgeContributor.query(any())).thenReturn(new OperationTaskContribution(
                List.of(task(
                        "KNOWLEDGE_JOB",
                        21L,
                        OperationTaskState.QUEUED,
                        "2026-08-21T07:00:00Z",
                        true)),
                1L,
                new TaskStatusCounts(1, 0, 0, 0, 0),
                0L));

        var overview = facade.overview(
                "knowledge_job",
                null,
                null,
                null,
                1,
                20);

        assertThat(overview.tasks().items()).singleElement()
                .extracting(OperationTask::type)
                .isEqualTo("KNOWLEDGE_JOB");
        verify(knowledgeContributor).query(any());
        verify(agentContributor, never()).query(any());
    }

    /**
     * 验证统一状态筛选会规范化并下推给任务贡献者。
     */
    @Test
    void normalizesAndPassesStateFilterToContributors() {
        when(agentContributor.query(any())).thenReturn(
                new OperationTaskContribution(
                        List.of(),
                        0L,
                        TaskStatusCounts.empty(),
                        0L));
        when(knowledgeContributor.query(any())).thenReturn(
                new OperationTaskContribution(
                        List.of(),
                        0L,
                        TaskStatusCounts.empty(),
                        0L));

        facade.overview(null, "running", null, null, 1, 20);

        ArgumentCaptor<OperationTaskQuery> queryCaptor =
                ArgumentCaptor.forClass(OperationTaskQuery.class);
        verify(agentContributor).query(queryCaptor.capture());
        assertThat(queryCaptor.getValue().state())
                .isEqualTo(OperationTaskState.RUNNING);
    }

    /**
     * 验证已完成任务重复取消返回幂等结果且不报错。
     */
    @Test
    void returnsIdempotentResultForTerminalTask() {
        OperationTask completed = task(
                "AGENT_RUN",
                11L,
                OperationTaskState.COMPLETED,
                "2026-08-21T08:00:00Z",
                false);
        when(agentContributor.cancel(
                        "AGENT_RUN",
                        11L,
                        7L,
                        "误触发的长任务"))
                .thenReturn(new CancelResult(CancelDecision.IDEMPOTENT, completed));

        var result = facade.cancel(
                "agent_run",
                11L,
                7L,
                "误触发的长任务");

        assertThat(result.idempotent()).isTrue();
        assertThat(result.task().state()).isEqualTo(OperationTaskState.COMPLETED);
    }

    /**
     * 验证未知类型和不可取消状态映射为稳定 Problem Details。
     */
    @Test
    void rejectsUnsupportedTypeAndInvalidStateWithStableProblems() {
        assertThatThrownBy(() -> facade.cancel(
                        "SOURCE_SYNC",
                        99L,
                        7L,
                        "停止任务"))
                .isInstanceOfSatisfying(HaozGptProblemException.class, problem -> {
                    assertThat(problem.status().value()).isEqualTo(400);
                    assertThat(problem.type())
                            .isEqualTo("operation-task-type-unsupported");
                });

        when(agentContributor.cancel(
                        "AGENT_RUN",
                        11L,
                        7L,
                        "停止任务"))
                .thenReturn(new CancelResult(CancelDecision.INVALID_STATE, task(
                        "AGENT_RUN",
                        11L,
                        OperationTaskState.RUNNING,
                        "2026-08-21T08:00:00Z",
                        false)));

        assertThatThrownBy(() -> facade.cancel(
                        "AGENT_RUN",
                        11L,
                        7L,
                        "停止任务"))
                .isInstanceOfSatisfying(HaozGptProblemException.class, problem -> {
                    assertThat(problem.status().value()).isEqualTo(409);
                    assertThat(problem.type())
                            .isEqualTo("operation-task-not-cancellable");
                });
    }

    /**
     * 创建一条聚合测试任务。
     *
     * @param type 任务类型
     * @param id 任务主键
     * @param state 统一状态
     * @param createdAt 创建时间
     * @param cancellable 是否允许取消
     * @return 聚合任务
     */
    private OperationTask task(
            String type,
            long id,
            OperationTaskState state,
            String createdAt,
            boolean cancellable) {
        OffsetDateTime time = OffsetDateTime.parse(createdAt);
        return new OperationTask(
                type,
                id,
                state,
                state.name(),
                "PROCESSING",
                2L,
                10L,
                null,
                null,
                time,
                time,
                null,
                time,
                state == OperationTaskState.FAILED ? "任务失败" : null,
                cancellable);
    }
}
