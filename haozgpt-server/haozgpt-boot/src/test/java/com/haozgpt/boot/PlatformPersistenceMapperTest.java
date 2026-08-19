package com.haozgpt.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.haozgpt.module.agent.repository.entity.AgentConversationEntity;
import com.haozgpt.module.agent.repository.entity.AgentMessageEntity;
import com.haozgpt.module.agent.repository.mapper.AgentConversationMapper;
import com.haozgpt.module.agent.repository.mapper.AgentConversationMapper.PortalConversationRow;
import com.haozgpt.module.agent.repository.mapper.AgentMessageMapper;
import com.haozgpt.module.agent.repository.mapper.AgentUsageMapper;
import com.haozgpt.module.system.repository.entity.SystemUserEntity;
import com.haozgpt.module.system.repository.mapper.SystemUserMapper;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(properties = {
    "haozgpt.security.master-key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
    "haozgpt.security.public-origin=http://localhost:5173",
    "haozgpt.system.admin.initialize=false",
    "haozgpt.storage.access-key=test-access-key",
    "haozgpt.storage.secret-key=test-secret-key"
})
class PlatformPersistenceMapperTest {

    private static final String PGVECTOR_IMAGE = "pgvector/pgvector:0.8.6-pg17";
    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse(PGVECTOR_IMAGE));

    static {
        POSTGRES.start();
    }

    @Autowired
    private SystemUserMapper systemUserMapper;

    @Autowired
    private AgentConversationMapper agentConversationMapper;

    @Autowired
    private AgentMessageMapper agentMessageMapper;

    @Autowired
    private AgentUsageMapper agentUsageMapper;

    @Autowired
    private JdbcClient jdbcClient;

    /**
     * 将测试数据库连接注入 Spring Boot 数据源。
     *
     * @param registry 动态配置注册器
     */
    @DynamicPropertySource
    static void configureDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    /**
     * 验证平台普通数据使用 MyBatis-Plus 完成新增、查询、分页和审计时间填充。
     */
    @Test
    void supportsPlatformCrudQueriesPaginationAndAuditFilling() {
        SystemUserEntity firstUser = new SystemUserEntity();
        firstUser.setUsername("mapper-admin-1");
        firstUser.setPasswordHash("password-hash-1");
        firstUser.setDisplayName("管理员一");
        firstUser.setStatus("ENABLED");
        assertThat(systemUserMapper.insert(firstUser)).isOne();
        assertThat(firstUser.getId()).isPositive();
        assertThat(firstUser.getCreatedAt()).isNotNull();
        assertThat(firstUser.getUpdatedAt()).isEqualTo(firstUser.getCreatedAt());

        SystemUserEntity secondUser = new SystemUserEntity();
        secondUser.setUsername("mapper-admin-2");
        secondUser.setPasswordHash("password-hash-2");
        secondUser.setStatus("ENABLED");
        assertThat(systemUserMapper.insert(secondUser)).isOne();

        SystemUserEntity storedUser = systemUserMapper.selectById(firstUser.getId());
        assertThat(storedUser.getDisplayName()).isEqualTo("管理员一");
        assertThat(systemUserMapper.selectOne(Wrappers.<SystemUserEntity>lambdaQuery()
                        .eq(SystemUserEntity::getUsername, "mapper-admin-1")))
                .extracting(SystemUserEntity::getId)
                .isEqualTo(firstUser.getId());

        Page<SystemUserEntity> userPage = systemUserMapper.selectPage(
                Page.of(1, 1),
                Wrappers.<SystemUserEntity>lambdaQuery()
                        .orderByAsc(SystemUserEntity::getId));
        assertThat(userPage.getTotal()).isEqualTo(2);
        assertThat(userPage.getRecords()).hasSize(1);

        long agentId = createAgentDefinition();
        AgentConversationEntity anonymousConversation = new AgentConversationEntity();
        anonymousConversation.setAgentId(agentId);
        anonymousConversation.setWorkflowSource("PUBLISHED");
        anonymousConversation.setWorkflowVersion(1L);
        anonymousConversation.setSessionId("anonymous-session");
        anonymousConversation.setTitle("公开会话");
        assertThat(agentConversationMapper.insert(anonymousConversation)).isOne();
        assertThat(anonymousConversation.getOwnerUserId()).isNull();

        AgentConversationEntity ownedConversation = new AgentConversationEntity();
        ownedConversation.setAgentId(agentId);
        ownedConversation.setWorkflowSource("PUBLISHED");
        ownedConversation.setWorkflowVersion(1L);
        ownedConversation.setSessionId("owned-session");
        ownedConversation.setOwnerUserId(firstUser.getId());
        ownedConversation.setTitle("新对话");
        assertThat(agentConversationMapper.insert(ownedConversation)).isOne();
        assertThat(agentConversationMapper.selectList(
                        Wrappers.<AgentConversationEntity>lambdaQuery()
                                .eq(
                                        AgentConversationEntity::getOwnerUserId,
                                        firstUser.getId())))
                .extracting(AgentConversationEntity::getId)
                .containsExactly(ownedConversation.getId());
        IPage<PortalConversationRow> conversationPage =
                agentConversationMapper.selectPortalPage(
                        Page.of(1, 20),
                        firstUser.getId());
        assertThat(conversationPage.getTotal()).isEqualTo(1L);
        assertThat(conversationPage.getRecords())
                .extracting(PortalConversationRow::id)
                .containsExactly(ownedConversation.getId());

        AgentMessageEntity message = new AgentMessageEntity();
        message.setConversationId(ownedConversation.getId());
        message.setRole("ASSISTANT");
        message.setContent("你好");
        message.setCitations("[{\"documentName\":\"产品手册\"}]");
        assertThat(agentMessageMapper.insert(message)).isOne();
        AgentMessageEntity storedMessage = agentMessageMapper.selectById(message.getId());
        assertThat(storedMessage.getRunId()).isNull();
        assertThat(storedMessage.getCitations())
                .isEqualTo("[{\"documentName\": \"产品手册\"}]");

        createAgentRun(agentId, "SUCCEEDED", 800L, "request-success");
        createAgentRun(agentId, "FAILED", 1200L, "request-failed");
        var usageSummary = agentUsageMapper.selectSummary(null);
        assertThat(usageSummary.totalRuns()).isEqualTo(2L);
        assertThat(usageSummary.succeededRuns()).isEqualTo(1L);
        assertThat(usageSummary.failedRuns()).isEqualTo(1L);
        assertThat(usageSummary.averageDurationMs()).isEqualTo(1000L);
        var usagePage = agentUsageMapper.selectUsagePage(Page.of(1, 1), null);
        assertThat(usagePage.getTotal()).isEqualTo(2L);
        assertThat(usagePage.getRecords())
                .singleElement()
                .satisfies(record -> {
                    assertThat(record.agentName()).isEqualTo("Mapper 测试 Agent");
                    assertThat(record.requestId()).isEqualTo("request-failed");
                });

        OffsetDateTime previousUpdatedAt = OffsetDateTime.parse("2000-01-01T00:00:00Z");
        ownedConversation.setUpdatedAt(previousUpdatedAt);
        ownedConversation.setTitle("已更新标题");
        assertThat(agentConversationMapper.updateById(ownedConversation)).isOne();
        AgentConversationEntity updatedConversation =
                agentConversationMapper.selectById(ownedConversation.getId());
        assertThat(updatedConversation.getUpdatedAt()).isAfter(previousUpdatedAt);
    }

    /**
     * 创建会话外键依赖的最小 Agent 数据。
     *
     * @return Agent 主键
     */
    private long createAgentDefinition() {
        long providerId = jdbcClient.sql(
                        """
                        INSERT INTO sys_ai_provider (
                            name, provider_type, base_url, encrypted_api_key
                        )
                        VALUES (
                            'Mapper 测试供应商', 'OPENAI_COMPATIBLE',
                            'https://example.invalid/v1', 'encrypted-key'
                        )
                        RETURNING id
                        """)
                .query(Long.class)
                .single();
        long modelConfigId = jdbcClient.sql(
                        """
                        INSERT INTO sys_model_config (
                            provider_id, name, capability, model_name
                        )
                        VALUES (
                            :providerId, 'Mapper 测试模型', 'CHAT', 'test-chat'
                        )
                        RETURNING id
                        """)
                .param("providerId", providerId)
                .query(Long.class)
                .single();
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_definition (
                            name, model_config_id, system_prompt
                        )
                        VALUES (
                            'Mapper 测试 Agent', :modelConfigId, '请回答用户问题'
                        )
                        RETURNING id
                        """)
                .param("modelConfigId", modelConfigId)
                .query(Long.class)
                .single();
    }

    /**
     * 创建使用记录聚合所需的运行数据。
     *
     * @param agentId Agent 主键
     * @param status 运行状态
     * @param durationMs 运行耗时
     * @param requestId 请求标识
     */
    private void createAgentRun(
            long agentId,
            String status,
            long durationMs,
            String requestId) {
        jdbcClient.sql(
                        """
                        INSERT INTO agent_run (
                            agent_id, workflow_source, workflow_version,
                            request_id, status, completed_at, duration_ms
                        )
                        VALUES (
                            :agentId, 'DRAFT', 1,
                            :requestId, :status, CURRENT_TIMESTAMP, :durationMs
                        )
                        """)
                .param("agentId", agentId)
                .param("requestId", requestId)
                .param("status", status)
                .param("durationMs", durationMs)
                .update();
    }
}
