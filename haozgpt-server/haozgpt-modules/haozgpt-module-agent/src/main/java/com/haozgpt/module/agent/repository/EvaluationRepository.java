package com.haozgpt.module.agent.repository;

import com.haozgpt.module.system.api.OperationsTaskContributor.CancelDecision;
import com.haozgpt.module.system.api.OperationsTaskContributor.CancelResult;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTask;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskContribution;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskQuery;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskState;
import com.haozgpt.module.system.api.OperationsTaskContributor.TaskStatusCounts;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Repository
public class EvaluationRepository {

    private static final int MAX_ATTEMPTS = 3;
    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    /**
     * 创建评测仓储。
     *
     * @param jdbcClient JDBC 客户端
     * @param objectMapper JSON 编解码器
     */
    public EvaluationRepository(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 创建评测数据集。
     *
     * @param name 数据集名称
     * @param description 数据集说明
     * @param status 数据集状态
     * @param creatorId 创建管理员主键
     * @return 新数据集
     */
    public DatasetRecord createDataset(
            String name,
            String description,
            String status,
            long creatorId) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_evaluation_dataset (
                            name, description, status, created_by_user_id
                        )
                        VALUES (:name, :description, :status, :creatorId)
                        RETURNING id, name, description, current_version,
                                  status, created_by_user_id,
                                  created_at, updated_at
                        """)
                .param("name", name)
                .param("description", description, Types.VARCHAR)
                .param("status", status)
                .param("creatorId", creatorId)
                .query(this::mapDataset)
                .single();
    }

    /**
     * 按主键查询评测数据集。
     *
     * @param datasetId 数据集主键
     * @return 数据集
     */
    public Optional<DatasetRecord> findDataset(long datasetId) {
        return jdbcClient.sql(
                        """
                        SELECT id, name, description, current_version,
                               status, created_by_user_id,
                               created_at, updated_at
                        FROM agent_evaluation_dataset
                        WHERE id = :datasetId
                        """)
                .param("datasetId", datasetId)
                .query(this::mapDataset)
                .optional();
    }

    /**
     * 查询全部评测数据集。
     *
     * @return 数据集列表
     */
    public List<DatasetRecord> findDatasets() {
        return jdbcClient.sql(
                        """
                        SELECT id, name, description, current_version,
                               status, created_by_user_id,
                               created_at, updated_at
                        FROM agent_evaluation_dataset
                        ORDER BY updated_at DESC, id DESC
                        """)
                .query(this::mapDataset)
                .list();
    }

    /**
     * 原子新增样本并递增数据集版本。
     *
     * @param datasetId 数据集主键
     * @param question 评测问题
     * @param expectedAnswer 期望答案
     * @param knowledgeScope 知识范围
     * @param tags 标签
     * @param sourceFeedbackId 可选来源反馈
     * @return 新样本
     */
    public SampleRecord addSample(
            long datasetId,
            String question,
            String expectedAnswer,
            JsonNode knowledgeScope,
            JsonNode tags,
            Long sourceFeedbackId) {
        return jdbcClient.sql(
                        """
                        WITH locked AS (
                            SELECT id
                            FROM agent_evaluation_dataset
                            WHERE id = :datasetId
                              AND status <> 'ARCHIVED'
                            FOR UPDATE
                        ),
                        inserted AS (
                            INSERT INTO agent_evaluation_sample (
                                dataset_id, question, expected_answer,
                                knowledge_scope, tags, source_feedback_id
                            )
                            SELECT
                                locked.id, :question, :expectedAnswer,
                                CAST(:knowledgeScope AS JSONB),
                                CAST(:tags AS JSONB), :sourceFeedbackId
                            FROM locked
                            RETURNING *
                        )
                        UPDATE agent_evaluation_dataset dataset
                        SET current_version = dataset.current_version + 1,
                            updated_at = CURRENT_TIMESTAMP
                        FROM inserted
                        WHERE dataset.id = inserted.dataset_id
                        RETURNING inserted.id, inserted.dataset_id,
                                  inserted.question, inserted.expected_answer,
                                  inserted.knowledge_scope::text,
                                  inserted.tags::text,
                                  inserted.source_feedback_id,
                                  inserted.enabled,
                                  inserted.created_at, inserted.updated_at
                        """)
                .param("datasetId", datasetId)
                .param("question", question)
                .param("expectedAnswer", expectedAnswer, Types.VARCHAR)
                .param("knowledgeScope", json(knowledgeScope))
                .param("tags", json(tags))
                .param("sourceFeedbackId", sourceFeedbackId, Types.BIGINT)
                .query(this::mapSample)
                .optional()
                .orElseThrow(() -> new IllegalArgumentException(
                        "评测数据集不存在或已归档"));
    }

    /**
     * 原子修改样本并递增数据集版本。
     *
     * @param datasetId 数据集主键
     * @param sampleId 样本主键
     * @param question 评测问题
     * @param expectedAnswer 期望答案
     * @param knowledgeScope 知识范围
     * @param tags 标签
     * @param enabled 是否启用
     * @return 更新后的样本
     */
    public Optional<SampleRecord> updateSample(
            long datasetId,
            long sampleId,
            String question,
            String expectedAnswer,
            JsonNode knowledgeScope,
            JsonNode tags,
            boolean enabled) {
        return jdbcClient.sql(
                        """
                        WITH locked AS (
                            SELECT id
                            FROM agent_evaluation_dataset
                            WHERE id = :datasetId
                              AND status <> 'ARCHIVED'
                            FOR UPDATE
                        ),
                        updated AS (
                            UPDATE agent_evaluation_sample sample
                            SET question = :question,
                                expected_answer = :expectedAnswer,
                                knowledge_scope =
                                    CAST(:knowledgeScope AS JSONB),
                                tags = CAST(:tags AS JSONB),
                                enabled = :enabled,
                                updated_at = CURRENT_TIMESTAMP
                            FROM locked
                            WHERE sample.id = :sampleId
                              AND sample.dataset_id = locked.id
                            RETURNING sample.*
                        )
                        UPDATE agent_evaluation_dataset dataset
                        SET current_version = dataset.current_version + 1,
                            updated_at = CURRENT_TIMESTAMP
                        FROM updated
                        WHERE dataset.id = updated.dataset_id
                        RETURNING updated.id, updated.dataset_id,
                                  updated.question, updated.expected_answer,
                                  updated.knowledge_scope::text,
                                  updated.tags::text,
                                  updated.source_feedback_id,
                                  updated.enabled,
                                  updated.created_at, updated.updated_at
                        """)
                .param("datasetId", datasetId)
                .param("sampleId", sampleId)
                .param("question", question)
                .param("expectedAnswer", expectedAnswer, Types.VARCHAR)
                .param("knowledgeScope", json(knowledgeScope))
                .param("tags", json(tags))
                .param("enabled", enabled)
                .query(this::mapSample)
                .optional();
    }

    /**
     * 原子删除样本并递增数据集版本。
     *
     * @param datasetId 数据集主键
     * @param sampleId 样本主键
     * @return 是否删除成功
     */
    public boolean deleteSample(long datasetId, long sampleId) {
        return jdbcClient.sql(
                        """
                        WITH locked AS (
                            SELECT id
                            FROM agent_evaluation_dataset
                            WHERE id = :datasetId
                              AND status <> 'ARCHIVED'
                            FOR UPDATE
                        ),
                        deleted AS (
                            DELETE FROM agent_evaluation_sample sample
                            USING locked
                            WHERE sample.id = :sampleId
                              AND sample.dataset_id = locked.id
                            RETURNING sample.dataset_id
                        )
                        UPDATE agent_evaluation_dataset dataset
                        SET current_version = dataset.current_version + 1,
                            updated_at = CURRENT_TIMESTAMP
                        FROM deleted
                        WHERE dataset.id = deleted.dataset_id
                        RETURNING dataset.id
                        """)
                .param("datasetId", datasetId)
                .param("sampleId", sampleId)
                .query(Long.class)
                .optional()
                .isPresent();
    }

    /**
     * 查询数据集当前样本。
     *
     * @param datasetId 数据集主键
     * @return 样本列表
     */
    public List<SampleRecord> findSamples(long datasetId) {
        return jdbcClient.sql(
                        """
                        SELECT id, dataset_id, question, expected_answer,
                               knowledge_scope::text, tags::text,
                               source_feedback_id, enabled,
                               created_at, updated_at
                        FROM agent_evaluation_sample
                        WHERE dataset_id = :datasetId
                        ORDER BY id
                        """)
                .param("datasetId", datasetId)
                .query(this::mapSample)
                .list();
    }

    /**
     * 固定数据集版本并为启用样本创建结果快照。
     *
     * @param datasetId 数据集主键
     * @param agentId Agent 主键
     * @param publicationId 发布记录主键
     * @param evaluationType 评测方式
     * @param evaluatorModelConfigId 可选评测模型
     * @param evaluationConfig 评测配置
     * @param creatorId 发起管理员主键
     * @return 新评测运行
     */
    @Transactional
    public EvaluationRunRecord createRun(
            long datasetId,
            long agentId,
            long publicationId,
            String evaluationType,
            Long evaluatorModelConfigId,
            JsonNode evaluationConfig,
            long creatorId) {
        DatasetRecord dataset = jdbcClient.sql(
                        """
                        SELECT id, name, description, current_version,
                               status, created_by_user_id,
                               created_at, updated_at
                        FROM agent_evaluation_dataset
                        WHERE id = :datasetId
                          AND status <> 'ARCHIVED'
                        FOR UPDATE
                        """)
                .param("datasetId", datasetId)
                .query(this::mapDataset)
                .optional()
                .orElseThrow(() -> new IllegalArgumentException(
                        "评测数据集不存在或已归档"));
        List<SampleRecord> samples = jdbcClient.sql(
                        """
                        SELECT id, dataset_id, question, expected_answer,
                               knowledge_scope::text, tags::text,
                               source_feedback_id, enabled,
                               created_at, updated_at
                        FROM agent_evaluation_sample
                        WHERE dataset_id = :datasetId
                          AND enabled = TRUE
                        ORDER BY id
                        """)
                .param("datasetId", datasetId)
                .query(this::mapSample)
                .list();
        if (samples.isEmpty()) {
            throw new IllegalArgumentException("评测数据集没有启用样本");
        }
        long runId = jdbcClient.sql(
                        """
                        INSERT INTO agent_evaluation_run (
                            dataset_id, dataset_version, agent_id,
                            publication_id, evaluation_type,
                            evaluator_model_config_id, evaluation_config,
                            status, total_count, created_by_user_id,
                            started_at
                        )
                        VALUES (
                            :datasetId, :datasetVersion, :agentId,
                            :publicationId, :evaluationType,
                            :evaluatorModelConfigId,
                            CAST(:evaluationConfig AS JSONB),
                            :status, :totalCount, :creatorId,
                            CASE WHEN :status = 'RUNNING'
                                 THEN CURRENT_TIMESTAMP ELSE NULL END
                        )
                        RETURNING id
                        """)
                .param("datasetId", datasetId)
                .param("datasetVersion", dataset.currentVersion())
                .param("agentId", agentId)
                .param("publicationId", publicationId)
                .param("evaluationType", evaluationType)
                .param(
                        "evaluatorModelConfigId",
                        evaluatorModelConfigId,
                        Types.BIGINT)
                .param("evaluationConfig", json(evaluationConfig))
                .param(
                        "status",
                        "HUMAN".equals(evaluationType)
                                ? "RUNNING"
                                : "PENDING")
                .param("totalCount", samples.size())
                .param("creatorId", creatorId)
                .query(Long.class)
                .single();
        EvaluationRunRecord run = findRun(runId).orElseThrow();
        for (SampleRecord sample : samples) {
            jdbcClient.sql(
                            """
                            INSERT INTO agent_evaluation_result (
                                evaluation_run_id, sample_id, sample_snapshot
                            )
                            VALUES (
                                :runId, :sampleId,
                                CAST(:sampleSnapshot AS JSONB)
                            )
                            """)
                    .param("runId", run.id())
                    .param("sampleId", sample.id())
                    .param("sampleSnapshot", sampleSnapshot(sample))
                    .update();
        }
        return run;
    }

    /**
     * 按主键查询评测运行。
     *
     * @param runId 评测运行主键
     * @return 评测运行
     */
    public Optional<EvaluationRunRecord> findRun(long runId) {
        return jdbcClient.sql(
                        """
                        SELECT run.id, run.dataset_id, run.dataset_version,
                               run.agent_id, run.publication_id,
                               publication.version_no AS publication_version,
                               run.evaluation_type,
                               run.evaluator_model_config_id,
                               run.evaluation_config::text,
                               run.status, run.total_count,
                               run.completed_count, run.failed_count,
                               run.aggregate_score, run.attempt_count,
                               run.cancel_requested_at,
                               run.created_by_user_id,
                               run.started_at, run.completed_at,
                               run.error_summary,
                               run.created_at, run.updated_at
                        FROM agent_evaluation_run run
                        JOIN agent_publication publication
                          ON publication.id = run.publication_id
                        WHERE run.id = :runId
                        """)
                .param("runId", runId)
                .query(this::mapRun)
                .optional();
    }

    /**
     * 查询评测运行的逐样本结果。
     *
     * @param runId 评测运行主键
     * @return 结果列表
     */
    public List<EvaluationResultRecord> findResults(long runId) {
        return jdbcClient.sql(
                        """
                        SELECT id, evaluation_run_id, sample_id,
                               sample_snapshot::text, status,
                               answer_text, agent_run_id,
                               rule_score, llm_score, human_score,
                               final_score, evaluation_evidence::text,
                               reviewed_by_user_id, reviewed_at,
                               error_summary, created_at, updated_at
                        FROM agent_evaluation_result
                        WHERE evaluation_run_id = :runId
                        ORDER BY id
                        """)
                .param("runId", runId)
                .query(this::mapResult)
                .list();
    }

    /**
     * 查询当前租约尚未处理的结果。
     *
     * @param lease 评测租约
     * @return 待处理结果
     */
    public List<EvaluationResultRecord> findPendingResults(
            EvaluationLease lease) {
        return jdbcClient.sql(
                        """
                        SELECT result.id, result.evaluation_run_id,
                               result.sample_id,
                               result.sample_snapshot::text, result.status,
                               result.answer_text, result.agent_run_id,
                               result.rule_score, result.llm_score,
                               result.human_score, result.final_score,
                               result.evaluation_evidence::text,
                               result.reviewed_by_user_id,
                               result.reviewed_at, result.error_summary,
                               result.created_at, result.updated_at
                        FROM agent_evaluation_result result
                        JOIN agent_evaluation_run run
                          ON run.id = result.evaluation_run_id
                        WHERE result.evaluation_run_id = :runId
                          AND result.status = 'PENDING'
                          AND run.status = 'RUNNING'
                          AND run.worker_id = :workerId
                          AND run.attempt_count = :attemptCount
                        ORDER BY result.id
                        """)
                .param("runId", lease.runId())
                .param("workerId", lease.workerId())
                .param("attemptCount", lease.attemptCount())
                .query(this::mapResult)
                .list();
    }

    /**
     * 领取一条待处理或租约过期的自动评测运行。
     *
     * @param workerId 工作线程标识
     * @param now 当前时间
     * @param leaseDuration 租约时长
     * @return 已领取租约
     */
    @Transactional
    public Optional<EvaluationLease> claimNext(
            String workerId,
            Instant now,
            Duration leaseDuration) {
        OffsetDateTime claimedAt = now.atOffset(ZoneOffset.UTC);
        expireExhausted(claimedAt);
        Optional<EvaluationLease> lease = jdbcClient.sql(
                        """
                        WITH candidate AS (
                            SELECT id
                            FROM agent_evaluation_run
                            WHERE evaluation_type <> 'HUMAN'
                              AND attempt_count < :maxAttempts
                              AND available_at <= :now
                              AND cancel_requested_at IS NULL
                              AND (
                                  status = 'PENDING'
                                  OR (
                                      status = 'RUNNING'
                                      AND lease_until < :now
                                  )
                              )
                            ORDER BY available_at, id
                            FOR UPDATE SKIP LOCKED
                            LIMIT 1
                        )
                        UPDATE agent_evaluation_run run
                        SET status = 'RUNNING',
                            attempt_count = run.attempt_count + 1,
                            claimed_at = :now,
                            lease_until = :leaseUntil,
                            worker_id = :workerId,
                            started_at = COALESCE(run.started_at, :now),
                            error_summary = NULL,
                            updated_at = :now
                        FROM candidate
                        WHERE run.id = candidate.id
                        RETURNING run.id, run.agent_id, run.publication_id,
                                  (
                                      SELECT version_no
                                      FROM agent_publication publication
                                      WHERE publication.id =
                                          run.publication_id
                                  ) AS publication_version,
                                  run.evaluation_type,
                                  run.evaluator_model_config_id,
                                  run.evaluation_config::text,
                                  run.attempt_count, run.worker_id,
                                  run.lease_until
                        """)
                .param("maxAttempts", MAX_ATTEMPTS)
                .param("now", claimedAt)
                .param("leaseUntil", claimedAt.plus(leaseDuration))
                .param("workerId", workerId)
                .query(this::mapLease)
                .optional();
        lease.ifPresent(this::resetInterruptedResults);
        return lease;
    }

    /**
     * 为当前评测租约续期。
     *
     * @param lease 当前租约
     * @param now 当前时间
     * @param leaseDuration 新租约时长
     * @return 是否仍持有租约
     */
    public boolean renewLease(
            EvaluationLease lease,
            Instant now,
            Duration leaseDuration) {
        OffsetDateTime heartbeatAt = now.atOffset(ZoneOffset.UTC);
        return jdbcClient.sql(
                        """
                        UPDATE agent_evaluation_run
                        SET lease_until = :leaseUntil,
                            updated_at = :now
                        WHERE id = :runId
                          AND status = 'RUNNING'
                          AND worker_id = :workerId
                          AND attempt_count = :attemptCount
                          AND lease_until >= :now
                        """)
                .param("leaseUntil", heartbeatAt.plus(leaseDuration))
                .param("now", heartbeatAt)
                .param("runId", lease.runId())
                .param("workerId", lease.workerId())
                .param("attemptCount", lease.attemptCount())
                .update() == 1;
    }

    /**
     * 记录单个样本对应的 Agent 运行。
     *
     * @param lease 当前租约
     * @param resultId 结果主键
     * @param agentRunId Agent 运行主键
     * @return 是否更新成功
     */
    public boolean attachAgentRun(
            EvaluationLease lease,
            long resultId,
            long agentRunId) {
        return updateOwnedResult(
                lease,
                resultId,
                """
                status = 'RUNNING',
                agent_run_id = :agentRunId,
                error_summary = NULL,
                updated_at = CURRENT_TIMESTAMP
                """,
                statement -> statement.param("agentRunId", agentRunId));
    }

    /**
     * 保存成功的自动评测结果。
     *
     * @param lease 当前租约
     * @param resultId 结果主键
     * @param answerText Agent 回答
     * @param agentRunId 可选 Agent 运行主键
     * @param ruleScore 规则分
     * @param llmScore LLM 分
     * @param evidence 脱敏证据
     * @return 是否更新成功
     */
    public boolean completeResult(
            EvaluationLease lease,
            long resultId,
            String answerText,
            Long agentRunId,
            BigDecimal ruleScore,
            BigDecimal llmScore,
            JsonNode evidence) {
        return updateOwnedResult(
                lease,
                resultId,
                """
                status = 'SUCCEEDED',
                answer_text = :answerText,
                agent_run_id = COALESCE(:agentRunId, agent_run_id),
                rule_score = :ruleScore,
                llm_score = :llmScore,
                final_score = COALESCE(:llmScore, :ruleScore),
                evaluation_evidence = CAST(:evidence AS JSONB),
                error_summary = NULL,
                updated_at = CURRENT_TIMESTAMP
                """,
                statement -> statement
                        .param("answerText", answerText, Types.VARCHAR)
                        .param("agentRunId", agentRunId, Types.BIGINT)
                        .param("ruleScore", ruleScore, Types.NUMERIC)
                        .param("llmScore", llmScore, Types.NUMERIC)
                        .param("evidence", json(evidence)));
    }

    /**
     * 保存单个样本失败，批次继续处理其他样本。
     *
     * @param lease 当前租约
     * @param resultId 结果主键
     * @param errorSummary 脱敏错误摘要
     * @return 是否更新成功
     */
    public boolean failResult(
            EvaluationLease lease,
            long resultId,
            String errorSummary) {
        return updateOwnedResult(
                lease,
                resultId,
                """
                status = CASE
                    WHEN :attemptCount < :maxAttempts
                        THEN 'PENDING'
                    ELSE 'FAILED'
                END,
                error_summary = :errorSummary,
                updated_at = CURRENT_TIMESTAMP
                """,
                statement -> statement
                        .param("attemptCount", lease.attemptCount())
                        .param("maxAttempts", MAX_ATTEMPTS)
                        .param("errorSummary", errorSummary));
    }

    /**
     * 使用当前结果状态汇总并完成批次。
     *
     * @param lease 当前租约
     * @return 是否完成成功
     */
    public boolean finishRun(EvaluationLease lease) {
        return jdbcClient.sql(
                        """
                        WITH metrics AS (
                            SELECT
                                COUNT(*) FILTER (
                                    WHERE status = 'SUCCEEDED'
                                )::INTEGER AS completed_count,
                                COUNT(*) FILTER (
                                    WHERE status = 'FAILED'
                                )::INTEGER AS failed_count,
                                AVG(final_score) FILTER (
                                    WHERE status = 'SUCCEEDED'
                                      AND final_score IS NOT NULL
                                ) AS aggregate_score,
                                COUNT(*) FILTER (
                                    WHERE status IN ('PENDING', 'RUNNING')
                                ) AS remaining_count
                            FROM agent_evaluation_result
                            WHERE evaluation_run_id = :runId
                        )
                        UPDATE agent_evaluation_run run
                        SET status = CASE
                                WHEN metrics.remaining_count = 0
                                    THEN 'SUCCEEDED'
                                ELSE 'PENDING'
                            END,
                            completed_count = metrics.completed_count,
                            failed_count = metrics.failed_count,
                            aggregate_score = metrics.aggregate_score,
                            claimed_at = NULL,
                            lease_until = NULL,
                            worker_id = NULL,
                            available_at = CASE
                                WHEN metrics.remaining_count = 0
                                    THEN run.available_at
                                ELSE CURRENT_TIMESTAMP
                            END,
                            completed_at = CASE
                                WHEN metrics.remaining_count = 0
                                    THEN CURRENT_TIMESTAMP
                                ELSE NULL
                            END,
                            error_summary = CASE
                                WHEN metrics.remaining_count = 0
                                    THEN NULL
                                ELSE '评测样本失败，等待重试'
                            END,
                            updated_at = CURRENT_TIMESTAMP
                        FROM metrics
                        WHERE run.id = :runId
                          AND run.status = 'RUNNING'
                          AND run.worker_id = :workerId
                          AND run.attempt_count = :attemptCount
                          AND (
                              metrics.remaining_count = 0
                              OR run.attempt_count < :maxAttempts
                          )
                        """)
                .param("runId", lease.runId())
                .param("workerId", lease.workerId())
                .param("attemptCount", lease.attemptCount())
                .param("maxAttempts", MAX_ATTEMPTS)
                .update() == 1;
    }

    /**
     * 请求取消评测并取消尚未完成的结果。
     *
     * @param runId 评测运行主键
     * @param administratorId 取消管理员主键
     * @return 是否接受取消
     */
    @Transactional
    public boolean requestCancellation(
            long runId,
            long administratorId) {
        int updated = jdbcClient.sql(
                        """
                        UPDATE agent_evaluation_run
                        SET status = 'CANCELLED',
                            cancel_requested_at = COALESCE(
                                cancel_requested_at,
                                CURRENT_TIMESTAMP
                            ),
                            cancelled_by_user_id = :administratorId,
                            claimed_at = NULL,
                            lease_until = NULL,
                            worker_id = NULL,
                            completed_at = COALESCE(
                                completed_at,
                                CURRENT_TIMESTAMP
                            ),
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :runId
                          AND status IN ('PENDING', 'RUNNING')
                        """)
                .param("runId", runId)
                .param("administratorId", administratorId)
                .update();
        if (updated == 0) {
            return findRun(runId)
                    .map(run -> "CANCELLED".equals(run.status()))
                    .orElse(false);
        }
        jdbcClient.sql(
                        """
                        UPDATE agent_evaluation_result
                        SET status = 'CANCELLED',
                            updated_at = CURRENT_TIMESTAMP
                        WHERE evaluation_run_id = :runId
                          AND status IN ('PENDING', 'RUNNING')
                        """)
                .param("runId", runId)
                .update();
        return true;
    }

    /**
     * 查询评测当前关联的未完成 Agent 运行。
     *
     * @param runId 评测运行主键
     * @return Agent 运行主键
     */
    public List<Long> findActiveAgentRunIds(long runId) {
        return jdbcClient.sql(
                        """
                        SELECT DISTINCT result.agent_run_id
                        FROM agent_evaluation_result result
                        JOIN agent_run run
                          ON run.id = result.agent_run_id
                         AND run.status = 'RUNNING'
                        WHERE result.evaluation_run_id = :runId
                        """)
                .param("runId", runId)
                .query(Long.class)
                .list();
    }

    /**
     * 查询评测运行对全局任务总览的贡献。
     *
     * @param query 统一任务查询
     * @return 评测运行贡献
     */
    public OperationTaskContribution findOperationTasks(
            OperationTaskQuery query) {
        List<OperationTask> items = jdbcClient.sql(
                        """
                        SELECT id, agent_id, status, total_count,
                               completed_count, failed_count,
                               cancel_requested_at, started_at,
                               completed_at, created_at, updated_at,
                               error_summary
                        FROM agent_evaluation_run
                        WHERE (
                            CAST(:from AS TIMESTAMPTZ) IS NULL
                            OR created_at >= :from
                        )
                          AND (
                            CAST(:to AS TIMESTAMPTZ) IS NULL
                            OR created_at < :to
                          )
                          AND (
                            CAST(:status AS VARCHAR) IS NULL
                            OR status = :status
                          )
                        ORDER BY created_at DESC, id DESC
                        LIMIT :limit
                        """)
                .param(
                        "from",
                        query.from(),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param(
                        "to",
                        query.to(),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param(
                        "status",
                        query.sourceStatus(),
                        java.sql.Types.VARCHAR)
                .param("limit", query.limit())
                .query((resultSet, rowNumber) ->
                        mapOperationTask(resultSet))
                .list();
        long[] counts = jdbcClient.sql(
                        """
                        SELECT COUNT(*) AS total,
                               COUNT(*) FILTER (
                                   WHERE status = 'PENDING'
                               ) AS queued,
                               COUNT(*) FILTER (
                                   WHERE status = 'RUNNING'
                               ) AS running,
                               COUNT(*) FILTER (
                                   WHERE status = 'FAILED'
                               ) AS failed,
                               COUNT(*) FILTER (
                                   WHERE status = 'CANCELLED'
                               ) AS cancelled,
                               COUNT(*) FILTER (
                                   WHERE status = 'SUCCEEDED'
                               ) AS completed
                        FROM agent_evaluation_run
                        WHERE (
                            CAST(:from AS TIMESTAMPTZ) IS NULL
                            OR created_at >= :from
                        )
                          AND (
                            CAST(:to AS TIMESTAMPTZ) IS NULL
                            OR created_at < :to
                          )
                          AND (
                            CAST(:status AS VARCHAR) IS NULL
                            OR status = :status
                          )
                        """)
                .param(
                        "from",
                        query.from(),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param(
                        "to",
                        query.to(),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param(
                        "status",
                        query.sourceStatus(),
                        java.sql.Types.VARCHAR)
                .query((resultSet, rowNumber) -> new long[]{
                        resultSet.getLong("total"),
                        resultSet.getLong("queued"),
                        resultSet.getLong("running"),
                        resultSet.getLong("failed"),
                        resultSet.getLong("cancelled"),
                        resultSet.getLong("completed")})
                .single();
        return new OperationTaskContribution(
                items,
                counts[0],
                new TaskStatusCounts(
                        counts[1],
                        counts[2],
                        counts[3],
                        counts[4],
                        counts[5]),
                0L);
    }

    /**
     * 查询一条评测运行的统一任务详情。
     *
     * @param runId 评测运行主键
     * @return 统一任务详情
     */
    public Optional<OperationTask> findOperationTask(long runId) {
        return jdbcClient.sql(
                        """
                        SELECT id, agent_id, status, total_count,
                               completed_count, failed_count,
                               cancel_requested_at, started_at,
                               completed_at, created_at, updated_at,
                               error_summary
                        FROM agent_evaluation_run
                        WHERE id = :runId
                        """)
                .param("runId", runId)
                .query((resultSet, rowNumber) ->
                        mapOperationTask(resultSet))
                .optional();
    }

    /**
     * 幂等取消一条评测运行。
     *
     * @param runId 评测运行主键
     * @param administratorId 管理员主键
     * @return 稳定取消结果
     */
    @Transactional
    public CancelResult cancelOperationTask(
            long runId,
            long administratorId) {
        Optional<OperationTask> existing = findOperationTask(runId);
        if (existing.isEmpty()) {
            return new CancelResult(CancelDecision.NOT_FOUND, null);
        }
        OperationTask task = existing.orElseThrow();
        if (task.state() == OperationTaskState.COMPLETED
                || task.state() == OperationTaskState.FAILED
                || task.state() == OperationTaskState.CANCELLED) {
            return new CancelResult(CancelDecision.IDEMPOTENT, task);
        }
        boolean accepted = requestCancellation(runId, administratorId);
        OperationTask refreshed = findOperationTask(runId).orElse(task);
        if (accepted) {
            return new CancelResult(CancelDecision.ACCEPTED, refreshed);
        }
        return refreshed.state() == OperationTaskState.COMPLETED
                || refreshed.state() == OperationTaskState.FAILED
                || refreshed.state() == OperationTaskState.CANCELLED
                ? new CancelResult(CancelDecision.IDEMPOTENT, refreshed)
                : new CancelResult(CancelDecision.INVALID_STATE, refreshed);
    }

    /**
     * 保存人工评分并在全部结果完成后汇总批次。
     *
     * @param resultId 结果主键
     * @param administratorId 评分管理员主键
     * @param humanScore 人工分
     * @return 更新后的结果
     */
    @Transactional
    public Optional<EvaluationResultRecord> scoreHuman(
            long resultId,
            long administratorId,
            BigDecimal humanScore) {
        Optional<EvaluationResultRecord> updated = jdbcClient.sql(
                        """
                        UPDATE agent_evaluation_result result
                        SET status = 'SUCCEEDED',
                            human_score = :humanScore,
                            final_score = :humanScore,
                            reviewed_by_user_id = :administratorId,
                            reviewed_at = CURRENT_TIMESTAMP,
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        FROM agent_evaluation_run run
                        WHERE result.id = :resultId
                          AND run.id = result.evaluation_run_id
                          AND result.status <> 'CANCELLED'
                          AND run.status IN ('RUNNING', 'SUCCEEDED')
                        RETURNING result.id,
                                  result.evaluation_run_id,
                                  result.sample_id,
                                  result.sample_snapshot::text,
                                  result.status,
                                  result.answer_text,
                                  result.agent_run_id,
                                  result.rule_score,
                                  result.llm_score,
                                  result.human_score,
                                  result.final_score,
                                  result.evaluation_evidence::text,
                                  result.reviewed_by_user_id,
                                  result.reviewed_at,
                                  result.error_summary,
                                  result.created_at,
                                  result.updated_at
                        """)
                .param("humanScore", humanScore)
                .param("administratorId", administratorId)
                .param("resultId", resultId)
                .query(this::mapResult)
                .optional();
        updated.ifPresent(result -> refreshHumanRun(result.evaluationRunId()));
        return updated;
    }

    /**
     * 按来源反馈读取可转换为样本的问题。
     *
     * @param feedbackId 反馈主键
     * @return 反馈样本来源
     */
    public Optional<FeedbackSampleSource> findFeedbackSampleSource(
            long feedbackId) {
        return jdbcClient.sql(
                        """
                        SELECT feedback.id AS feedback_id,
                               feedback.agent_id,
                               feedback.content AS feedback_content,
                               assistant.content AS answer_text,
                               (
                                   SELECT user_message.content
                                   FROM agent_message user_message
                                   WHERE user_message.conversation_id =
                                       feedback.conversation_id
                                     AND user_message.role = 'USER'
                                     AND user_message.id <
                                         feedback.message_id
                                   ORDER BY user_message.id DESC
                                   LIMIT 1
                               ) AS question
                        FROM agent_message_feedback feedback
                        JOIN agent_message assistant
                          ON assistant.id = feedback.message_id
                        WHERE feedback.id = :feedbackId
                        """)
                .param("feedbackId", feedbackId)
                .query((resultSet, rowNumber) -> new FeedbackSampleSource(
                        resultSet.getLong("feedback_id"),
                        resultSet.getLong("agent_id"),
                        resultSet.getString("question"),
                        resultSet.getString("answer_text"),
                        resultSet.getString("feedback_content")))
                .optional();
    }

    /**
     * 将耗尽尝试次数的过期运行转为失败。
     *
     * @param now 当前时间
     */
    private void expireExhausted(OffsetDateTime now) {
        jdbcClient.sql(
                        """
                        UPDATE agent_run agent
                        SET status = 'CANCELLED',
                            failed_node_id = NULL,
                            final_output = NULL,
                            error_type = 'evaluation-attempts-exhausted',
                            error_summary =
                                '评测任务耗尽尝试次数，运行已取消',
                            completed_at = :now,
                            duration_ms = GREATEST(
                                0,
                                (
                                    EXTRACT(
                                        EPOCH FROM (
                                            :now - agent.started_at
                                        )
                                    ) * 1000
                                )::BIGINT
                            )
                        FROM agent_evaluation_result result
                        JOIN agent_evaluation_run evaluation
                          ON evaluation.id = result.evaluation_run_id
                        WHERE result.agent_run_id = agent.id
                          AND result.status = 'RUNNING'
                          AND agent.status = 'RUNNING'
                          AND evaluation.status = 'RUNNING'
                          AND evaluation.attempt_count >= :maxAttempts
                          AND evaluation.lease_until < :now
                        """)
                .param("maxAttempts", MAX_ATTEMPTS)
                .param("now", now)
                .update();
        jdbcClient.sql(
                        """
                        UPDATE agent_evaluation_result result
                        SET status = 'FAILED',
                            agent_run_id = NULL,
                            error_summary = COALESCE(
                                result.error_summary,
                                '评测任务超过最大尝试次数'
                            ),
                            updated_at = :now
                        WHERE result.status IN ('PENDING', 'RUNNING')
                          AND EXISTS (
                              SELECT 1
                              FROM agent_evaluation_run run
                              WHERE run.id = result.evaluation_run_id
                                AND run.status = 'RUNNING'
                                AND run.attempt_count >= :maxAttempts
                                AND run.lease_until < :now
                          )
                        """)
                .param("maxAttempts", MAX_ATTEMPTS)
                .param("now", now)
                .update();
        jdbcClient.sql(
                        """
                        UPDATE agent_evaluation_run
                        SET status = 'FAILED',
                            claimed_at = NULL,
                            lease_until = NULL,
                            worker_id = NULL,
                            error_summary = '评测任务超过最大尝试次数',
                            completed_at = :now,
                            updated_at = :now
                        WHERE status = 'RUNNING'
                          AND attempt_count >= :maxAttempts
                          AND lease_until < :now
                        """)
                .param("maxAttempts", MAX_ATTEMPTS)
                .param("now", now)
                .update();
    }

    /**
     * 将评测运行查询行转换为统一任务详情。
     *
     * @param resultSet 查询结果
     * @return 统一任务详情
     * @throws SQLException 字段读取失败
     */
    private OperationTask mapOperationTask(ResultSet resultSet)
            throws SQLException {
        String status = resultSet.getString("status");
        OperationTaskState state = switch (status) {
            case "PENDING" -> OperationTaskState.QUEUED;
            case "RUNNING" -> OperationTaskState.RUNNING;
            case "FAILED" -> OperationTaskState.FAILED;
            case "CANCELLED" -> OperationTaskState.CANCELLED;
            default -> OperationTaskState.COMPLETED;
        };
        long progress = resultSet.getLong("completed_count")
                + resultSet.getLong("failed_count");
        return new OperationTask(
                "EVALUATION_RUN",
                resultSet.getLong("id"),
                state,
                status,
                "RUNNING".equals(status) ? "EVALUATING" : "COMPLETED",
                progress,
                resultSet.getLong("total_count"),
                "AGENT",
                Long.toString(resultSet.getLong("agent_id")),
                resultSet.getObject("created_at", OffsetDateTime.class),
                resultSet.getObject("started_at", OffsetDateTime.class),
                resultSet.getObject("completed_at", OffsetDateTime.class),
                resultSet.getObject("updated_at", OffsetDateTime.class),
                resultSet.getString("error_summary"),
                ("PENDING".equals(status) || "RUNNING".equals(status))
                        && resultSet.getObject(
                                "cancel_requested_at",
                                OffsetDateTime.class) == null);
    }

    /**
     * 将上一个过期租约遗留的执行中结果重新排队。
     *
     * @param lease 新领取的评测租约
     */
    private void resetInterruptedResults(EvaluationLease lease) {
        if (lease.attemptCount() <= 1) {
            return;
        }
        jdbcClient.sql(
                        """
                        UPDATE agent_run run
                        SET status = 'CANCELLED',
                            failed_node_id = NULL,
                            final_output = NULL,
                            error_type = 'evaluation-lease-expired',
                            error_summary = '评测租约过期，运行已取消',
                            completed_at = CURRENT_TIMESTAMP,
                            duration_ms = GREATEST(
                                0,
                                (
                                    EXTRACT(
                                        EPOCH FROM (
                                            CURRENT_TIMESTAMP - run.started_at
                                        )
                                    ) * 1000
                                )::BIGINT
                            )
                        FROM agent_evaluation_result result
                        WHERE result.evaluation_run_id = :runId
                          AND result.status = 'RUNNING'
                          AND result.agent_run_id = run.id
                          AND run.status = 'RUNNING'
                        """)
                .param("runId", lease.runId())
                .update();
        jdbcClient.sql(
                        """
                        UPDATE agent_evaluation_result
                        SET status = 'PENDING',
                            agent_run_id = NULL,
                            error_summary = NULL,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE evaluation_run_id = :runId
                          AND status = 'RUNNING'
                        """)
                .param("runId", lease.runId())
                .update();
    }

    /**
     * 更新当前租约拥有的一条结果。
     *
     * @param lease 当前租约
     * @param resultId 结果主键
     * @param assignments 更新字段
     * @param binder 附加参数绑定器
     * @return 是否更新成功
     */
    private boolean updateOwnedResult(
            EvaluationLease lease,
            long resultId,
            String assignments,
            StatementBinder binder) {
        JdbcClient.StatementSpec statement = jdbcClient.sql(
                        """
                        UPDATE agent_evaluation_result result
                        SET
                        """
                                + assignments
                                + """
                        FROM agent_evaluation_run run
                        WHERE result.id = :resultId
                          AND result.evaluation_run_id = run.id
                          AND run.id = :runId
                          AND run.status = 'RUNNING'
                          AND run.worker_id = :workerId
                          AND run.attempt_count = :attemptCount
                          AND run.lease_until >= CURRENT_TIMESTAMP
                          AND result.status IN ('PENDING', 'RUNNING')
                        """)
                .param("resultId", resultId)
                .param("runId", lease.runId())
                .param("workerId", lease.workerId())
                .param("attemptCount", lease.attemptCount());
        return binder.bind(statement).update() == 1;
    }

    /**
     * 汇总人工评测运行。
     *
     * @param runId 评测运行主键
     */
    private void refreshHumanRun(long runId) {
        jdbcClient.sql(
                        """
                        WITH metrics AS (
                            SELECT
                                COUNT(*) FILTER (
                                    WHERE status = 'SUCCEEDED'
                                )::INTEGER AS completed_count,
                                COUNT(*) FILTER (
                                    WHERE status = 'FAILED'
                                )::INTEGER AS failed_count,
                                AVG(final_score) FILTER (
                                    WHERE final_score IS NOT NULL
                                ) AS aggregate_score,
                                COUNT(*) FILTER (
                                    WHERE status IN ('PENDING', 'RUNNING')
                                ) AS remaining_count
                            FROM agent_evaluation_result
                            WHERE evaluation_run_id = :runId
                        )
                        UPDATE agent_evaluation_run run
                        SET completed_count = metrics.completed_count,
                            failed_count = metrics.failed_count,
                            aggregate_score = metrics.aggregate_score,
                            status = CASE
                                WHEN metrics.remaining_count = 0
                                    THEN 'SUCCEEDED'
                                ELSE run.status
                            END,
                            completed_at = CASE
                                WHEN metrics.remaining_count = 0
                                    THEN CURRENT_TIMESTAMP
                                ELSE NULL
                            END,
                            updated_at = CURRENT_TIMESTAMP
                        FROM metrics
                        WHERE run.id = :runId
                          AND run.evaluation_type = 'HUMAN'
                          AND run.status = 'RUNNING'
                        """)
                .param("runId", runId)
                .update();
    }

    /**
     * 将数据集行转换为记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 数据集记录
     * @throws SQLException 字段读取失败
     */
    private DatasetRecord mapDataset(
            ResultSet resultSet,
            int rowNumber) throws SQLException {
        return new DatasetRecord(
                resultSet.getLong("id"),
                resultSet.getString("name"),
                resultSet.getString("description"),
                resultSet.getLong("current_version"),
                resultSet.getString("status"),
                resultSet.getLong("created_by_user_id"),
                resultSet.getObject("created_at", OffsetDateTime.class),
                resultSet.getObject("updated_at", OffsetDateTime.class));
    }

    /**
     * 将样本行转换为记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 样本记录
     * @throws SQLException 字段读取失败
     */
    private SampleRecord mapSample(
            ResultSet resultSet,
            int rowNumber) throws SQLException {
        return new SampleRecord(
                resultSet.getLong("id"),
                resultSet.getLong("dataset_id"),
                resultSet.getString("question"),
                resultSet.getString("expected_answer"),
                readJson(resultSet.getString("knowledge_scope")),
                readJson(resultSet.getString("tags")),
                resultSet.getObject("source_feedback_id", Long.class),
                resultSet.getBoolean("enabled"),
                resultSet.getObject("created_at", OffsetDateTime.class),
                resultSet.getObject("updated_at", OffsetDateTime.class));
    }

    /**
     * 将运行行转换为记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 运行记录
     * @throws SQLException 字段读取失败
     */
    private EvaluationRunRecord mapRun(
            ResultSet resultSet,
            int rowNumber) throws SQLException {
        return new EvaluationRunRecord(
                resultSet.getLong("id"),
                resultSet.getLong("dataset_id"),
                resultSet.getLong("dataset_version"),
                resultSet.getLong("agent_id"),
                resultSet.getLong("publication_id"),
                resultSet.getLong("publication_version"),
                resultSet.getString("evaluation_type"),
                resultSet.getObject(
                        "evaluator_model_config_id",
                        Long.class),
                readJson(resultSet.getString("evaluation_config")),
                resultSet.getString("status"),
                resultSet.getInt("total_count"),
                resultSet.getInt("completed_count"),
                resultSet.getInt("failed_count"),
                resultSet.getBigDecimal("aggregate_score"),
                resultSet.getInt("attempt_count"),
                resultSet.getObject(
                        "cancel_requested_at",
                        OffsetDateTime.class),
                resultSet.getLong("created_by_user_id"),
                resultSet.getObject("started_at", OffsetDateTime.class),
                resultSet.getObject("completed_at", OffsetDateTime.class),
                resultSet.getString("error_summary"),
                resultSet.getObject("created_at", OffsetDateTime.class),
                resultSet.getObject("updated_at", OffsetDateTime.class));
    }

    /**
     * 将结果行转换为记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 结果记录
     * @throws SQLException 字段读取失败
     */
    private EvaluationResultRecord mapResult(
            ResultSet resultSet,
            int rowNumber) throws SQLException {
        return new EvaluationResultRecord(
                resultSet.getLong("id"),
                resultSet.getLong("evaluation_run_id"),
                resultSet.getLong("sample_id"),
                readJson(resultSet.getString("sample_snapshot")),
                resultSet.getString("status"),
                resultSet.getString("answer_text"),
                resultSet.getObject("agent_run_id", Long.class),
                resultSet.getBigDecimal("rule_score"),
                resultSet.getBigDecimal("llm_score"),
                resultSet.getBigDecimal("human_score"),
                resultSet.getBigDecimal("final_score"),
                readJson(resultSet.getString("evaluation_evidence")),
                resultSet.getObject(
                        "reviewed_by_user_id",
                        Long.class),
                resultSet.getObject("reviewed_at", OffsetDateTime.class),
                resultSet.getString("error_summary"),
                resultSet.getObject("created_at", OffsetDateTime.class),
                resultSet.getObject("updated_at", OffsetDateTime.class));
    }

    /**
     * 将领取行转换为租约。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 评测租约
     * @throws SQLException 字段读取失败
     */
    private EvaluationLease mapLease(
            ResultSet resultSet,
            int rowNumber) throws SQLException {
        return new EvaluationLease(
                resultSet.getLong("id"),
                resultSet.getLong("agent_id"),
                resultSet.getLong("publication_id"),
                resultSet.getLong("publication_version"),
                resultSet.getString("evaluation_type"),
                resultSet.getObject(
                        "evaluator_model_config_id",
                        Long.class),
                readJson(resultSet.getString("evaluation_config")),
                resultSet.getInt("attempt_count"),
                resultSet.getString("worker_id"),
                resultSet.getObject("lease_until", OffsetDateTime.class));
    }

    /**
     * 创建不可变样本快照 JSON。
     *
     * @param sample 当前样本
     * @return JSON 文本
     */
    private String sampleSnapshot(SampleRecord sample) {
        var snapshot = objectMapper.createObjectNode();
        snapshot.put("question", sample.question());
        if (sample.expectedAnswer() == null) {
            snapshot.putNull("expectedAnswer");
        } else {
            snapshot.put("expectedAnswer", sample.expectedAnswer());
        }
        snapshot.set("knowledgeScope", sample.knowledgeScope());
        snapshot.set("tags", sample.tags());
        return json(snapshot);
    }

    /**
     * 将 JSON 值序列化为数据库文本。
     *
     * @param value JSON 值
     * @return JSON 文本
     */
    private String json(JsonNode value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalArgumentException("评测 JSON 无法序列化", exception);
        }
    }

    /**
     * 读取数据库 JSON。
     *
     * @param value JSON 文本
     * @return JSON 值
     */
    private JsonNode readJson(String value) {
        try {
            return objectMapper.readTree(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("评测 JSON 无法读取", exception);
        }
    }

    @FunctionalInterface
    private interface StatementBinder {

        /**
         * 绑定更新语句的附加参数。
         *
         * @param statement 待绑定语句
         * @return 已绑定语句
         */
        JdbcClient.StatementSpec bind(JdbcClient.StatementSpec statement);
    }

    public record DatasetRecord(
            long id,
            String name,
            String description,
            long currentVersion,
            String status,
            long createdByUserId,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record SampleRecord(
            long id,
            long datasetId,
            String question,
            String expectedAnswer,
            JsonNode knowledgeScope,
            JsonNode tags,
            Long sourceFeedbackId,
            boolean enabled,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record EvaluationRunRecord(
            long id,
            long datasetId,
            long datasetVersion,
            long agentId,
            long publicationId,
            long publicationVersion,
            String evaluationType,
            Long evaluatorModelConfigId,
            JsonNode evaluationConfig,
            String status,
            int totalCount,
            int completedCount,
            int failedCount,
            BigDecimal aggregateScore,
            int attemptCount,
            OffsetDateTime cancelRequestedAt,
            long createdByUserId,
            OffsetDateTime startedAt,
            OffsetDateTime completedAt,
            String errorSummary,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record EvaluationResultRecord(
            long id,
            long evaluationRunId,
            long sampleId,
            JsonNode sampleSnapshot,
            String status,
            String answerText,
            Long agentRunId,
            BigDecimal ruleScore,
            BigDecimal llmScore,
            BigDecimal humanScore,
            BigDecimal finalScore,
            JsonNode evaluationEvidence,
            Long reviewedByUserId,
            OffsetDateTime reviewedAt,
            String errorSummary,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    public record EvaluationLease(
            long runId,
            long agentId,
            long publicationId,
            long publicationVersion,
            String evaluationType,
            Long evaluatorModelConfigId,
            JsonNode evaluationConfig,
            int attemptCount,
            String workerId,
            OffsetDateTime leaseUntil) {
    }

    public record FeedbackSampleSource(
            long feedbackId,
            long agentId,
            String question,
            String answerText,
            String feedbackContent) {
    }
}
