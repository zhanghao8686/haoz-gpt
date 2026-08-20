package com.haozgpt.module.agent.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 对话 Agent 专属草稿仓储。
 */
@Repository
public class ConversationAgentRepository {

    private final JdbcClient jdbcClient;

    /**
     * 创建对话 Agent 草稿仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public ConversationAgentRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 创建默认对话草稿。
     *
     * @param agentId Agent 主键
     */
    public void createDefaultDraft(long agentId) {
        jdbcClient.sql(
                        """
                        INSERT INTO agent_conversation_draft (
                            agent_id, version, suggested_questions
                        )
                        VALUES (:agentId, 1, '[]'::jsonb)
                        ON CONFLICT (agent_id) DO NOTHING
                        """)
                .param("agentId", agentId)
                .update();
    }

    /**
     * 查询对话 Agent 当前草稿。
     *
     * @param agentId Agent 主键
     * @return 对话草稿
     */
    public Optional<ConversationDraftRecord> findDraft(long agentId) {
        return jdbcClient.sql(
                        """
                        SELECT agent_id, version, opening_message,
                               suggested_questions::text, retrieval_mode,
                               minimum_relevance, citation_token_budget,
                               rerank_model_config_id, query_optimization,
                               created_at, updated_at
                        FROM agent_conversation_draft
                        WHERE agent_id = :agentId
                        """)
                .param("agentId", agentId)
                .query(this::mapDraft)
                .optional();
    }

    /**
     * 保存对话 Agent 草稿并递增版本。
     *
     * @param draft 对话草稿
     * @return 更新后的草稿版本
     */
    public long updateDraft(ConversationDraftCommand draft) {
        return jdbcClient.sql(
                        """
                        UPDATE agent_conversation_draft
                        SET version = version + 1,
                            opening_message = :openingMessage,
                            suggested_questions = CAST(:suggestedQuestions AS jsonb),
                            retrieval_mode = :retrievalMode,
                            minimum_relevance = :minimumRelevance,
                            citation_token_budget = :citationTokenBudget,
                            rerank_model_config_id = :rerankModelConfigId,
                            query_optimization = :queryOptimization,
                            updated_at = CURRENT_TIMESTAMP
                        WHERE agent_id = :agentId
                        RETURNING version
                        """)
                .param("agentId", draft.agentId())
                .param("openingMessage", draft.openingMessage())
                .param("suggestedQuestions", draft.suggestedQuestionsJson())
                .param("retrievalMode", draft.retrievalMode())
                .param("minimumRelevance", draft.minimumRelevance())
                .param("citationTokenBudget", draft.citationTokenBudget())
                .param("rerankModelConfigId", draft.rerankModelConfigId())
                .param("queryOptimization", draft.queryOptimization())
                .query(Long.class)
                .single();
    }

    /**
     * 将查询行转换为对话草稿记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 对话草稿记录
     * @throws SQLException 字段读取失败
     */
    private ConversationDraftRecord mapDraft(ResultSet resultSet, int rowNumber)
            throws SQLException {
        return new ConversationDraftRecord(
                resultSet.getLong("agent_id"),
                resultSet.getLong("version"),
                resultSet.getString("opening_message"),
                resultSet.getString("suggested_questions"),
                resultSet.getString("retrieval_mode"),
                resultSet.getObject("minimum_relevance", java.math.BigDecimal.class),
                resultSet.getInt("citation_token_budget"),
                resultSet.getObject("rerank_model_config_id", Long.class),
                resultSet.getBoolean("query_optimization"),
                resultSet.getObject("created_at", OffsetDateTime.class),
                resultSet.getObject("updated_at", OffsetDateTime.class));
    }

    /**
     * 对话 Agent 草稿持久化命令。
     *
     * @param agentId Agent 主键
     * @param openingMessage 开场白
     * @param suggestedQuestionsJson 预设问题 JSON 数组
     * @param retrievalMode 检索模式
     * @param minimumRelevance 最低相关度
     * @param citationTokenBudget 引用 Token 预算
     * @param rerankModelConfigId Rerank 模型主键
     * @param queryOptimization 是否优化检索问题
     */
    public record ConversationDraftCommand(
            long agentId,
            String openingMessage,
            String suggestedQuestionsJson,
            String retrievalMode,
            java.math.BigDecimal minimumRelevance,
            int citationTokenBudget,
            Long rerankModelConfigId,
            boolean queryOptimization) {
    }

    /**
     * 对话 Agent 草稿记录。
     *
     * @param agentId Agent 主键
     * @param version 草稿版本
     * @param openingMessage 开场白
     * @param suggestedQuestionsJson 预设问题 JSON 数组
     * @param retrievalMode 检索模式
     * @param minimumRelevance 最低相关度
     * @param citationTokenBudget 引用 Token 预算
     * @param rerankModelConfigId Rerank 模型主键
     * @param queryOptimization 是否优化检索问题
     * @param createdAt 创建时间
     * @param updatedAt 更新时间
     */
    public record ConversationDraftRecord(
            long agentId,
            long version,
            String openingMessage,
            String suggestedQuestionsJson,
            String retrievalMode,
            java.math.BigDecimal minimumRelevance,
            int citationTokenBudget,
            Long rerankModelConfigId,
            boolean queryOptimization,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }
}
