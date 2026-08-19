package com.haozgpt.vector;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class VectorMigrationTest {

    private static final String PGVECTOR_IMAGE = "pgvector/pgvector:0.8.6-pg17";
    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse(PGVECTOR_IMAGE));
    private static final Path MIGRATION_DIRECTORY =
            Path.of(System.getProperty("basedir"), "..", "..", "..", "db", "migration")
                    .toAbsolutePath()
                    .normalize();
    private static DataSource dataSource;

    /**
     * 执行系统、知识和向量迁移，准备真实 PostgreSQL 结构。
     */
    @BeforeAll
    static void migrateDatabase() throws Exception {
        POSTGRES.start();
        dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(),
                POSTGRES.getPassword());
        try (Connection connection = dataSource.getConnection()) {
            executeMigration(connection, "V1__create_system_foundation.sql", 3);
            executeMigration(connection, "V2__create_knowledge_processing.sql", 3);
            executeMigration(connection, "V3__create_knowledge_vector_index.sql", 3);
        }
    }

    /**
     * 验证版本表和向量表使用固定维度、约束与 HNSW 余弦索引。
     */
    @Test
    void createsVersionedVectorSchema() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            assertThat(queryColumn(
                            connection,
                            """
                            SELECT table_name
                            FROM information_schema.tables
                            WHERE table_schema = 'public'
                              AND table_name IN ('knowledge_index_version', 'vector_record')
                            """))
                    .containsExactlyInAnyOrder(
                            "knowledge_index_version",
                            "vector_record");

            assertThat(querySingleValue(
                            connection,
                            """
                            SELECT format_type(attribute.atttypid, attribute.atttypmod)
                            FROM pg_attribute attribute
                            JOIN pg_class relation ON relation.oid = attribute.attrelid
                            WHERE relation.relname = 'vector_record'
                              AND attribute.attname = 'embedding'
                            """))
                    .isEqualTo("vector(3)");

            String indexDefinition = querySingleValue(
                    connection,
                    """
                    SELECT indexdef
                    FROM pg_indexes
                    WHERE schemaname = 'public'
                      AND indexname = 'idx_vector_record_embedding_hnsw'
                    """);
            assertThat(indexDefinition)
                    .containsIgnoringCase("USING hnsw")
                    .contains("vector_cosine_ops");
        }
    }

    /**
     * 验证 V3 新增表和每个字段都包含中文注释。
     */
    @Test
    void commentsEveryTableAndColumnInChinese() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            Map<String, String> tableComments = queryPairs(
                    connection,
                    """
                    SELECT relation.relname, obj_description(relation.oid, 'pg_class')
                    FROM pg_class relation
                    JOIN pg_namespace namespace ON namespace.oid = relation.relnamespace
                    WHERE namespace.nspname = 'public'
                      AND relation.relname IN ('knowledge_index_version', 'vector_record')
                    """);
            Map<String, String> columnComments = queryPairs(
                    connection,
                    """
                    SELECT relation.relname || '.' || attribute.attname,
                           col_description(relation.oid, attribute.attnum)
                    FROM pg_class relation
                    JOIN pg_namespace namespace ON namespace.oid = relation.relnamespace
                    JOIN pg_attribute attribute ON attribute.attrelid = relation.oid
                    WHERE namespace.nspname = 'public'
                      AND relation.relname IN ('knowledge_index_version', 'vector_record')
                      AND attribute.attnum > 0
                      AND NOT attribute.attisdropped
                    """);

            assertThat(tableComments).hasSize(2);
            assertThat(tableComments.values()).allMatch(this::containsChinese);
            assertThat(columnComments).hasSize(18);
            assertThat(columnComments.values()).allMatch(this::containsChinese);
        }
    }

    /**
     * 查询 SQL 第一列并返回集合。
     *
     * @param connection 数据库连接
     * @param sql 查询语句
     * @return 第一列集合
     */
    private Set<String> queryColumn(Connection connection, String sql) throws Exception {
        java.util.LinkedHashSet<String> values = new java.util.LinkedHashSet<>();
        try (Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(sql)) {
            while (resultSet.next()) {
                values.add(resultSet.getString(1));
            }
        }
        return values;
    }

    /**
     * 查询 SQL 的单个文本结果。
     *
     * @param connection 数据库连接
     * @param sql 查询语句
     * @return 单个文本结果
     */
    private String querySingleValue(Connection connection, String sql) throws Exception {
        try (Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(sql)) {
            resultSet.next();
            return resultSet.getString(1);
        }
    }

    /**
     * 查询 SQL 前两列并返回映射。
     *
     * @param connection 数据库连接
     * @param sql 查询语句
     * @return 键值映射
     */
    private Map<String, String> queryPairs(Connection connection, String sql) throws Exception {
        Map<String, String> values = new LinkedHashMap<>();
        try (Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(sql)) {
            while (resultSet.next()) {
                values.put(resultSet.getString(1), resultSet.getString(2));
            }
        }
        return values;
    }

    /**
     * 判断文本是否包含中文汉字。
     *
     * @param value 待检查文本
     * @return 包含中文时返回 true
     */
    private boolean containsChinese(String value) {
        return value != null && value.codePoints()
                .anyMatch(codePoint -> codePoint >= 0x4E00 && codePoint <= 0x9FFF);
    }

    /**
     * 使用指定向量维度执行迁移脚本。
     *
     * @param connection 数据库连接
     * @param fileName 迁移文件名
     * @param vectorDimension 向量维度
     */
    private static void executeMigration(
            Connection connection,
            String fileName,
            int vectorDimension) throws Exception {
        String sql = Files.readString(
                        MIGRATION_DIRECTORY.resolve(fileName),
                        StandardCharsets.UTF_8)
                .replace("${vectorDimension}", Integer.toString(vectorDimension));
        ScriptUtils.executeSqlScript(
                connection,
                new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8)));
    }
}
