package com.haozgpt.module.knowledge.api;

import java.util.List;
import java.util.Set;

public interface KnowledgeBaseAvailabilityApi {

    /**
     * 批量查询处于可用状态的知识库及其 Embedding 模型。
     *
     * @param knowledgeBaseIds 待检查知识库主键
     * @return 可用知识库摘要
     */
    List<KnowledgeBaseSummary> findAvailableKnowledgeBases(Set<Long> knowledgeBaseIds);

    /**
     * 查询给定主键中处于可用状态的知识库。
     *
     * @param knowledgeBaseIds 待检查知识库主键
     * @return 可用知识库主键
     */
    Set<Long> findAvailableKnowledgeBaseIds(Set<Long> knowledgeBaseIds);

    record KnowledgeBaseSummary(long id, long embeddingModelConfigId) {

        /**
         * 校验知识库摘要中的主键。
         */
        public KnowledgeBaseSummary {
            if (id <= 0 || embeddingModelConfigId <= 0) {
                throw new IllegalArgumentException("知识库摘要无效");
            }
        }
    }
}
