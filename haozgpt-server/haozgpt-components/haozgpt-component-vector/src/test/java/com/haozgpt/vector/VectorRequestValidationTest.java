package com.haozgpt.vector;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haozgpt.vector.core.exception.VectorStoreErrorCode;
import com.haozgpt.vector.core.exception.VectorStoreException;
import com.haozgpt.vector.core.model.VectorRecord;
import com.haozgpt.vector.core.model.VectorSearchRequest;
import com.haozgpt.vector.adapter.pgvector.PgVectorStore;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class VectorRequestValidationTest {

    /**
     * 验证向量记录拒绝非有限数坐标。
     */
    @Test
    void rejectsInvalidRecordVector() {
        List<Double> nonFiniteVector = validVector();
        nonFiniteVector.set(0, Double.NaN);

        assertThatThrownBy(() -> new VectorRecord(
                        "KNOWLEDGE",
                        1L,
                        10L,
                        2L,
                        3L,
                        nonFiniteVector))
                .isInstanceOfSatisfying(
                        VectorStoreException.class,
                        exception -> org.assertj.core.api.Assertions.assertThat(exception.code())
                                .isEqualTo(VectorStoreErrorCode.INVALID_REQUEST));
    }

    /**
     * 验证 pgvector 适配器拒绝与部署维度不一致的向量。
     */
    @Test
    void rejectsConfiguredDimensionMismatch() {
        PgVectorStore vectorStore = new PgVectorStore(new JdbcTemplate(), 3);

        assertThatThrownBy(() -> vectorStore.upsert(List.of(new VectorRecord(
                        "KNOWLEDGE",
                        1L,
                        10L,
                        2L,
                        3L,
                        List.of(0.1D)))))
                .isInstanceOfSatisfying(
                        VectorStoreException.class,
                        exception -> org.assertj.core.api.Assertions.assertThat(exception.code())
                                .isEqualTo(VectorStoreErrorCode.INVALID_REQUEST));
    }

    /**
     * 验证检索请求拒绝空命名空间和非正候选数量。
     */
    @Test
    void rejectsInvalidSearchScope() {
        assertThatThrownBy(() -> new VectorSearchRequest(
                        " ",
                        1L,
                        2L,
                        validVector(),
                        10))
                .isInstanceOf(VectorStoreException.class);

        assertThatThrownBy(() -> new VectorSearchRequest(
                        "KNOWLEDGE",
                        1L,
                        2L,
                        validVector(),
                        0))
                .isInstanceOf(VectorStoreException.class);
    }

    /**
     * 验证向量检索过滤记录不能包含空值或非正主键。
     */
    @Test
    void rejectsInvalidAllowedRecordIds() {
        assertThatThrownBy(() -> new VectorSearchRequest(
                        "KNOWLEDGE",
                        1L,
                        2L,
                        validVector(),
                        10,
                        List.of(0L)))
                .isInstanceOf(VectorStoreException.class);
    }

    /**
     * 验证批量写入列表中的空记录返回稳定非法请求错误。
     */
    @Test
    void rejectsNullRecordInBatch() {
        List<VectorRecord> records = new ArrayList<>();
        records.add(null);

        assertThatThrownBy(() -> new PgVectorStore(new JdbcTemplate(), 1024).upsert(records))
                .isInstanceOfSatisfying(
                        VectorStoreException.class,
                        exception -> org.assertj.core.api.Assertions.assertThat(exception.code())
                                .isEqualTo(VectorStoreErrorCode.INVALID_REQUEST));
    }

    /**
     * 创建可供校验使用的 1024 维零向量。
     *
     * @return 可修改的向量列表
     */
    private List<Double> validVector() {
        return new java.util.ArrayList<>(java.util.Collections.nCopies(1024, 0.0D));
    }
}
