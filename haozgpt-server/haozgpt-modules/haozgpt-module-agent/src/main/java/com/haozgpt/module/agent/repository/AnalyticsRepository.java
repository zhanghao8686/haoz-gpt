package com.haozgpt.module.agent.repository;

import java.sql.Types;
import java.time.OffsetDateTime;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AnalyticsRepository {

    private final JdbcClient jdbcClient;

    /**
     * 创建问答统计仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public AnalyticsRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 按持久化运行、知识使用和反馈事实汇总问答总览。
     *
     * @param query 多维筛选
     * @return 问答总览
     */
    public AnalyticsOverview findOverview(AnalyticsQuery query) {
        return bindQuery(jdbcClient.sql(
                        """
                        WITH filtered_runs AS (
                            SELECT
                                run.*,
                                CASE
                                    WHEN CAST(:knowledgeBaseId AS BIGINT)
                                            IS NULL
                                        THEN run.knowledge_hit
                                    ELSE EXISTS (
                                        SELECT 1
                                        FROM agent_run_knowledge_usage usage
                                        WHERE usage.run_id = run.id
                                          AND usage.knowledge_base_id =
                                              :knowledgeBaseId
                                          AND usage.hit_count > 0
                                    )
                                END AS filtered_knowledge_hit
                            FROM agent_run run
                            JOIN agent_conversation conversation
                              ON conversation.id = run.conversation_id
                            WHERE (
                                CAST(:createdFrom AS TIMESTAMPTZ) IS NULL
                                OR run.started_at >= :createdFrom
                            )
                              AND (
                                CAST(:createdTo AS TIMESTAMPTZ) IS NULL
                                OR run.started_at < :createdTo
                              )
                              AND (
                                CAST(:agentId AS BIGINT) IS NULL
                                OR run.agent_id = :agentId
                              )
                              AND (
                                CAST(:channelId AS BIGINT) IS NULL
                                OR run.channel_id = :channelId
                              )
                              AND (
                                CAST(:subjectKeyHash AS CHAR(64)) IS NULL
                                OR conversation.subject_key_hash = :subjectKeyHash
                              )
                              AND (
                                CAST(:knowledgeBaseId AS BIGINT) IS NULL
                                OR EXISTS (
                                    SELECT 1
                                    FROM agent_run_knowledge_usage usage
                                    WHERE usage.run_id = run.id
                                      AND usage.knowledge_base_id =
                                          :knowledgeBaseId
                                )
                              )
                        ),
                        run_metrics AS (
                            SELECT
                                COUNT(*) AS question_count,
                                COUNT(*) FILTER (
                                    WHERE status = 'SUCCEEDED'
                                ) AS successful_answer_count,
                                COUNT(*) FILTER (
                                    WHERE status = 'SUCCEEDED'
                                      AND filtered_knowledge_hit IS TRUE
                                ) AS hit_count,
                                COUNT(*) FILTER (
                                    WHERE status = 'SUCCEEDED'
                                      AND filtered_knowledge_hit IS FALSE
                                ) AS no_hit_count,
                                COALESCE(SUM(model_call_count), 0)
                                    AS model_call_count,
                                COALESCE(ROUND(AVG(duration_ms) FILTER (
                                    WHERE status = 'SUCCEEDED'
                                      AND duration_ms IS NOT NULL
                                )), 0)::BIGINT AS average_duration_ms,
                                COUNT(*) FILTER (
                                    WHERE status = 'FAILED'
                                ) AS failed_run_count,
                                COUNT(*) FILTER (
                                    WHERE status = 'CANCELLED'
                                ) AS cancelled_run_count
                            FROM filtered_runs
                        ),
                        feedback_metrics AS (
                            SELECT COUNT(*) AS feedback_count
                            FROM agent_message_feedback feedback
                            JOIN agent_message message
                              ON message.id = feedback.message_id
                            WHERE (
                                CAST(:createdFrom AS TIMESTAMPTZ) IS NULL
                                OR feedback.created_at >= :createdFrom
                            )
                              AND (
                                CAST(:createdTo AS TIMESTAMPTZ) IS NULL
                                OR feedback.created_at < :createdTo
                              )
                              AND (
                                CAST(:agentId AS BIGINT) IS NULL
                                OR feedback.agent_id = :agentId
                              )
                              AND (
                                CAST(:channelId AS BIGINT) IS NULL
                                OR feedback.channel_id = :channelId
                              )
                              AND (
                                CAST(:subjectKeyHash AS CHAR(64)) IS NULL
                                OR feedback.subject_key_hash = :subjectKeyHash
                              )
                              AND (
                                CAST(:knowledgeBaseId AS BIGINT) IS NULL
                                OR EXISTS (
                                    SELECT 1
                                    FROM agent_run_knowledge_usage usage
                                    WHERE usage.run_id = message.run_id
                                      AND usage.knowledge_base_id =
                                          :knowledgeBaseId
                                )
                              )
                        ),
                        inventory_metrics AS (
                            SELECT
                                COUNT(*) AS knowledge_base_count,
                                (
                                    SELECT COUNT(*)
                                    FROM knowledge_document document
                                    WHERE (
                                        CAST(:knowledgeBaseId AS BIGINT) IS NULL
                                        OR document.knowledge_base_id =
                                            :knowledgeBaseId
                                    )
                                ) AS document_count
                            FROM knowledge_base knowledge
                            WHERE (
                                CAST(:knowledgeBaseId AS BIGINT) IS NULL
                                OR knowledge.id = :knowledgeBaseId
                            )
                        )
                        SELECT
                            inventory.knowledge_base_count,
                            inventory.document_count,
                            runs.question_count,
                            runs.successful_answer_count,
                            runs.hit_count,
                            runs.no_hit_count,
                            runs.model_call_count,
                            runs.average_duration_ms,
                            feedback.feedback_count,
                            runs.failed_run_count,
                            runs.cancelled_run_count
                        FROM inventory_metrics inventory
                        CROSS JOIN run_metrics runs
                        CROSS JOIN feedback_metrics feedback
                        """),
                query)
                .query((resultSet, rowNumber) -> new AnalyticsOverview(
                        resultSet.getLong("knowledge_base_count"),
                        resultSet.getLong("document_count"),
                        resultSet.getLong("question_count"),
                        resultSet.getLong("successful_answer_count"),
                        resultSet.getLong("hit_count"),
                        resultSet.getLong("no_hit_count"),
                        resultSet.getLong("model_call_count"),
                        resultSet.getLong("average_duration_ms"),
                        resultSet.getLong("feedback_count"),
                        resultSet.getLong("failed_run_count"),
                        resultSet.getLong("cancelled_run_count")))
                .single();
    }

    /**
     * 绑定统计查询的可空筛选参数。
     *
     * @param statement SQL 语句
     * @param query 查询条件
     * @return 已绑定 SQL
     */
    private JdbcClient.StatementSpec bindQuery(
            JdbcClient.StatementSpec statement,
            AnalyticsQuery query) {
        return statement
                .param("createdFrom", query.createdFrom(), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("createdTo", query.createdTo(), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("agentId", query.agentId(), Types.BIGINT)
                .param("channelId", query.channelId(), Types.BIGINT)
                .param("knowledgeBaseId", query.knowledgeBaseId(), Types.BIGINT)
                .param("subjectKeyHash", query.subjectKeyHash(), Types.CHAR);
    }

    public record AnalyticsQuery(
            OffsetDateTime createdFrom,
            OffsetDateTime createdTo,
            Long agentId,
            Long channelId,
            Long knowledgeBaseId,
            String subjectKeyHash) {
    }

    public record AnalyticsOverview(
            long knowledgeBaseCount,
            long documentCount,
            long questionCount,
            long successfulAnswerCount,
            long hitCount,
            long noHitCount,
            long modelCallCount,
            long averageDurationMs,
            long feedbackCount,
            long failedRunCount,
            long cancelledRunCount) {
    }
}
