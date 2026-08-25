package com.haozgpt.module.system.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.haozgpt.storage.core.port.ObjectStorage;
import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.ObjectMapper;

@ExtendWith(MockitoExtension.class)
class SystemArchiveReferenceGuardTest {

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    static {
        POSTGRES.start();
    }

    @Mock
    private ObjectStorage objectStorage;

    private JdbcClient jdbcClient;
    private ObjectMapper objectMapper;
    private Map<String, byte[]> objects;
    private SystemArchiveReferenceGuard guard;

    /**
     * 每项测试前重建归档引用守卫所需最小真实表。
     */
    @BeforeEach
    void resetDatabase() throws Exception {
        DataSource dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(),
                POSTGRES.getPassword());
        jdbcClient = JdbcClient.create(dataSource);
        jdbcClient.sql(
                        """
                        DROP TABLE IF EXISTS sys_archive_item,
                            sys_archive_batch, sys_archive_policy,
                            sys_open_api_access_log
                        """)
                .update();
        jdbcClient.sql(
                        """
                        CREATE TABLE sys_open_api_access_log (
                            id BIGINT PRIMARY KEY,
                            run_id BIGINT
                        );
                        CREATE TABLE sys_archive_policy (
                            id BIGINT PRIMARY KEY,
                            archive_bucket VARCHAR(128) NOT NULL
                        );
                        CREATE TABLE sys_archive_batch (
                            id BIGINT PRIMARY KEY,
                            policy_id BIGINT NOT NULL,
                            status VARCHAR(20) NOT NULL,
                            manifest_bucket VARCHAR(128),
                            manifest_object_key VARCHAR(512),
                            manifest_hash CHAR(64),
                            verified_at TIMESTAMPTZ
                        );
                        CREATE TABLE sys_archive_item (
                            id BIGINT PRIMARY KEY,
                            batch_id BIGINT NOT NULL,
                            resource_type VARCHAR(64) NOT NULL,
                            resource_id VARCHAR(128) NOT NULL,
                            archive_object_key VARCHAR(512) NOT NULL,
                            payload_hash CHAR(64) NOT NULL,
                            payload_size BIGINT NOT NULL
                        )
                        """)
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO sys_archive_policy (id, archive_bucket)
                        VALUES (1, 'archive-bucket');
                        INSERT INTO sys_archive_batch (
                            id, policy_id, status, manifest_bucket,
                            manifest_object_key, manifest_hash, verified_at
                        )
                        VALUES (
                            1, 1, 'SUCCEEDED', 'archive-bucket',
                            'archive/1/manifest.json', REPEAT('a', 64),
                            '2026-08-21T00:00:00Z'
                        )
                        """)
                .update();
        objectMapper = new ObjectMapper();
        objects = new HashMap<>();
        when(objectStorage.open(anyString(), anyString()))
                .thenAnswer(invocation -> new ByteArrayInputStream(
                        objects.get(invocation.getArgument(1))));
        guard = new SystemArchiveReferenceGuard(
                jdbcClient,
                objectStorage,
                objectMapper);
    }

    /**
     * 验证冷存储 Agent 子资源会阻止删除其会话父资源。
     */
    @Test
    void detectsArchivedAgentConversationReferences() throws Exception {
        saveArchiveItem(
                11L,
                "AGENT_MESSAGE",
                "501",
                "archive/1/items/message.json",
                """
                {"id":501,"conversation_id":31}
                """);

        assertThat(guard.hasExternalReferences(
                "AGENT_CONVERSATION",
                "31")).isTrue();
        assertThat(guard.hasExternalReferences(
                "AGENT_CONVERSATION",
                "32")).isFalse();
    }

    /**
     * 验证冷存储投递会阻止删除其 Webhook 订阅。
     */
    @Test
    void detectsArchivedWebhookSubscriptionReferences() throws Exception {
        saveArchiveItem(
                12L,
                "WEBHOOK_DELIVERY",
                "601",
                "archive/1/items/webhook.json",
                """
                {"id":601,"subscription_id":11}
                """);

        assertThat(guard.hasExternalReferences(
                "WEBHOOK_SUBSCRIPTION",
                "11")).isTrue();
        assertThat(guard.hasExternalReferences(
                "WEBHOOK_SUBSCRIPTION",
                "12")).isFalse();
    }

    /**
     * 保存一条带版本 Envelope 的归档项。
     */
    private void saveArchiveItem(
            long itemId,
            String resourceType,
            String resourceId,
            String objectKey,
            String payloadJson) throws Exception {
        byte[] body = objectMapper.writeValueAsBytes(Map.of(
                "formatVersion", 1,
                "resourceType", resourceType,
                "resourceId", resourceId,
                "restoreOrder", 10,
                "occurredAt", "2026-08-20T00:00:00Z",
                "payloadJson", payloadJson));
        objects.put(objectKey, body);
        jdbcClient.sql(
                        """
                        INSERT INTO sys_archive_item (
                            id, batch_id, resource_type, resource_id,
                            archive_object_key, payload_hash, payload_size
                        )
                        VALUES (
                            :itemId, 1, :resourceType, :resourceId,
                            :objectKey, :payloadHash, :payloadSize
                        )
                        """)
                .param("itemId", itemId)
                .param("resourceType", resourceType)
                .param("resourceId", resourceId)
                .param("objectKey", objectKey)
                .param("payloadHash", sha256(body))
                .param("payloadSize", body.length)
                .update();
    }

    /**
     * 计算 SHA-256 小写十六进制摘要。
     */
    private String sha256(byte[] body) throws Exception {
        return java.util.HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(body));
    }
}
