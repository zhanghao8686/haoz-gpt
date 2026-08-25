package com.haozgpt.module.agent.repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class QualityTaskRepository {

    private static final String TASK_COLUMNS = """
            id, title, agent_id, knowledge_base_id,
            source_type, source_id, root_cause,
            handling_suggestion, baseline_score, retest_score,
            retest_evaluation_result_id, assignee_user_id,
            priority, due_date, status, acceptance_record,
            created_by_user_id, completed_at, created_at, updated_at
            """;

    private final JdbcClient jdbcClient;

    /**
     * 创建质量任务仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public QualityTaskRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 查询反馈、评测结果或 Agent 运行对应的质量任务来源。
     *
     * @param sourceType 来源类型
     * @param sourceId 来源主键
     * @return 来源归属和可选基线分
     */
    public Optional<QualityTaskSource> findSource(
            String sourceType,
            long sourceId) {
        String sql = switch (sourceType) {
            case "FEEDBACK" -> """
                    SELECT
                        feedback.agent_id,
                        (
                            SELECT usage.knowledge_base_id
                            FROM agent_run_knowledge_usage usage
                            WHERE usage.run_id = assistant.run_id
                            ORDER BY
                                usage.used_in_answer DESC,
                                usage.hit_count DESC,
                                usage.citation_count DESC,
                                usage.id
                            LIMIT 1
                        ) AS knowledge_base_id,
                        NULL::NUMERIC AS baseline_score,
                        (
                            SELECT user_message.content
                            FROM agent_message user_message
                            WHERE user_message.conversation_id =
                                feedback.conversation_id
                              AND user_message.role = 'USER'
                              AND user_message.id < feedback.message_id
                            ORDER BY user_message.id DESC
                            LIMIT 1
                        ) AS question,
                        NULL::VARCHAR AS source_status
                    FROM agent_message_feedback feedback
                    JOIN agent_message assistant
                      ON assistant.id = feedback.message_id
                    WHERE feedback.id = :sourceId
                    """;
            case "EVALUATION_RESULT" -> """
                    SELECT run.agent_id,
                           NULL::BIGINT AS knowledge_base_id,
                           result.final_score AS baseline_score,
                           result.sample_snapshot->>'question' AS question,
                           result.status AS source_status
                    FROM agent_evaluation_result result
                    JOIN agent_evaluation_run run
                      ON run.id = result.evaluation_run_id
                    WHERE result.id = :sourceId
                    """;
            case "AGENT_RUN" -> """
                    SELECT agent_id, NULL::BIGINT AS knowledge_base_id,
                           NULL::NUMERIC AS baseline_score,
                           NULL::TEXT AS question,
                           status AS source_status
                    FROM agent_run
                    WHERE id = :sourceId
                    """;
            default -> null;
        };
        if (sql == null) {
            return Optional.empty();
        }
        return jdbcClient.sql(sql)
                .param("sourceId", sourceId)
                .query((resultSet, rowNumber) -> new QualityTaskSource(
                        resultSet.getLong("agent_id"),
                        resultSet.getObject(
                                "knowledge_base_id",
                                Long.class),
                        resultSet.getBigDecimal("baseline_score"),
                        resultSet.getString("question"),
                        resultSet.getString("source_status")))
                .optional();
    }

    /**
     * 创建质量优化任务。
     *
     * @param task 新任务内容
     * @return 新任务
     */
    public QualityTaskRecord createTask(QualityTaskCreate task) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_quality_task (
                            title, agent_id, knowledge_base_id,
                            source_type, source_id, root_cause,
                            handling_suggestion, baseline_score,
                            assignee_user_id, priority, due_date,
                            status, acceptance_record, created_by_user_id,
                            completed_at
                        )
                        VALUES (
                            :title, :agentId, :knowledgeBaseId,
                            :sourceType, :sourceId, :rootCause,
                            :handlingSuggestion, :baselineScore,
                            :assigneeUserId, :priority, :dueDate,
                            :status, :acceptanceRecord, :creatorId,
                            CASE WHEN :status = 'COMPLETED'
                                 THEN CURRENT_TIMESTAMP ELSE NULL END
                        )
                        RETURNING
                        """
                                + TASK_COLUMNS)
                .param("title", task.title())
                .param("agentId", task.agentId())
                .param(
                        "knowledgeBaseId",
                        task.knowledgeBaseId(),
                        Types.BIGINT)
                .param("sourceType", task.sourceType())
                .param("sourceId", task.sourceId(), Types.BIGINT)
                .param("rootCause", task.rootCause(), Types.VARCHAR)
                .param(
                        "handlingSuggestion",
                        task.handlingSuggestion(),
                        Types.VARCHAR)
                .param(
                        "baselineScore",
                        task.baselineScore(),
                        Types.NUMERIC)
                .param(
                        "assigneeUserId",
                        task.assigneeUserId(),
                        Types.BIGINT)
                .param("priority", task.priority())
                .param("dueDate", task.dueDate(), Types.DATE)
                .param("status", task.status())
                .param(
                        "acceptanceRecord",
                        task.acceptanceRecord(),
                        Types.VARCHAR)
                .param("creatorId", task.createdByUserId())
                .query(this::mapTask)
                .single();
    }

    /**
     * 更新质量任务的处理、复测和验收内容。
     *
     * @param taskId 质量任务主键
     * @param task 更新内容
     * @return 更新后的任务
     */
    public Optional<QualityTaskRecord> updateTask(
            long taskId,
            QualityTaskUpdate task) {
        return jdbcClient.sql(
                        """
                        UPDATE agent_quality_task
                        SET title = :title,
                            knowledge_base_id = :knowledgeBaseId,
                            root_cause = :rootCause,
                            handling_suggestion = :handlingSuggestion,
                            baseline_score = :baselineScore,
                            retest_score = :retestScore,
                            retest_evaluation_result_id =
                                :retestEvaluationResultId,
                            assignee_user_id = :assigneeUserId,
                            priority = :priority,
                            due_date = :dueDate,
                            status = :status,
                            acceptance_record = :acceptanceRecord,
                            completed_at = CASE
                                WHEN :status = 'COMPLETED'
                                    THEN COALESCE(
                                        completed_at,
                                        CURRENT_TIMESTAMP
                                    )
                                ELSE NULL
                            END,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE id = :taskId
                        RETURNING
                        """
                                + TASK_COLUMNS)
                .param("title", task.title())
                .param(
                        "knowledgeBaseId",
                        task.knowledgeBaseId(),
                        Types.BIGINT)
                .param("rootCause", task.rootCause(), Types.VARCHAR)
                .param(
                        "handlingSuggestion",
                        task.handlingSuggestion(),
                        Types.VARCHAR)
                .param(
                        "baselineScore",
                        task.baselineScore(),
                        Types.NUMERIC)
                .param(
                        "retestScore",
                        task.retestScore(),
                        Types.NUMERIC)
                .param(
                        "retestEvaluationResultId",
                        task.retestEvaluationResultId(),
                        Types.BIGINT)
                .param(
                        "assigneeUserId",
                        task.assigneeUserId(),
                        Types.BIGINT)
                .param("priority", task.priority())
                .param("dueDate", task.dueDate(), Types.DATE)
                .param("status", task.status())
                .param(
                        "acceptanceRecord",
                        task.acceptanceRecord(),
                        Types.VARCHAR)
                .param("taskId", taskId)
                .query(this::mapTask)
                .optional();
    }

    /**
     * 按主键查询质量任务。
     *
     * @param taskId 质量任务主键
     * @return 质量任务
     */
    public Optional<QualityTaskRecord> findById(long taskId) {
        return jdbcClient.sql(
                        """
                        SELECT
                        """
                                + TASK_COLUMNS
                                + """
                        FROM agent_quality_task
                        WHERE id = :taskId
                        """)
                .param("taskId", taskId)
                .query(this::mapTask)
                .optional();
    }

    /**
     * 按管理筛选条件分页查询质量任务。
     *
     * @param query 分页筛选条件
     * @return 质量任务分页
     */
    public QualityTaskPage findPage(QualityTaskPageQuery query) {
        String filters = """
                WHERE (CAST(:agentId AS BIGINT) IS NULL
                       OR agent_id = CAST(:agentId AS BIGINT))
                  AND (CAST(:status AS VARCHAR(20)) IS NULL
                       OR status = CAST(:status AS VARCHAR(20)))
                  AND (CAST(:priority AS VARCHAR(16)) IS NULL
                       OR priority = CAST(:priority AS VARCHAR(16)))
                  AND (CAST(:assigneeUserId AS BIGINT) IS NULL
                       OR assignee_user_id = CAST(:assigneeUserId AS BIGINT))
                """;
        long total = bindPageFilters(
                        jdbcClient.sql(
                                "SELECT COUNT(*) FROM agent_quality_task "
                                        + filters),
                        query)
                .query(Long.class)
                .single();
        List<QualityTaskRecord> items = bindPageFilters(
                        jdbcClient.sql(
                                "SELECT "
                                        + TASK_COLUMNS
                                        + " FROM agent_quality_task "
                                        + filters
                                        + """
                                         ORDER BY updated_at DESC, id DESC
                                         LIMIT :limit OFFSET :offset
                                        """),
                        query)
                .param("limit", query.size())
                .param("offset", (query.page() - 1) * query.size())
                .query(this::mapTask)
                .list();
        return new QualityTaskPage(items, total);
    }

    /**
     * 绑定质量任务分页共用筛选参数。
     *
     * @param statement 查询语句
     * @param query 分页筛选条件
     * @return 已绑定语句
     */
    private JdbcClient.StatementSpec bindPageFilters(
            JdbcClient.StatementSpec statement,
            QualityTaskPageQuery query) {
        return statement
                .param("agentId", query.agentId(), Types.BIGINT)
                .param("status", query.status(), Types.VARCHAR)
                .param("priority", query.priority(), Types.VARCHAR)
                .param(
                        "assigneeUserId",
                        query.assigneeUserId(),
                        Types.BIGINT);
    }

    /**
     * 将查询行转换为质量任务记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 质量任务记录
     * @throws SQLException 字段读取失败
     */
    private QualityTaskRecord mapTask(
            ResultSet resultSet,
            int rowNumber) throws SQLException {
        return new QualityTaskRecord(
                resultSet.getLong("id"),
                resultSet.getString("title"),
                resultSet.getLong("agent_id"),
                resultSet.getObject("knowledge_base_id", Long.class),
                resultSet.getString("source_type"),
                resultSet.getObject("source_id", Long.class),
                resultSet.getString("root_cause"),
                resultSet.getString("handling_suggestion"),
                resultSet.getBigDecimal("baseline_score"),
                resultSet.getBigDecimal("retest_score"),
                resultSet.getObject(
                        "retest_evaluation_result_id",
                        Long.class),
                resultSet.getObject("assignee_user_id", Long.class),
                resultSet.getString("priority"),
                resultSet.getObject("due_date", LocalDate.class),
                resultSet.getString("status"),
                resultSet.getString("acceptance_record"),
                resultSet.getLong("created_by_user_id"),
                resultSet.getObject("completed_at", OffsetDateTime.class),
                resultSet.getObject("created_at", OffsetDateTime.class),
                resultSet.getObject("updated_at", OffsetDateTime.class));
    }

    public record QualityTaskSource(
            long agentId,
            Long knowledgeBaseId,
            BigDecimal baselineScore,
            String question,
            String status) {
    }

    public record QualityTaskCreate(
            String title,
            long agentId,
            Long knowledgeBaseId,
            String sourceType,
            Long sourceId,
            String rootCause,
            String handlingSuggestion,
            BigDecimal baselineScore,
            Long assigneeUserId,
            String priority,
            LocalDate dueDate,
            String status,
            String acceptanceRecord,
            long createdByUserId) {
    }

    public record QualityTaskUpdate(
            String title,
            Long knowledgeBaseId,
            String rootCause,
            String handlingSuggestion,
            BigDecimal baselineScore,
            BigDecimal retestScore,
            Long retestEvaluationResultId,
            Long assigneeUserId,
            String priority,
            LocalDate dueDate,
            String status,
            String acceptanceRecord) {
    }

    public record QualityTaskPageQuery(
            int page,
            int size,
            Long agentId,
            String status,
            String priority,
            Long assigneeUserId) {
    }

    public record QualityTaskPage(
            List<QualityTaskRecord> items,
            long total) {
    }

    public record QualityTaskRecord(
            long id,
            String title,
            long agentId,
            Long knowledgeBaseId,
            String sourceType,
            Long sourceId,
            String rootCause,
            String handlingSuggestion,
            BigDecimal baselineScore,
            BigDecimal retestScore,
            Long retestEvaluationResultId,
            Long assigneeUserId,
            String priority,
            LocalDate dueDate,
            String status,
            String acceptanceRecord,
            long createdByUserId,
            OffsetDateTime completedAt,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }
}
