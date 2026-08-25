package com.haozgpt.vector;

import static org.assertj.core.api.Assertions.assertThat;

import com.haozgpt.vector.adapter.pgvector.PgVectorStore;
import com.haozgpt.vector.core.model.VectorRecord;
import com.haozgpt.vector.core.model.VectorSearchRequest;
import com.haozgpt.vector.core.port.VectorStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class PgVectorStoreIntegrationTest {

    private static final String PGVECTOR_IMAGE = "pgvector/pgvector:0.8.6-pg17";
    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse(PGVECTOR_IMAGE));

    static {
        POSTGRES.start();
    }

    private JdbcTemplate jdbcTemplate;
    private VectorStore vectorStore;

    /**
     * 每个测试前创建干净的 pgvector 记录表。
     */
    @BeforeEach
    void resetDatabase() {
        DataSource dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(),
                POSTGRES.getPassword());
        jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS vector");
        jdbcTemplate.execute("DROP TABLE IF EXISTS vector_record");
        jdbcTemplate.execute(
                """
                CREATE TABLE vector_record (
                    namespace VARCHAR(32) NOT NULL,
                    scope_id BIGINT NOT NULL,
                    record_id BIGINT NOT NULL,
                    index_version BIGINT NOT NULL,
                    embedding_model_config_id BIGINT NOT NULL,
                    embedding VECTOR(1024) NOT NULL,
                    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    PRIMARY KEY (namespace, scope_id, index_version, record_id)
                )
                """);
        vectorStore = new PgVectorStore(jdbcTemplate, 1024);
    }

    /**
     * 验证批量写入可重复执行，并按同一业务键更新已有向量。
     */
    @Test
    void upsertsBatchIdempotently() {
        vectorStore.upsert(List.of(
                record(10L, 1L, unitVector(0)),
                record(11L, 1L, unitVector(1))));
        vectorStore.upsert(List.of(record(10L, 1L, unitVector(2))));

        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM vector_record",
                Integer.class);
        Integer updatedAxis = jdbcTemplate.queryForObject(
                """
                SELECT CASE WHEN embedding = CAST(? AS vector) THEN 1 ELSE 0 END
                FROM vector_record
                WHERE namespace = 'KNOWLEDGE'
                  AND scope_id = 7
                  AND index_version = 1
                  AND record_id = 10
                """,
                Integer.class,
                vectorLiteral(unitVector(2)));

        assertThat(count).isEqualTo(2);
        assertThat(updatedAxis).isEqualTo(1);
    }

    /**
     * 验证删除操作只影响指定命名空间、范围和索引版本。
     */
    @Test
    void deletesOnlyRequestedVersion() {
        vectorStore.upsert(List.of(
                record(10L, 1L, unitVector(0)),
                record(11L, 2L, unitVector(1)),
                new VectorRecord(
                        "KNOWLEDGE",
                        8L,
                        12L,
                        1L,
                        3L,
                        unitVector(2))));

        vectorStore.deleteVersion("KNOWLEDGE", 7L, 1L);

        List<String> remaining = jdbcTemplate.queryForList(
                """
                SELECT scope_id || ':' || index_version || ':' || record_id
                FROM vector_record
                ORDER BY scope_id, index_version, record_id
                """,
                String.class);
        assertThat(remaining).containsExactly("7:2:11", "8:1:12");
    }

    /**
     * 验证按记录主键删除会跨版本清理目标文档向量，并保留同范围其他记录。
     */
    @Test
    void deletesOnlyRequestedRecordsAcrossVersions() {
        vectorStore.upsert(List.of(
                record(10L, 1L, unitVector(0)),
                record(10L, 2L, unitVector(1)),
                record(11L, 2L, unitVector(2)),
                new VectorRecord(
                        "KNOWLEDGE",
                        8L,
                        10L,
                        1L,
                        3L,
                        unitVector(3))));

        vectorStore.deleteRecords("KNOWLEDGE", 7L, List.of(10L));

        List<String> remaining = jdbcTemplate.queryForList(
                """
                SELECT scope_id || ':' || index_version || ':' || record_id
                FROM vector_record
                ORDER BY scope_id, index_version, record_id
                """,
                String.class);
        assertThat(remaining).containsExactly("7:2:11", "8:1:10");
    }

    /**
     * 验证余弦检索按相似度排序，并隔离其他范围和版本。
     */
    @Test
    void searchesNearestVectorsWithinScopeAndVersion() {
        List<Double> diagonal = unitVector(0);
        diagonal.set(1, 1.0D);
        vectorStore.upsert(List.of(
                record(10L, 1L, unitVector(0)),
                record(11L, 1L, diagonal),
                record(12L, 2L, unitVector(0)),
                new VectorRecord(
                        "KNOWLEDGE",
                        8L,
                        13L,
                        1L,
                        3L,
                        unitVector(0))));

        var hits = vectorStore.search(new VectorSearchRequest(
                "KNOWLEDGE",
                7L,
                1L,
                unitVector(0),
                10));

        assertThat(hits).extracting(hit -> hit.recordId()).containsExactly(10L, 11L);
        assertThat(hits.get(0).distance()).isEqualTo(0.0D);
        assertThat(hits.get(0).similarity()).isEqualTo(1.0D);
        assertThat(hits.get(1).similarity()).isBetween(0.70D, 0.71D);
    }

    /**
     * 验证语义检索会在向量查询阶段限制允许的业务记录。
     */
    @Test
    void searchesOnlyAllowedRecordIds() {
        vectorStore.upsert(List.of(
                record(10L, 1L, unitVector(0)),
                record(11L, 1L, unitVector(1)),
                record(12L, 1L, unitVector(2))));

        var hits = vectorStore.search(new VectorSearchRequest(
                "KNOWLEDGE",
                7L,
                1L,
                unitVector(0),
                10,
                List.of(11L, 12L)));

        assertThat(hits)
                .extracting(hit -> hit.recordId())
                .containsExactly(11L, 12L);
    }

    /**
     * 创建固定知识库范围内的测试向量记录。
     *
     * @param recordId 记录主键
     * @param indexVersion 索引版本
     * @param vector 向量
     * @return 向量记录
     */
    private VectorRecord record(long recordId, long indexVersion, List<Double> vector) {
        return new VectorRecord(
                "KNOWLEDGE",
                7L,
                recordId,
                indexVersion,
                3L,
                vector);
    }

    /**
     * 创建指定坐标为一的 1024 维单位向量。
     *
     * @param axis 非零坐标
     * @return 单位向量
     */
    private List<Double> unitVector(int axis) {
        List<Double> vector = new ArrayList<>(Collections.nCopies(1024, 0.0D));
        vector.set(axis, 1.0D);
        return vector;
    }

    /**
     * 将测试向量转换为 PostgreSQL vector 字面量。
     *
     * @param vector 测试向量
     * @return vector 字面量
     */
    private String vectorLiteral(List<Double> vector) {
        return vector.toString().replace(" ", "");
    }
}
