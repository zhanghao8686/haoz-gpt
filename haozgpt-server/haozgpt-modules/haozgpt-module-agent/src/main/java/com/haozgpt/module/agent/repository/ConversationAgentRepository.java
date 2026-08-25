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
                               temperature, context_message_count,
                               top_k, sort_strategy,
                               intent_routing_enabled, intent_model_config_id,
                               fallback_policy, fallback_message,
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
                            temperature = :temperature,
                            context_message_count = :contextMessageCount,
                            top_k = :topK,
                            sort_strategy = :sortStrategy,
                            intent_routing_enabled = :intentRoutingEnabled,
                            intent_model_config_id = :intentModelConfigId,
                            fallback_policy = :fallbackPolicy,
                            fallback_message = :fallbackMessage,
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
                .param("temperature", draft.temperature())
                .param("contextMessageCount", draft.contextMessageCount())
                .param("topK", draft.topK())
                .param("sortStrategy", draft.sortStrategy())
                .param("intentRoutingEnabled", draft.intentRoutingEnabled())
                .param("intentModelConfigId", draft.intentModelConfigId())
                .param("fallbackPolicy", draft.fallbackPolicy())
                .param("fallbackMessage", draft.fallbackMessage())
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
                resultSet.getObject("temperature", java.math.BigDecimal.class),
                resultSet.getInt("context_message_count"),
                resultSet.getObject("top_k", Integer.class),
                resultSet.getString("sort_strategy"),
                resultSet.getBoolean("intent_routing_enabled"),
                resultSet.getObject("intent_model_config_id", Long.class),
                resultSet.getString("fallback_policy"),
                resultSet.getString("fallback_message"),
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
     * @param temperature 模型生成温度
     * @param contextMessageCount 上下文消息数量
     * @param topK 最终候选上限
     * @param sortStrategy 多知识库排序策略
     * @param intentRoutingEnabled 是否启用意图路由
     * @param intentModelConfigId 意图识别模型主键
     * @param fallbackPolicy 知识未命中策略
     * @param fallbackMessage 兜底话术
     */
    public record ConversationDraftCommand(
            long agentId,
            String openingMessage,
            String suggestedQuestionsJson,
            String retrievalMode,
            java.math.BigDecimal minimumRelevance,
            int citationTokenBudget,
            Long rerankModelConfigId,
            boolean queryOptimization,
            java.math.BigDecimal temperature,
            int contextMessageCount,
            Integer topK,
            String sortStrategy,
            boolean intentRoutingEnabled,
            Long intentModelConfigId,
            String fallbackPolicy,
            String fallbackMessage) {

        /**
         * 兼容尚未保存意图和兜底配置的调用。
         *
         * @param agentId Agent 主键
         * @param openingMessage 开场白
         * @param suggestedQuestionsJson 预设问题 JSON 数组
         * @param retrievalMode 检索模式
         * @param minimumRelevance 最低相关度
         * @param citationTokenBudget 引用 Token 预算
         * @param rerankModelConfigId Rerank 模型主键
         * @param queryOptimization 是否优化检索问题
         * @param temperature 模型生成温度
         * @param contextMessageCount 上下文消息数量
         * @param topK 最终候选上限
         * @param sortStrategy 多知识库排序策略
         */
        public ConversationDraftCommand(
                long agentId,
                String openingMessage,
                String suggestedQuestionsJson,
                String retrievalMode,
                java.math.BigDecimal minimumRelevance,
                int citationTokenBudget,
                Long rerankModelConfigId,
                boolean queryOptimization,
                java.math.BigDecimal temperature,
                int contextMessageCount,
                Integer topK,
                String sortStrategy) {
            this(
                    agentId,
                    openingMessage,
                    suggestedQuestionsJson,
                    retrievalMode,
                    minimumRelevance,
                    citationTokenBudget,
                    rerankModelConfigId,
                    queryOptimization,
                    temperature,
                    contextMessageCount,
                    topK,
                    sortStrategy,
                    false,
                    null,
                    "KNOWLEDGE_FIRST",
                    null);
        }

        /**
         * 兼容旧调用，检索结果数量沿用旧行为并按分数排序。
         *
         * @param agentId Agent 主键
         * @param openingMessage 开场白
         * @param suggestedQuestionsJson 预设问题 JSON 数组
         * @param retrievalMode 检索模式
         * @param minimumRelevance 最低相关度
         * @param citationTokenBudget 引用 Token 预算
         * @param rerankModelConfigId Rerank 模型主键
         * @param queryOptimization 是否优化检索问题
         * @param temperature 模型生成温度
         * @param contextMessageCount 上下文消息数量
         */
        public ConversationDraftCommand(
                long agentId,
                String openingMessage,
                String suggestedQuestionsJson,
                String retrievalMode,
                java.math.BigDecimal minimumRelevance,
                int citationTokenBudget,
                Long rerankModelConfigId,
                boolean queryOptimization,
                java.math.BigDecimal temperature,
                int contextMessageCount) {
            this(
                    agentId,
                    openingMessage,
                    suggestedQuestionsJson,
                    retrievalMode,
                    minimumRelevance,
                    citationTokenBudget,
                    rerankModelConfigId,
                    queryOptimization,
                    temperature,
                    contextMessageCount,
                    null,
                    "SCORE",
                    false,
                    null,
                    "KNOWLEDGE_FIRST",
                    null);
        }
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
     * @param temperature 模型生成温度
     * @param contextMessageCount 上下文消息数量
     * @param topK 最终候选上限
     * @param sortStrategy 多知识库排序策略
     * @param intentRoutingEnabled 是否启用意图路由
     * @param intentModelConfigId 意图识别模型主键
     * @param fallbackPolicy 知识未命中策略
     * @param fallbackMessage 兜底话术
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
            java.math.BigDecimal temperature,
            int contextMessageCount,
            Integer topK,
            String sortStrategy,
            boolean intentRoutingEnabled,
            Long intentModelConfigId,
            String fallbackPolicy,
            String fallbackMessage,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {

        /**
         * 兼容尚未读取意图和兜底配置的完整记录构造方式。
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
         * @param temperature 模型生成温度
         * @param contextMessageCount 上下文消息数量
         * @param topK 最终候选上限
         * @param sortStrategy 多知识库排序策略
         * @param createdAt 创建时间
         * @param updatedAt 更新时间
         */
        public ConversationDraftRecord(
                long agentId,
                long version,
                String openingMessage,
                String suggestedQuestionsJson,
                String retrievalMode,
                java.math.BigDecimal minimumRelevance,
                int citationTokenBudget,
                Long rerankModelConfigId,
                boolean queryOptimization,
                java.math.BigDecimal temperature,
                int contextMessageCount,
                Integer topK,
                String sortStrategy,
                OffsetDateTime createdAt,
                OffsetDateTime updatedAt) {
            this(
                    agentId,
                    version,
                    openingMessage,
                    suggestedQuestionsJson,
                    retrievalMode,
                    minimumRelevance,
                    citationTokenBudget,
                    rerankModelConfigId,
                    queryOptimization,
                    temperature,
                    contextMessageCount,
                    topK,
                    sortStrategy,
                    false,
                    null,
                    "KNOWLEDGE_FIRST",
                    null,
                    createdAt,
                    updatedAt);
        }

        /**
         * 兼容旧记录构造方式。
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
         * @param temperature 模型生成温度
         * @param contextMessageCount 上下文消息数量
         * @param createdAt 创建时间
         * @param updatedAt 更新时间
         */
        public ConversationDraftRecord(
                long agentId,
                long version,
                String openingMessage,
                String suggestedQuestionsJson,
                String retrievalMode,
                java.math.BigDecimal minimumRelevance,
                int citationTokenBudget,
                Long rerankModelConfigId,
                boolean queryOptimization,
                java.math.BigDecimal temperature,
                int contextMessageCount,
                OffsetDateTime createdAt,
                OffsetDateTime updatedAt) {
            this(
                    agentId,
                    version,
                    openingMessage,
                    suggestedQuestionsJson,
                    retrievalMode,
                    minimumRelevance,
                    citationTokenBudget,
                    rerankModelConfigId,
                    queryOptimization,
                    temperature,
                    contextMessageCount,
                    null,
                    "SCORE",
                    false,
                    null,
                    "KNOWLEDGE_FIRST",
                    null,
                    createdAt,
                    updatedAt);
        }
    }
}
