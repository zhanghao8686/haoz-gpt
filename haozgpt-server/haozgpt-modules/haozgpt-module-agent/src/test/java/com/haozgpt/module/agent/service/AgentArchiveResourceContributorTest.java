package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.haozgpt.module.system.api.ArchiveResourceContributor.ArchiveResourceReference;
import com.haozgpt.module.system.api.ArchiveResourceContributor.ArchiveSelection;
import com.haozgpt.module.system.api.ArchiveResourceContributor.PurgeResult;
import com.haozgpt.module.system.api.ArchiveResourceContributor.RestoreResult;
import java.time.Instant;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

class AgentArchiveResourceContributorTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    static {
        POSTGRES.start();
    }

    private JdbcClient jdbcClient;
    private AgentArchiveResourceContributor contributor;

    /**
     * 每项测试前重建 Agent 三类归档资源及关联事实的最小真实表。
     */
    @BeforeEach
    void resetDatabase() {
        DataSource dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(),
                POSTGRES.getPassword());
        jdbcClient = JdbcClient.create(dataSource);
        jdbcClient.sql(
                        """
                        DROP TABLE IF EXISTS agent_quality_task,
                            agent_evaluation_result,
                            agent_channel_reply_delivery,
                            agent_message_feedback,
                            agent_message_attachment,
                            agent_tool_call,
                            agent_run_knowledge_usage,
                            agent_run_node,
                            agent_message,
                            agent_run
                        """)
                .update();
        createSchema();
        contributor = new AgentArchiveResourceContributor(
                jdbcClient,
                (resourceType, resourceId) ->
                        "4".equals(resourceId));
    }

    /**
     * 验证运行连同自有节点和知识使用事实归档，并排除仍有引用的运行。
     */
    @Test
    void archivesRunBundleAndRejectsReferencedRuns() {
        seedRuns();

        var exported = contributor.export(new ArchiveSelection(
                "AGENT_RUN",
                Instant.parse("2026-08-01T00:00:00Z"),
                100));

        assertThat(exported).singleElement()
                .satisfies(payload -> {
                    assertThat(payload.resourceId()).isEqualTo("1");
                    assertThat(payload.restoreOrder()).isEqualTo(10);
                    assertThat(payload.payloadJson())
                            .contains("\"node_id\": \"llm\"")
                            .contains("\"knowledge_base_id\": 9");
                });
        var payload = exported.getFirst();
        assertThat(contributor.purge(
                        payload.resourceType(),
                        payload.resourceId(),
                        payload.payloadJson()))
                .isEqualTo(PurgeResult.PURGED);
        assertThat(count("agent_run", 1)).isZero();
        assertThat(count("agent_run_node", 101)).isZero();

        assertThat(contributor.restore(
                        payload.resourceType(),
                        payload.resourceId(),
                        payload.payloadJson()))
                .isEqualTo(RestoreResult.RESTORED);
        assertThat(contributor.restore(
                        payload.resourceType(),
                        payload.resourceId(),
                        payload.payloadJson()))
                .isEqualTo(RestoreResult.IDEMPOTENT);
        assertThat(count("agent_run", 1)).isEqualTo(1);
        assertThat(count("agent_run_node", 101)).isEqualTo(1);
        assertThat(count("agent_run_knowledge_usage", 201)).isEqualTo(1);
    }

    /**
     * 验证只归档无附件且无其他引用的消息。
     */
    @Test
    void archivesOnlyMessagesWithoutAttachmentsOrReferences() {
        jdbcClient.sql(
                        """
                        INSERT INTO agent_message (
                            id, run_id, content, created_at
                        )
                        OVERRIDING SYSTEM VALUE
                        VALUES
                            (41, NULL, 'old-message',
                             '2026-07-01T00:00:00Z'),
                            (42, NULL, 'feedback-message',
                             '2026-07-01T00:00:00Z'),
                            (43, NULL, 'plain-message',
                             '2026-07-01T00:00:00Z')
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO agent_message_attachment (
                            id, message_id, object_key
                        )
                        OVERRIDING SYSTEM VALUE
                        VALUES (401, 41, 'audio/41.mp3')
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO agent_message_feedback (message_id)
                        VALUES (42)
                        """)
                .update();

        var exported = contributor.export(new ArchiveSelection(
                "AGENT_MESSAGE",
                Instant.parse("2026-08-01T00:00:00Z"),
                100));

        assertThat(exported).singleElement()
                .satisfies(payload -> {
                    assertThat(payload.resourceId()).isEqualTo("43");
                    assertThat(payload.restoreOrder()).isEqualTo(20);
                    assertThat(payload.payloadJson())
                            .contains("\"content\": \"plain-message\"")
                            .doesNotContain("\"attachments\"");
                });
        var payload = exported.getFirst();
        assertThat(contributor.purge(
                        payload.resourceType(),
                        payload.resourceId(),
                        payload.payloadJson()))
                .isEqualTo(PurgeResult.PURGED);
        assertThat(count("agent_message_attachment", 401)).isEqualTo(1);
        assertThat(contributor.restore(
                        payload.resourceType(),
                        payload.resourceId(),
                        payload.payloadJson()))
                .isEqualTo(RestoreResult.RESTORED);
        assertThat(count("agent_message", 43)).isEqualTo(1);
    }

    /**
     * 验证工具调用只归档终态记录且恢复不覆盖不同内容。
     */
    @Test
    void archivesTerminalToolCallsAndStopsOnConflict() {
        jdbcClient.sql(
                        """
                        INSERT INTO agent_run (
                            id, status, started_at, completed_at
                        )
                        OVERRIDING SYSTEM VALUE
                        VALUES (
                            5, 'SUCCEEDED',
                            '2026-08-15T00:00:00Z',
                            '2026-07-01T00:00:00Z'
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO agent_tool_call (
                            id, run_id, call_status, completed_at, created_at
                        )
                        OVERRIDING SYSTEM VALUE
                        VALUES
                            (
                                51, 5, 'SUCCEEDED',
                                '2026-07-02T00:00:00Z',
                                '2026-08-15T00:00:00Z'
                            ),
                            (
                                52, 5, 'RUNNING', NULL,
                                '2026-07-01T00:00:00Z'
                            )
                        """)
                .update();

        var exported = contributor.export(new ArchiveSelection(
                "AGENT_TOOL_CALL",
                Instant.parse("2026-08-01T00:00:00Z"),
                100));

        assertThat(exported).singleElement()
                .satisfies(payload -> {
                    assertThat(payload.resourceId()).isEqualTo("51");
                    assertThat(payload.occurredAt()).isEqualTo(
                            Instant.parse("2026-07-02T00:00:00Z"));
                    assertThat(contributor.parentResources(
                            payload.resourceType(),
                            payload.payloadJson())).containsExactly(
                                    new ArchiveResourceReference(
                                            "AGENT_RUN",
                                            "5"));
                });
        var payload = exported.getFirst();
        assertThat(contributor.purge(
                        payload.resourceType(),
                        payload.resourceId(),
                        payload.payloadJson()))
                .isEqualTo(PurgeResult.PURGED);
        assertThat(contributor.restore(
                        payload.resourceType(),
                        payload.resourceId(),
                        payload.payloadJson()))
                .isEqualTo(RestoreResult.RESTORED);
        jdbcClient.sql(
                        """
                        UPDATE agent_tool_call
                        SET call_status = 'FAILED'
                        WHERE id = 51
                        """)
                .update();

        assertThat(contributor.restore(
                        payload.resourceType(),
                        payload.resourceId(),
                        payload.payloadJson()))
                .isEqualTo(RestoreResult.CONFLICT);
        assertThat(jdbcClient.sql(
                        """
                        SELECT call_status
                        FROM agent_tool_call
                        WHERE id = 51
                        """)
                .query(String.class)
                .single()).isEqualTo("FAILED");
    }

    /**
     * 验证运行优先使用完成时间，消息显式声明父运行依赖。
     */
    @Test
    void usesCompletionTimeAndDeclaresParentRunForMessages() {
        jdbcClient.sql(
                        """
                        INSERT INTO agent_run (
                            id, status, started_at, completed_at
                        )
                        OVERRIDING SYSTEM VALUE
                        VALUES (
                            6, 'SUCCEEDED',
                            '2026-08-15T00:00:00Z',
                            '2026-07-03T00:00:00Z'
                        )
                        """)
                .update();
        var runs = contributor.export(new ArchiveSelection(
                "AGENT_RUN",
                Instant.parse("2026-08-01T00:00:00Z"),
                100));
        jdbcClient.sql(
                        """
                        INSERT INTO agent_message (
                            id, run_id, content, created_at
                        )
                        OVERRIDING SYSTEM VALUE
                        VALUES (
                            61, 6, 'dependent-message',
                            '2026-07-04T00:00:00Z'
                        )
                        """)
                .update();
        var messages = contributor.export(new ArchiveSelection(
                "AGENT_MESSAGE",
                Instant.parse("2026-08-01T00:00:00Z"),
                100));

        assertThat(runs).singleElement()
                .satisfies(payload -> {
                    assertThat(payload.resourceId()).isEqualTo("6");
                    assertThat(payload.occurredAt()).isEqualTo(
                            Instant.parse("2026-07-03T00:00:00Z"));
                });
        assertThat(messages).singleElement()
                .satisfies(payload -> assertThat(
                        contributor.parentResources(
                                payload.resourceType(),
                                payload.payloadJson()))
                        .containsExactly(new ArchiveResourceReference(
                                "AGENT_RUN",
                                "6")));
    }

    /**
     * 验证消息和运行显式声明未归档会话父资源。
     */
    @Test
    void declaresConversationAsParentResource() {
        assertThat(contributor.parentResources(
                        "AGENT_MESSAGE",
                        """
                        {"id":61,"conversation_id":31,"run_id":6}
                        """))
                .containsExactly(
                        new ArchiveResourceReference(
                                "AGENT_CONVERSATION",
                                "31"),
                        new ArchiveResourceReference(
                                "AGENT_RUN",
                                "6"));
        assertThat(contributor.parentResources(
                        "AGENT_RUN",
                        """
                        {"run":{"id":6,"conversation_id":31},"nodes":[]}
                        """))
                .containsExactly(new ArchiveResourceReference(
                        "AGENT_CONVERSATION",
                        "31"));
    }

    /**
     * 创建测试所需的最小外键与级联关系。
     */
    private void createSchema() {
        jdbcClient.sql(
                        """
                        CREATE TABLE agent_run (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            status VARCHAR(16) NOT NULL,
                            started_at TIMESTAMPTZ NOT NULL,
                            completed_at TIMESTAMPTZ
                        );
                        CREATE TABLE agent_message (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            run_id BIGINT REFERENCES agent_run(id)
                                ON DELETE SET NULL,
                            content TEXT NOT NULL,
                            created_at TIMESTAMPTZ NOT NULL
                        );
                        CREATE TABLE agent_run_node (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            run_id BIGINT NOT NULL REFERENCES agent_run(id)
                                ON DELETE CASCADE,
                            node_id VARCHAR(100) NOT NULL
                        );
                        CREATE TABLE agent_run_knowledge_usage (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            run_id BIGINT NOT NULL REFERENCES agent_run(id)
                                ON DELETE CASCADE,
                            knowledge_base_id BIGINT NOT NULL
                        );
                        CREATE TABLE agent_tool_call (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            run_id BIGINT NOT NULL REFERENCES agent_run(id)
                                ON DELETE CASCADE,
                            call_status VARCHAR(20) NOT NULL,
                            completed_at TIMESTAMPTZ,
                            created_at TIMESTAMPTZ NOT NULL
                        );
                        CREATE TABLE agent_message_attachment (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            message_id BIGINT NOT NULL
                                REFERENCES agent_message(id)
                                ON DELETE CASCADE,
                            object_key VARCHAR(512) NOT NULL
                        );
                        CREATE TABLE agent_message_feedback (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            message_id BIGINT NOT NULL
                                REFERENCES agent_message(id)
                                ON DELETE RESTRICT
                        );
                        CREATE TABLE agent_channel_reply_delivery (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            run_id BIGINT NOT NULL REFERENCES agent_run(id)
                                ON DELETE RESTRICT,
                            message_id BIGINT REFERENCES agent_message(id)
                                ON DELETE RESTRICT
                        );
                        CREATE TABLE agent_evaluation_result (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            agent_run_id BIGINT REFERENCES agent_run(id)
                                ON DELETE SET NULL
                        );
                        CREATE TABLE agent_quality_task (
                            id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                            source_type VARCHAR(24) NOT NULL,
                            source_id BIGINT
                        )
                        """)
                .update();
    }

    /**
     * 准备可归档、同模块引用阻断和跨模块引用阻断的运行。
     */
    private void seedRuns() {
        jdbcClient.sql(
                        """
                        INSERT INTO agent_run (
                            id, status, started_at, completed_at
                        )
                        OVERRIDING SYSTEM VALUE
                        VALUES
                            (
                                1, 'SUCCEEDED',
                                '2026-06-30T00:00:00Z',
                                '2026-07-01T00:00:00Z'
                            ),
                            (
                                2, 'FAILED',
                                '2026-06-30T00:00:00Z',
                                '2026-07-01T00:00:00Z'
                            ),
                            (
                                3, 'RUNNING',
                                '2026-07-01T00:00:00Z', NULL
                            ),
                            (
                                4, 'SUCCEEDED',
                                '2026-06-30T00:00:00Z',
                                '2026-07-01T00:00:00Z'
                            ),
                            (
                                5, 'SUCCEEDED',
                                '2026-06-30T00:00:00Z',
                                '2026-07-01T00:00:00Z'
                            )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO agent_run_node (id, run_id, node_id)
                        OVERRIDING SYSTEM VALUE
                        VALUES (101, 1, 'llm')
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO agent_run_knowledge_usage (
                            id, run_id, knowledge_base_id
                        )
                        OVERRIDING SYSTEM VALUE
                        VALUES (201, 1, 9)
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO agent_message (
                            id, run_id, content, created_at
                        )
                        OVERRIDING SYSTEM VALUE
                        VALUES (
                            21, 2, 'still-referenced',
                            '2026-07-01T00:00:00Z'
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO agent_quality_task (
                            source_type, source_id
                        )
                        VALUES ('AGENT_RUN', 5)
                        """)
                .update();
    }

    /**
     * 查询固定测试表中的目标主键数量。
     *
     * @param tableName 固定测试表名
     * @param id 记录主键
     * @return 记录数量
     */
    private long count(String tableName, long id) {
        return jdbcClient.sql(
                        "SELECT COUNT(*) FROM " + tableName + " WHERE id = :id")
                .param("id", id)
                .query(Long.class)
                .single();
    }
}
