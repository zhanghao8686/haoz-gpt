package com.haozgpt.module.knowledge.api;

import java.util.List;
import java.util.Map;

public interface KnowledgeRetrievalApi {

    /**
     * 在指定知识库中检索可定位引用。
     *
     * @param request 检索请求
     * @return 引用结果
     */
    SearchResult search(SearchRequest request);

    record SearchRequest(
            List<Long> knowledgeBaseIds,
            String query,
            String mode,
            Long rerankModelConfigId,
            Double minimumRelevance,
            Integer citationTokenBudget,
            List<String> additionalQueries,
            Integer topK,
            String sortStrategy,
            Map<Long, KnowledgeBasePolicy> policies) {

        /**
         * 校验并规范化检索范围、排序策略、过滤条件和引用预算。
         */
        public SearchRequest {
            knowledgeBaseIds = knowledgeBaseIds == null
                    ? List.of()
                    : knowledgeBaseIds.stream().distinct().toList();
            if (knowledgeBaseIds.isEmpty()
                    || knowledgeBaseIds.stream().anyMatch(id -> id == null || id <= 0)
                    || query == null
                    || query.isBlank()) {
                throw new IllegalArgumentException("知识检索范围和问题不能为空");
            }
            mode = mode == null ? "HYBRID" : mode.trim().toUpperCase();
            if (!List.of("SEMANTIC", "KEYWORD", "HYBRID").contains(mode)) {
                throw new IllegalArgumentException("知识检索模式无效");
            }
            if (rerankModelConfigId != null && rerankModelConfigId <= 0) {
                throw new IllegalArgumentException("Rerank 模型配置无效");
            }
            if (minimumRelevance != null
                    && (minimumRelevance < 0 || minimumRelevance > 1)) {
                throw new IllegalArgumentException("最低相关度必须在 0 到 1 之间");
            }
            citationTokenBudget = citationTokenBudget == null ? 3000 : citationTokenBudget;
            if (citationTokenBudget <= 0 || citationTokenBudget > 3000) {
                throw new IllegalArgumentException("引用 Token 预算必须在 1 到 3000 之间");
            }
            if (topK != null && (topK <= 0 || topK > 100)) {
                throw new IllegalArgumentException("TopK 必须在 1 到 100 之间");
            }
            sortStrategy = sortStrategy == null
                    ? "SCORE"
                    : sortStrategy.trim().toUpperCase();
            if (!List.of("SCORE", "PRIORITY_WEIGHTED").contains(sortStrategy)) {
                throw new IllegalArgumentException("知识检索排序策略无效");
            }
            policies = policies == null ? Map.of() : policies;
            for (Map.Entry<Long, KnowledgeBasePolicy> entry : policies.entrySet()) {
                if (entry.getKey() == null
                        || !knowledgeBaseIds.contains(entry.getKey())
                        || entry.getValue() == null) {
                    throw new IllegalArgumentException("知识库检索策略无效");
                }
            }
            policies = Map.copyOf(policies);
            String normalizedQuery = query.trim();
            additionalQueries = additionalQueries == null
                    ? List.of()
                    : additionalQueries.stream()
                            .filter(value -> value != null && !value.isBlank())
                            .map(String::trim)
                            .filter(value -> !value.equals(normalizedQuery))
                            .distinct()
                            .limit(1)
                            .toList();
            query = normalizedQuery;
        }

        /**
         * 兼容旧调用方创建带额外检索词的请求。
         *
         * @param knowledgeBaseIds 知识库主键
         * @param query 原始问题
         * @param mode 检索模式
         * @param rerankModelConfigId 可选重排模型
         * @param minimumRelevance 可选最低相关度
         * @param citationTokenBudget 引用预算
         * @param additionalQueries 可选补全问题
         */
        public SearchRequest(
                List<Long> knowledgeBaseIds,
                String query,
                String mode,
                Long rerankModelConfigId,
                Double minimumRelevance,
                Integer citationTokenBudget,
                List<String> additionalQueries) {
            this(
                    knowledgeBaseIds,
                    query,
                    mode,
                    rerankModelConfigId,
                    minimumRelevance,
                    citationTokenBudget,
                    additionalQueries,
                    null,
                    "SCORE",
                    Map.of());
        }

        /**
         * 创建不包含额外检索词的管理端检索请求。
         *
         * @param knowledgeBaseIds 知识库主键
         * @param query 原始问题
         * @param mode 检索模式
         * @param rerankModelConfigId 可选重排模型
         * @param minimumRelevance 可选最低相关度
         * @param citationTokenBudget 引用预算
         */
        public SearchRequest(
                List<Long> knowledgeBaseIds,
                String query,
                String mode,
                Long rerankModelConfigId,
                Double minimumRelevance,
                Integer citationTokenBudget) {
            this(
                    knowledgeBaseIds,
                    query,
                    mode,
                    rerankModelConfigId,
                    minimumRelevance,
                    citationTokenBudget,
                    List.of(),
                    null,
                    "SCORE",
                    Map.of());
        }

        /**
         * 返回原问题和可选补全问题。
         *
         * @return 检索词
         */
        public List<String> queries() {
            java.util.ArrayList<String> queries = new java.util.ArrayList<>();
            queries.add(query);
            queries.addAll(additionalQueries);
            return List.copyOf(queries);
        }
    }

    record KnowledgeBasePolicy(
            double weight,
            int priority,
            KnowledgeFilter filter) {

        /**
         * 校验知识库权重并补齐空过滤条件。
         */
        public KnowledgeBasePolicy {
            if (!Double.isFinite(weight) || weight <= 0 || weight > 100) {
                throw new IllegalArgumentException("知识库权重必须大于 0 且不超过 100");
            }
            filter = filter == null ? KnowledgeFilter.empty() : filter;
        }
    }

    record KnowledgeFilter(
            List<Long> documentIds,
            List<String> fileNames) {

        /**
         * 规范化首期支持的文档主键和文件名过滤条件。
         */
        public KnowledgeFilter {
            documentIds = documentIds == null
                    ? List.of()
                    : documentIds.stream().distinct().toList();
            if (documentIds.stream().anyMatch(id -> id == null || id <= 0)) {
                throw new IllegalArgumentException("知识文档过滤主键无效");
            }
            fileNames = fileNames == null
                    ? List.of()
                    : fileNames.stream()
                            .filter(value -> value != null && !value.isBlank())
                            .map(String::trim)
                            .distinct()
                            .toList();
        }

        /**
         * 创建不限制文档的空过滤条件。
         *
         * @return 空过滤条件
         */
        public static KnowledgeFilter empty() {
            return new KnowledgeFilter(List.of(), List.of());
        }
    }

    record KnowledgeBaseUsage(
            long knowledgeBaseId,
            int retrievedCount,
            int hitCount,
            int citationCount,
            Double maximumScore,
            String scoreType) {

        /**
         * 校验知识库使用事实中的主键和数量。
         */
        public KnowledgeBaseUsage {
            if (knowledgeBaseId <= 0
                    || retrievedCount < 0
                    || hitCount < 0
                    || citationCount < 0) {
                throw new IllegalArgumentException("知识库使用事实无效");
            }
        }
    }

    record SearchResult(
            boolean insufficient,
            List<Citation> citations,
            List<KnowledgeBaseUsage> knowledgeBaseUsages) {

        /**
         * 复制引用和知识库使用结果，避免调用方修改内部集合。
         */
        public SearchResult {
            citations = citations == null ? List.of() : List.copyOf(citations);
            knowledgeBaseUsages = knowledgeBaseUsages == null
                    ? List.of()
                    : List.copyOf(knowledgeBaseUsages);
        }

        /**
         * 兼容旧调用方创建不包含知识库使用事实的结果。
         *
         * @param insufficient 是否未检索到足够内容
         * @param citations 引用列表
         */
        public SearchResult(boolean insufficient, List<Citation> citations) {
            this(insufficient, citations, List.of());
        }
    }

    record Citation(
            long documentId,
            String documentName,
            String headingPath,
            long chunkId,
            String content,
            int position,
            int tokenCount,
            long indexVersion,
            Double semanticScore,
            Double keywordScore,
            Double rrfScore,
            Double rerankScore,
            String finalScoreType,
            Integer pageNumber,
            int chunkNumber,
            String matchedIndexType,
            String matchedQuestion,
            String matchedAnswer) {

        /**
         * 兼容旧调用方并按原始分片位置推导一基序号。
         *
         * @param documentId 文档主键
         * @param documentName 文档名称
         * @param headingPath 标题路径
         * @param chunkId 分片主键
         * @param content 命中正文
         * @param position 数据库内部位置
         * @param tokenCount Token 数
         * @param indexVersion 索引版本
         * @param semanticScore 语义分数
         * @param keywordScore 关键词分数
         * @param rrfScore RRF 分数
         * @param rerankScore 重排分数
         * @param finalScoreType 最终分数类型
         */
        public Citation(
                long documentId,
                String documentName,
                String headingPath,
                long chunkId,
                String content,
                int position,
                int tokenCount,
                long indexVersion,
                Double semanticScore,
                Double keywordScore,
                Double rrfScore,
                Double rerankScore,
                String finalScoreType) {
            this(
                    documentId,
                    documentName,
                    headingPath,
                    chunkId,
                    content,
                    position,
                    tokenCount,
                    indexVersion,
                    semanticScore,
                    keywordScore,
                    rrfScore,
                    rerankScore,
                    finalScoreType,
                    null,
                    position + 1,
                    "CONTENT",
                    null,
                    null);
        }
    }
}
