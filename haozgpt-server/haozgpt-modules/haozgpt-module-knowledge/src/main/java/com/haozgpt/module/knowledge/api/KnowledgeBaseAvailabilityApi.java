package com.haozgpt.module.knowledge.api;

import java.util.Set;

public interface KnowledgeBaseAvailabilityApi {

    /**
     * 查询给定主键中处于可用状态的知识库。
     *
     * @param knowledgeBaseIds 待检查知识库主键
     * @return 可用知识库主键
     */
    Set<Long> findAvailableKnowledgeBaseIds(Set<Long> knowledgeBaseIds);
}
