package com.haozgpt.vector.core.model;

import com.haozgpt.vector.core.exception.VectorStoreErrorCode;
import com.haozgpt.vector.core.exception.VectorStoreException;
import java.util.List;

public record VectorSearchRequest(
        String namespace,
        long scopeId,
        long indexVersion,
        List<Double> queryVector,
        int limit,
        List<Long> allowedRecordIds) {

    /**
     * 复制查询向量并校验检索范围。
     */
    public VectorSearchRequest {
        namespace = requiredNamespace(namespace);
        if (scopeId <= 0 || indexVersion <= 0 || limit <= 0) {
            throw invalidRequest();
        }
        queryVector = requiredVector(queryVector);
        if (allowedRecordIds != null) {
            if (allowedRecordIds.stream()
                    .anyMatch(recordId -> recordId == null || recordId <= 0)) {
                throw invalidRequest();
            }
            allowedRecordIds = allowedRecordIds.stream().distinct().toList();
        }
    }

    /**
     * 创建不限制业务记录主键的向量检索请求。
     *
     * @param namespace 命名空间
     * @param scopeId 范围主键
     * @param indexVersion 索引版本
     * @param queryVector 查询向量
     * @param limit 候选数量
     */
    public VectorSearchRequest(
            String namespace,
            long scopeId,
            long indexVersion,
            List<Double> queryVector,
            int limit) {
        this(namespace, scopeId, indexVersion, queryVector, limit, null);
    }

    /**
     * 校验命名空间符合数据库字段边界。
     *
     * @param value 命名空间
     * @return 去除首尾空白的命名空间
     */
    private static String requiredNamespace(String value) {
        if (value == null || value.isBlank() || value.trim().length() > 32) {
            throw invalidRequest();
        }
        return value.trim();
    }

    /**
     * 校验并复制非空有限数查询向量。
     *
     * @param value 查询向量
     * @return 不可变查询向量
     */
    private static List<Double> requiredVector(List<Double> value) {
        if (value == null || value.isEmpty()) {
            throw invalidRequest();
        }
        for (Double coordinate : value) {
            if (coordinate == null || !Double.isFinite(coordinate)) {
                throw invalidRequest();
            }
        }
        return List.copyOf(value);
    }

    /**
     * 创建统一的非法请求异常。
     *
     * @return 非法请求异常
     */
    private static VectorStoreException invalidRequest() {
        return new VectorStoreException(VectorStoreErrorCode.INVALID_REQUEST);
    }
}
