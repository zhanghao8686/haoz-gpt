package com.haozgpt.vector.adapter.pgvector;

import com.haozgpt.vector.core.exception.VectorStoreErrorCode;
import com.haozgpt.vector.core.exception.VectorStoreException;
import com.haozgpt.vector.core.model.VectorRecord;
import com.haozgpt.vector.core.model.VectorSearchHit;
import com.haozgpt.vector.core.model.VectorSearchRequest;
import com.haozgpt.vector.core.port.VectorStore;
import java.util.List;
import java.util.Objects;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

public final class PgVectorStore implements VectorStore {

    private static final String UPSERT_SQL =
            """
            INSERT INTO vector_record (
                namespace,
                scope_id,
                record_id,
                index_version,
                embedding_model_config_id,
                embedding
            )
            VALUES (?, ?, ?, ?, ?, CAST(? AS vector))
            ON CONFLICT (namespace, scope_id, index_version, record_id)
            DO UPDATE SET
                embedding_model_config_id = EXCLUDED.embedding_model_config_id,
                embedding = EXCLUDED.embedding,
                updated_at = CURRENT_TIMESTAMP
            """;
    private static final String DELETE_VERSION_SQL =
            """
            DELETE FROM vector_record
            WHERE namespace = ?
              AND scope_id = ?
              AND index_version = ?
            """;
    private static final String SEARCH_SQL =
            """
            SELECT record_id,
                   embedding <=> CAST(? AS vector) AS distance,
                   1 - (embedding <=> CAST(? AS vector)) AS similarity
            FROM vector_record
            WHERE namespace = ?
              AND scope_id = ?
              AND index_version = ?
              AND (
                  CAST(? AS BIGINT[]) IS NULL
                  OR record_id = ANY(CAST(? AS BIGINT[]))
              )
            ORDER BY embedding <=> CAST(? AS vector), record_id
            LIMIT ?
            """;

    private final JdbcTemplate jdbcTemplate;
    private final int dimension;

    /**
     * 创建基于当前业务数据库的 pgvector 适配器。
     *
     * @param jdbcTemplate Spring JDBC 模板
     * @param dimension 部署级向量维度
     */
    public PgVectorStore(JdbcTemplate jdbcTemplate, int dimension) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "JDBC 模板不能为空");
        if (dimension <= 0) {
            throw new IllegalArgumentException("向量维度必须为正整数");
        }
        this.dimension = dimension;
    }

    /**
     * 返回当前 pgvector 列使用的向量维度。
     *
     * @return 向量维度
     */
    @Override
    public int dimension() {
        return dimension;
    }

    /**
     * 批量写入向量，并用联合主键保证重试幂等。
     *
     * @param records 待写入记录
     */
    @Override
    public void upsert(List<VectorRecord> records) {
        if (records == null) {
            throw invalidRequest();
        }
        if (records.stream().anyMatch(Objects::isNull)) {
            throw invalidRequest();
        }
        List<VectorRecord> immutableRecords = List.copyOf(records);
        if (immutableRecords.isEmpty()) {
            return;
        }
        if (immutableRecords.stream().anyMatch(record -> record.vector().size() != dimension)) {
            throw invalidRequest();
        }
        try {
            jdbcTemplate.batchUpdate(
                    UPSERT_SQL,
                    immutableRecords,
                    immutableRecords.size(),
                    (statement, record) -> {
                        statement.setString(1, record.namespace());
                        statement.setLong(2, record.scopeId());
                        statement.setLong(3, record.recordId());
                        statement.setLong(4, record.indexVersion());
                        statement.setLong(5, record.embeddingModelConfigId());
                        statement.setString(6, vectorLiteral(record.vector()));
                    });
        } catch (DataAccessException exception) {
            throw unavailable(exception);
        }
    }

    /**
     * 删除指定版本，其他范围和版本保持不变。
     *
     * @param namespace 命名空间
     * @param scopeId 范围主键
     * @param indexVersion 索引版本
     */
    @Override
    public void deleteVersion(String namespace, long scopeId, long indexVersion) {
        String requiredNamespace = requiredNamespace(namespace);
        if (scopeId <= 0 || indexVersion <= 0) {
            throw invalidRequest();
        }
        try {
            jdbcTemplate.update(
                    DELETE_VERSION_SQL,
                    requiredNamespace,
                    scopeId,
                    indexVersion);
        } catch (DataAccessException exception) {
            throw unavailable(exception);
        }
    }

    /**
     * 跨版本删除指定范围内的向量记录，其他文档记录保持不变。
     *
     * @param namespace 命名空间
     * @param scopeId 范围主键
     * @param recordIds 记录主键
     */
    @Override
    public void deleteRecords(String namespace, long scopeId, List<Long> recordIds) {
        String requiredNamespace = requiredNamespace(namespace);
        if (scopeId <= 0
                || recordIds == null
                || recordIds.stream().anyMatch(recordId -> recordId == null || recordId <= 0)) {
            throw invalidRequest();
        }
        List<Long> distinctRecordIds = recordIds.stream().distinct().toList();
        if (distinctRecordIds.isEmpty()) {
            return;
        }
        String placeholders = String.join(
                ",",
                java.util.Collections.nCopies(distinctRecordIds.size(), "?"));
        Object[] arguments = new Object[distinctRecordIds.size() + 2];
        arguments[0] = requiredNamespace;
        arguments[1] = scopeId;
        for (int index = 0; index < distinctRecordIds.size(); index++) {
            arguments[index + 2] = distinctRecordIds.get(index);
        }
        try {
            jdbcTemplate.update(
                    """
                    DELETE FROM vector_record
                    WHERE namespace = ?
                      AND scope_id = ?
                      AND record_id IN (%s)
                    """
                            .formatted(placeholders),
                    arguments);
        } catch (DataAccessException exception) {
            throw unavailable(exception);
        }
    }

    /**
     * 使用 pgvector 余弦距离查询指定范围和版本。
     *
     * @param request 检索请求
     * @return 距离升序且记录主键稳定排序的命中
     */
    @Override
    public List<VectorSearchHit> search(VectorSearchRequest request) {
        if (request == null) {
            throw invalidRequest();
        }
        if (request.queryVector().size() != dimension) {
            throw invalidRequest();
        }
        if (request.allowedRecordIds() != null && request.allowedRecordIds().isEmpty()) {
            return List.of();
        }
        String queryVector = vectorLiteral(request.queryVector());
        String allowedRecordIds = recordIdArrayLiteral(request.allowedRecordIds());
        try {
            return List.copyOf(jdbcTemplate.query(
                    SEARCH_SQL,
                    (resultSet, rowNumber) -> new VectorSearchHit(
                            resultSet.getLong("record_id"),
                            resultSet.getDouble("distance"),
                            resultSet.getDouble("similarity")),
                    queryVector,
                    queryVector,
                    request.namespace(),
                    request.scopeId(),
                    request.indexVersion(),
                    allowedRecordIds,
                    allowedRecordIds,
                    queryVector,
                    request.limit()));
        } catch (DataAccessException exception) {
            throw unavailable(exception);
        }
    }

    /**
     * 将向量转换为 PostgreSQL vector 可接受的字面量。
     *
     * @param vector 平台向量
     * @return vector 字面量
     */
    private String vectorLiteral(List<Double> vector) {
        return vector.toString().replace(" ", "");
    }

    /**
     * 将可选记录主键转换为 PostgreSQL bigint 数组字面量。
     *
     * @param recordIds 可选记录主键
     * @return 数组字面量；未限制时返回空值
     */
    private String recordIdArrayLiteral(List<Long> recordIds) {
        if (recordIds == null) {
            return null;
        }
        return recordIds.stream()
                .map(String::valueOf)
                .collect(java.util.stream.Collectors.joining(",", "{", "}"));
    }

    /**
     * 校验命名空间符合数据库字段边界。
     *
     * @param value 命名空间
     * @return 去除首尾空白的命名空间
     */
    private String requiredNamespace(String value) {
        if (value == null || value.isBlank() || value.trim().length() > 32) {
            throw invalidRequest();
        }
        return value.trim();
    }

    /**
     * 创建统一非法请求异常。
     *
     * @return 非法请求异常
     */
    private VectorStoreException invalidRequest() {
        return new VectorStoreException(VectorStoreErrorCode.INVALID_REQUEST);
    }

    /**
     * 将数据库访问失败映射为稳定向量存储异常。
     *
     * @param cause 底层数据库异常
     * @return 向量存储不可用异常
     */
    private VectorStoreException unavailable(Throwable cause) {
        return new VectorStoreException(VectorStoreErrorCode.UNAVAILABLE, cause);
    }
}
