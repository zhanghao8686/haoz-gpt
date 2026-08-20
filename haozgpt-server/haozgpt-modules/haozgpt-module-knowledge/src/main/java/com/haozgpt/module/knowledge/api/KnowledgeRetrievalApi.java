package com.haozgpt.module.knowledge.api;

import java.util.List;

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
            List<String> additionalQueries) {

        /**
         * 校验检索范围、模式、阈值和引用预算。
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
                    List.of());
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

    record SearchResult(boolean insufficient, List<Citation> citations) {

        /**
         * 复制引用结果，避免调用方修改内部集合。
         */
        public SearchResult {
            citations = List.copyOf(citations);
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
