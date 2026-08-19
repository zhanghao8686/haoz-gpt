package com.haozgpt.vector.core.model;

import com.haozgpt.vector.core.exception.VectorStoreErrorCode;
import com.haozgpt.vector.core.exception.VectorStoreException;
import java.util.List;

public record VectorRecord(
        String namespace,
        long scopeId,
        long recordId,
        long indexVersion,
        long embeddingModelConfigId,
        List<Double> vector) {

    /**
     * 复制向量并校验业务定位和坐标值。
     */
    public VectorRecord {
        namespace = requiredNamespace(namespace);
        requirePositive(scopeId, recordId, indexVersion, embeddingModelConfigId);
        vector = requiredVector(vector);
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
     * 校验所有业务标识均为正数。
     *
     * @param values 待校验标识
     */
    private static void requirePositive(long... values) {
        for (long value : values) {
            if (value <= 0) {
                throw invalidRequest();
            }
        }
    }

    /**
     * 校验并复制非空有限数向量。
     *
     * @param value 原始向量
     * @return 不可变向量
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
