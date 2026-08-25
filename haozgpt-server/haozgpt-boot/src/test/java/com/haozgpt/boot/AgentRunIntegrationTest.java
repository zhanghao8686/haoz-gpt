package com.haozgpt.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "haozgpt.knowledge.worker.initial-delay=3600000",
            "haozgpt.storage.access-key=test-access-key",
            "haozgpt.storage.secret-key=test-secret-key"
        })
class AgentRunIntegrationTest {

    private static final String PUBLIC_ORIGIN = "http://localhost:5173";
    private static final String ADMIN_PASSWORD = "Strong-password-2026";
    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse(
                    "pgvector/pgvector:0.8.6-pg17"));
    private static final List<String> MODEL_REQUESTS = new CopyOnWriteArrayList<>();
    private static HttpServer modelServer;

    static {
        POSTGRES.start();
    }

    @LocalServerPort
    private int serverPort;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
            .build();

    /**
     * 启动返回标准 SSE 文本增量的本地模型服务。
     */
    @BeforeAll
    static void startModelServer() throws IOException {
        modelServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        modelServer.createContext("/chat/completions", exchange -> {
            MODEL_REQUESTS.add(new String(
                    exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8));
            respond(
                    exchange,
                    """
                    data: {"choices":[{"delta":{"content":"调试"}}]}

                    data: {"choices":[{"delta":{"content":"完成"}}]}

                    data: [DONE]

                    """);
        });
        modelServer.start();
    }

    /**
     * 停止本地模型服务。
     */
    @AfterAll
    static void stopModelServer() {
        if (modelServer != null) {
            modelServer.stop(0);
        }
    }

    /**
     * 注入测试数据库、安全参数和管理员初始化信息。
     *
     * @param registry 动态配置注册器
     */
    @DynamicPropertySource
    static void configureApplication(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add(
                "haozgpt.security.master-key",
                () -> "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
        registry.add("haozgpt.security.public-origin", () -> PUBLIC_ORIGIN);
        registry.add("haozgpt.system.admin.username", () -> "admin");
        registry.add("haozgpt.system.admin.password", () -> ADMIN_PASSWORD);
    }

    /**
     * 验证管理员可以从草稿保存走通真实模型 SSE、运行事件和数据库记录。
     */
    @Test
    void streamsValidatedDraftAndPersistsRunRecords() throws Exception {
        assertThat(sendJson(
                        "POST",
                        "/api/admin/v1/auth/login",
                        """
                        {"username":"admin","password":"Strong-password-2026"}
                        """)
                        .statusCode())
                .isEqualTo(200);

        long providerId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/model-providers",
                        """
                        {
                          "name":"调试测试供应商",
                          "providerType":"OPENAI_COMPATIBLE",
                          "baseUrl":"%s",
                          "apiKey":"sk-provider-secret-value",
                          "extensionConfig":{},
                          "status":"ENABLED"
                        }
                        """
                                .formatted(modelBaseUrl()))
                .body(), "id");
        long modelId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/model-providers/" + providerId + "/models",
                        """
                        {
                          "name":"调试对话模型",
                          "capability":"CHAT",
                          "modelName":"chat-test",
                          "status":"ENABLED"
                        }
                        """)
                .body(), "id");
        long agentId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/agents",
                        """
                        {
                          "name":"调试集成 Agent",
                          "description":"验证工作流事件",
                          "modelConfigId":%d,
                          "systemPrompt":"准确回答，不暴露密钥",
                          "knowledgeBaseIds":[],
                          "agentType":"WORKFLOW"
                        }
                        """
                                .formatted(modelId))
                .body(), "id");
        HttpResponse<String> workflow = sendJson(
                "POST",
                "/api/admin/v1/agents/" + agentId + "/workflow-drafts",
                """
                {
                  "workflow":{
                    "schemaVersion":1,
                    "nodes":[
                      {"id":"start","type":"START","name":"开始","config":{}},
                      {"id":"llm","type":"LLM","name":"回答",
                       "config":{"modelConfigId":%d,"prompt":"回答用户","stream":true}},
                      {"id":"end","type":"END","name":"结束",
                       "config":{"outputTemplate":"{{llm.output}}"}}
                    ],
                    "edges":[
                      {"id":"e1","sourceNodeId":"start","sourcePort":"output",
                       "targetNodeId":"llm","targetPort":"input"},
                      {"id":"e2","sourceNodeId":"llm","sourcePort":"output",
                       "targetNodeId":"end","targetPort":"input"}
                    ]
                  }
                }
                """
                        .formatted(modelId));
        assertThat(workflow.statusCode()).isEqualTo(201);

        HttpResponse<String> run = sendDebugRun(
                "/api/admin/v1/agents/" + agentId + "/debug-runs",
                """
                {"message":"请使用 api_key=sk-user-secret-value 完成调试"}
                """);

        assertThat(run.statusCode()).isEqualTo(200);
        assertThat(run.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(""))
                .contains(MediaType.TEXT_EVENT_STREAM_VALUE);
        assertThat(run.body())
                .startsWith("event:run_started")
                .contains("event:node_started")
                .contains("event:text_delta")
                .contains("\"text\":\"调试\"")
                .contains("\"text\":\"完成\"")
                .contains("event:run_completed")
                .contains("调试完成")
                .doesNotContain("sk-provider-secret-value")
                .doesNotContain("sk-user-secret-value");
        assertThat(run.body().indexOf("event:run_started"))
                .isLessThan(run.body().indexOf("event:node_started"));
        assertRunRecords(agentId);
        replaceRunsForUsageRangeScenario(agentId);
        assertUsageResponse("7D", 1, List.of("usage-current"));
        assertUsageResponse("30D", 2, List.of("usage-current", "usage-eight-days"));
        assertUsageResponse(
                "ALL",
                3,
                List.of("usage-current", "usage-eight-days", "usage-thirty-one-days"));
        assertThat(sendJson(
                        "GET",
                        "/api/admin/v1/account/usage?range=INVALID&page=1&size=20",
                        null)
                        .statusCode())
                .isEqualTo(400);
        assertUsageValidationFailure(
                "/api/admin/v1/account/usage?range=30D&page=0&size=20");
        assertUsageValidationFailure(
                "/api/admin/v1/account/usage?range=30D&page=1&size=101");
    }

    /**
     * 验证对话 Agent 无需保存工作流即可调试、发布并返回对话体验配置。
     */
    @Test
    void runsAndPublishesConversationAgentWithoutWorkflowDraft() throws Exception {
        assertThat(sendJson(
                        "POST",
                        "/api/admin/v1/auth/login",
                        """
                        {"username":"admin","password":"Strong-password-2026"}
                        """)
                        .statusCode())
                .isEqualTo(200);

        long providerId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/model-providers",
                        """
                        {
                          "name":"对话 Agent 测试供应商",
                          "providerType":"OPENAI_COMPATIBLE",
                          "baseUrl":"%s",
                          "apiKey":"sk-conversation-provider-secret",
                          "extensionConfig":{},
                          "status":"ENABLED"
                        }
                        """
                                .formatted(modelBaseUrl()))
                .body(), "id");
        long modelId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/model-providers/" + providerId + "/models",
                        """
                        {
                          "name":"对话 Agent 测试模型",
                          "capability":"CHAT",
                          "modelName":"conversation-chat-test",
                          "status":"ENABLED"
                        }
                        """)
                .body(), "id");
        long agentId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/agents",
                        """
                        {
                          "name":"对话集成 Agent",
                          "description":"验证无工作流对话闭环",
                          "modelConfigId":%d,
                          "systemPrompt":"只回答可靠信息",
                          "knowledgeBaseIds":[],
                          "agentType":"CONVERSATION"
                        }
                        """
                                .formatted(modelId))
                .body(), "id");
        HttpResponse<String> saved = sendJson(
                "PUT",
                "/api/admin/v1/agents/" + agentId + "/conversation-draft",
                """
                {
                  "name":"对话集成 Agent",
                  "description":"验证无工作流对话闭环",
                  "modelConfigId":%d,
                  "systemPrompt":"只回答可靠信息",
                  "knowledgeBaseIds":[],
                  "openingMessage":"你好，我能帮你查询资料。",
                  "suggestedQuestions":["如何使用？"],
                  "retrievalMode":"HYBRID",
                  "citationTokenBudget":1800,
                  "queryOptimization":false
                }
                """
                        .formatted(modelId));
        assertThat(saved.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(saved.body()).path("draftVersion").asLong())
                .isEqualTo(2L);
        assertThat(JdbcClient.create(dataSource)
                        .sql(
                                """
                                SELECT COUNT(*)
                                FROM agent_workflow_draft
                                WHERE agent_id = :agentId
                                """)
                        .param("agentId", agentId)
                        .query(Long.class)
                        .single())
                .isZero();

        HttpResponse<String> run = sendDebugRun(
                "/api/admin/v1/agents/" + agentId + "/debug-runs",
                """
                {"message":"介绍一下使用方式"}
                """);
        assertThat(run.statusCode()).isEqualTo(200);
        assertThat(run.body())
                .contains("\"agentType\":\"CONVERSATION\"")
                .contains("\"definitionVersion\":2")
                .contains("\"workflowVersion\":2")
                .contains("event:run_completed");

        HttpResponse<String> publication = sendJson(
                "POST",
                "/api/admin/v1/agents/" + agentId + "/publications",
                null);
        assertThat(publication.statusCode()).isEqualTo(201);
        JsonNode publicationJson = objectMapper.readTree(publication.body());
        assertThat(publicationJson.path("agentType").asString()).isEqualTo("CONVERSATION");
        assertThat(publicationJson.path("openingMessage").asString())
                .isEqualTo("你好，我能帮你查询资料。");
        assertThat(publicationJson.path("suggestedQuestions").get(0).asString())
                .isEqualTo("如何使用？");
        assertThat(publicationJson.path("draftVersion").asLong()).isEqualTo(2L);
    }

    /**
     * 验证发布快照、匿名聊天、开放 API、发布失败回滚和 Token 撤销完整闭环。
     */
    @Test
    void publishesImmutableSnapshotAndSecuresOpenApi() throws Exception {
        assertThat(sendJson(
                        "POST",
                        "/api/admin/v1/auth/login",
                        """
                        {"username":"admin","password":"Strong-password-2026"}
                        """)
                        .statusCode())
                .isEqualTo(200);

        long providerId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/model-providers",
                        """
                        {
                          "name":"发布测试供应商",
                          "providerType":"OPENAI_COMPATIBLE",
                          "baseUrl":"%s",
                          "apiKey":"sk-publication-provider-secret",
                          "extensionConfig":{},
                          "status":"ENABLED"
                        }
                        """
                                .formatted(modelBaseUrl()))
                .body(), "id");
        long modelId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/model-providers/" + providerId + "/models",
                        """
                        {
                          "name":"发布测试对话模型",
                          "capability":"CHAT",
                          "modelName":"publication-chat-test",
                          "status":"ENABLED"
                        }
                        """)
                .body(), "id");
        long agentId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/agents",
                        """
                        {
                          "name":"发布集成 Agent",
                          "description":"验证不可变发布",
                          "modelConfigId":%d,
                          "systemPrompt":"发布时提示词",
                          "knowledgeBaseIds":[],
                          "agentType":"WORKFLOW"
                        }
                        """
                                .formatted(modelId))
                .body(), "id");
        assertThat(saveWorkflow(agentId, modelId).statusCode()).isEqualTo(201);

        HttpResponse<String> firstPublication = sendJson(
                "POST",
                "/api/admin/v1/agents/" + agentId + "/publications",
                null);
        assertThat(firstPublication.statusCode()).isEqualTo(201);
        assertThat(objectMapper.readTree(firstPublication.body()).path("versionNo").asLong())
                .isEqualTo(1L);

        HttpResponse<String> publicMetadata = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(uri("/api/public/v1/chat/" + agentId))
                        .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(publicMetadata.statusCode()).isEqualTo(200);
        assertThat(publicMetadata.body()).contains("发布集成 Agent", "\"versionNo\":1");

        HttpResponse<String> createdToken = sendJson(
                "POST",
                "/api/admin/v1/agents/" + agentId + "/api-tokens",
                """
                {"name":"集成调用密钥"}
                """);
        assertThat(createdToken.statusCode()).isEqualTo(201);
        JsonNode tokenJson = objectMapper.readTree(createdToken.body());
        long tokenId = tokenJson.path("id").asLong();
        String token = tokenJson.path("token").asString();
        assertThat(token).startsWith("hzg_");
        assertStoredTokenIsDigest(token);
        assertAuditOperations(
                agentId,
                tokenId,
                token,
                "AGENT_PUBLISH",
                "OPEN_API_KEY_CREATE");

        HttpResponse<String> updatedAgent = sendJson(
                "PUT",
                "/api/admin/v1/agents/" + agentId,
                """
                {
                  "name":"发布集成 Agent",
                  "description":"验证不可变发布",
                  "modelConfigId":%d,
                  "systemPrompt":"修改后的草稿提示词",
                  "knowledgeBaseIds":[]
                }
                """
                        .formatted(modelId));
        assertThat(updatedAgent.statusCode()).isEqualTo(200);

        int requestCountBeforeRuns = MODEL_REQUESTS.size();
        HttpResponse<String> publicRun = sendPublishedRun(
                "/api/public/v1/chat/" + agentId + "/runs",
                null);
        HttpResponse<String> openRun = sendPublishedRun(
                "/api/open/v1/agents/" + agentId + "/runs",
                token);
        assertPublishedRun(publicRun, 1L);
        assertPublishedRun(openRun, 1L);
        assertThat(MODEL_REQUESTS.subList(requestCountBeforeRuns, MODEL_REQUESTS.size()))
                .hasSize(2)
                .allSatisfy(request -> assertThat(request)
                        .contains("发布时提示词")
                        .doesNotContain("修改后的草稿提示词"));

        insertInvalidLatestWorkflow(agentId);
        HttpResponse<String> failedPublication = sendJson(
                "POST",
                "/api/admin/v1/agents/" + agentId + "/publications",
                null);
        assertThat(failedPublication.statusCode()).isEqualTo(422);
        assertThat(failedPublication.body()).contains("publication-invalid");
        assertThat(sendJson(
                        "GET",
                        "/api/admin/v1/agents/" + agentId + "/publication",
                        null)
                        .body())
                .contains("\"versionNo\":1");
        assertPublishedRun(sendPublishedRun(
                "/api/public/v1/chat/" + agentId + "/runs",
                null), 1L);

        assertThat(saveWorkflow(agentId, modelId).statusCode()).isEqualTo(201);
        HttpResponse<String> secondPublication = sendJson(
                "POST",
                "/api/admin/v1/agents/" + agentId + "/publications",
                null);
        assertThat(secondPublication.statusCode()).isEqualTo(201);
        assertThat(secondPublication.body()).contains("\"versionNo\":2");
        assertPublicationHistory(agentId);

        assertThat(sendJson(
                        "DELETE",
                        "/api/admin/v1/agents/" + agentId + "/api-tokens/" + tokenId,
                        null)
                        .statusCode())
                .isEqualTo(204);
        assertAuditOperations(
                agentId,
                tokenId,
                token,
                "AGENT_PUBLISH",
                "OPEN_API_KEY_CREATE",
                "OPEN_API_KEY_REVOKE");
        HttpResponse<String> revokedRun = sendPublishedRun(
                "/api/open/v1/agents/" + agentId + "/runs",
                token);
        assertThat(revokedRun.statusCode()).isEqualTo(401);
        assertThat(revokedRun.body()).contains("open-api-key-invalid");
    }

    /**
     * 验证门户会话固定发布版本、恢复消息、所有权隔离和删除审计闭环。
     */
    @Test
    void managesOwnedPortalConversationsWithFixedPublicationVersion() throws Exception {
        assertThat(sendJson(
                        "POST",
                        "/api/admin/v1/auth/login",
                        """
                        {"username":"admin","password":"Strong-password-2026"}
                        """)
                        .statusCode())
                .isEqualTo(200);

        long providerId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/model-providers",
                        """
                        {
                          "name":"门户测试供应商",
                          "providerType":"OPENAI_COMPATIBLE",
                          "baseUrl":"%s",
                          "apiKey":"sk-portal-provider-secret",
                          "extensionConfig":{},
                          "status":"ENABLED"
                        }
                        """
                                .formatted(modelBaseUrl()))
                .body(), "id");
        long modelId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/model-providers/" + providerId + "/models",
                        """
                        {
                          "name":"门户对话模型",
                          "capability":"CHAT",
                          "modelName":"portal-chat-test",
                          "status":"ENABLED"
                        }
                        """)
                .body(), "id");
        long agentId = jsonLong(sendJson(
                        "POST",
                        "/api/admin/v1/agents",
                        """
                        {
                          "name":"门户集成 Agent",
                          "description":"验证固定版本会话",
                          "modelConfigId":%d,
                          "systemPrompt":"门户版本一提示词",
                          "knowledgeBaseIds":[],
                          "agentType":"WORKFLOW"
                        }
                        """
                                .formatted(modelId))
                .body(), "id");
        assertThat(saveWorkflow(agentId, modelId).statusCode()).isEqualTo(201);
        assertThat(sendJson(
                        "POST",
                        "/api/admin/v1/agents/" + agentId + "/publications",
                        null)
                        .statusCode())
                .isEqualTo(201);

        HttpResponse<String> portalAgents =
                sendJson("GET", "/api/admin/v1/portal/agents", null);
        assertThat(portalAgents.statusCode()).isEqualTo(200);
        assertThat(portalAgents.body())
                .contains("门户集成 Agent")
                .contains("\"versionNo\":1");

        HttpResponse<String> createdConversation = sendJson(
                "POST",
                "/api/admin/v1/portal/conversations",
                """
                {"agentId":%d}
                """
                        .formatted(agentId));
        assertThat(createdConversation.statusCode()).isEqualTo(201);
        JsonNode conversationJson = objectMapper.readTree(createdConversation.body());
        long conversationId = conversationJson.path("id").asLong();
        String sessionId = conversationJson.path("sessionId").asString();
        assertThat(conversationId).isPositive();
        assertThat(UUID.fromString(sessionId).toString()).isEqualTo(sessionId);
        assertThat(conversationJson.path("publicationVersion").asLong()).isEqualTo(1L);

        assertThat(sendJson(
                        "PUT",
                        "/api/admin/v1/agents/" + agentId,
                        """
                        {
                          "name":"门户集成 Agent",
                          "description":"验证固定版本会话",
                          "modelConfigId":%d,
                          "systemPrompt":"门户版本二提示词",
                          "knowledgeBaseIds":[]
                        }
                        """
                                .formatted(modelId))
                        .statusCode())
                .isEqualTo(200);
        assertThat(saveWorkflow(agentId, modelId).statusCode()).isEqualTo(201);
        assertThat(sendJson(
                        "POST",
                        "/api/admin/v1/agents/" + agentId + "/publications",
                        null)
                        .body())
                .contains("\"versionNo\":2");

        int requestCountBeforePortalRun = MODEL_REQUESTS.size();
        HttpResponse<String> firstRun = sendDebugRun(
                "/api/admin/v1/portal/conversations/" + conversationId + "/runs",
                """
                {"message":"这是第一条门户问题，用来验证自动标题和固定发布版本是否正确"}
                """);
        assertPublishedRun(firstRun, 1L);
        assertThat(MODEL_REQUESTS.subList(
                        requestCountBeforePortalRun,
                        MODEL_REQUESTS.size()))
                .singleElement()
                .asString()
                .contains("门户版本一提示词")
                .doesNotContain("门户版本二提示词");

        HttpResponse<String> detail = sendJson(
                "GET",
                "/api/admin/v1/portal/conversations/" + conversationId,
                null);
        assertThat(detail.statusCode()).isEqualTo(200);
        JsonNode detailJson = objectMapper.readTree(detail.body());
        assertThat(detailJson.path("title").asString())
                .isEqualTo("这是第一条门户问题，用来验证自动标题和固定发布版本是否正确");
        assertThat(detailJson.path("publicationVersion").asLong()).isEqualTo(1L);
        assertThat(detailJson.path("messages")).hasSize(2);
        assertThat(detailJson.path("messages").get(0).path("role").asString())
                .isEqualTo("USER");
        assertThat(detailJson.path("messages").get(1).path("role").asString())
                .isEqualTo("ASSISTANT");
        assertThat(detailJson.path("messages").get(1).path("runId").asLong())
                .isPositive();
        assertThat(detailJson.path("messages").get(1).path("citations").isArray())
                .isTrue();
        assertThat(detailJson.path("messages").get(1).path("status").asText())
                .isEqualTo("completed");
        assertThat(detailJson.path("messages").get(1).path("requestId").asText())
                .isNotBlank();

        appendTerminalPortalMessage(
                conversationId,
                agentId,
                sessionId,
                "FAILED",
                "request-recovered-failed",
                "运行失败");
        appendTerminalPortalMessage(
                conversationId,
                agentId,
                sessionId,
                "CANCELLED",
                "request-recovered-stopped",
                "已经生成的部分回答");
        JsonNode recoveredMessages = objectMapper.readTree(sendJson(
                        "GET",
                        "/api/admin/v1/portal/conversations/" + conversationId,
                        null)
                        .body())
                .path("messages");
        assertThat(recoveredMessages).hasSize(4);
        assertThat(recoveredMessages.get(2).path("status").asText()).isEqualTo("failed");
        assertThat(recoveredMessages.get(2).path("requestId").asText())
                .isEqualTo("request-recovered-failed");
        assertThat(recoveredMessages.get(3).path("status").asText()).isEqualTo("stopped");
        assertThat(recoveredMessages.get(3).path("content").asText())
                .isEqualTo("已经生成的部分回答");
        assertThat(recoveredMessages.get(3).path("requestId").asText())
                .isEqualTo("request-recovered-stopped");

        HttpResponse<String> list = sendJson(
                "GET",
                "/api/admin/v1/portal/conversations?page=1&size=20",
                null);
        assertThat(list.statusCode()).isEqualTo(200);
        assertThat(list.body())
                .contains("\"page\":1")
                .contains("\"total\":1")
                .contains("\"publicationVersion\":1");

        long foreignConversationId = createForeignPortalConversation(agentId);
        HttpResponse<String> foreignConversation = sendJson(
                "GET",
                "/api/admin/v1/portal/conversations/" + foreignConversationId,
                null);
        assertThat(foreignConversation.statusCode()).isEqualTo(404);
        assertThat(foreignConversation.body()).contains("portal-conversation-not-found");

        long activeRunId = createRunningPortalRun(agentId, sessionId);
        long runCountBeforeConflict = countRuns(sessionId);
        HttpResponse<String> concurrentRun = sendDebugRun(
                "/api/admin/v1/portal/conversations/" + conversationId + "/runs",
                """
                {"message":"同一会话不能同时运行"}
                """);
        assertThat(concurrentRun.statusCode()).isEqualTo(409);
        assertThat(concurrentRun.body()).contains("conversation-run-active");
        assertThat(countRuns(sessionId)).isEqualTo(runCountBeforeConflict);
        finishRunningPortalRun(activeRunId);

        long runCountBeforeDelete = countRuns(sessionId);
        assertThat(runCountBeforeDelete).isPositive();
        assertThat(sendJson(
                        "DELETE",
                        "/api/admin/v1/portal/conversations/" + conversationId,
                        null)
                        .statusCode())
                .isEqualTo(204);
        assertThat(sendJson(
                        "GET",
                        "/api/admin/v1/portal/conversations/" + conversationId,
                        null)
                        .statusCode())
                .isEqualTo(404);
        assertThat(countRuns(sessionId)).isEqualTo(runCountBeforeDelete);
    }

    /**
     * 验证运行和三个节点都已成功保存，输入摘要不含用户密钥。
     *
     * @param agentId Agent 主键
     */
    private void assertRunRecords(long agentId) throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        """
                        SELECT run.status, run.input_summary::text, run.final_output,
                               count(node.id) AS node_count,
                               count(*) FILTER (WHERE node.status = 'SUCCEEDED') AS succeeded_count
                        FROM agent_run run
                        JOIN agent_run_node node ON node.run_id = run.id
                        WHERE run.agent_id = %d
                        GROUP BY run.id
                        """
                                .formatted(agentId))) {
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString("status")).isEqualTo("SUCCEEDED");
            assertThat(resultSet.getString("input_summary"))
                    .contains("***")
                    .doesNotContain("sk-user-secret-value");
            assertThat(resultSet.getString("final_output")).isEqualTo("调试完成");
            assertThat(resultSet.getInt("node_count")).isEqualTo(3);
            assertThat(resultSet.getInt("succeeded_count")).isEqualTo(3);
            assertThat(resultSet.next()).isFalse();
        }
    }

    /**
     * 验证指定范围返回真实运行汇总和明细，且不包含伪造用量字段。
     *
     * @param range 时间范围
     * @param expectedTotal 预期运行总数
     * @param expectedRequestIds 预期请求标识
     */
    private void assertUsageResponse(
            String range,
            int expectedTotal,
            List<String> expectedRequestIds) throws Exception {
        HttpResponse<String> usage = sendJson(
                "GET",
                "/api/admin/v1/account/usage?range=" + range + "&page=1&size=20",
                null);

        assertThat(usage.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(usage.body());
        assertThat(body.path("range").asText()).isEqualTo(range);
        assertThat(body.path("summary").path("totalRuns").asInt()).isEqualTo(expectedTotal);
        assertThat(body.path("summary").path("succeededRuns").asInt()).isEqualTo(expectedTotal);
        assertThat(body.path("summary").path("failedRuns").asInt()).isZero();
        assertThat(body.path("summary").path("cancelledRuns").asInt()).isZero();
        assertThat(body.path("total").asInt()).isEqualTo(expectedTotal);
        assertThat(body.path("records").size()).isEqualTo(expectedTotal);
        assertThat(body.path("records").valueStream()
                        .map(record -> record.path("requestId").asText())
                        .toList())
                .containsExactlyElementsOf(expectedRequestIds);
        assertThat(usage.body())
                .contains("\"agentName\":\"调试集成 Agent\"")
                .contains("\"workflowSource\":\"DRAFT\"")
                .contains("\"status\":\"SUCCEEDED\"")
                .doesNotContainIgnoringCase("token")
                .doesNotContainIgnoringCase("cost")
                .doesNotContain("费用");
    }

    /**
     * 将运行数据替换为当前、8 天前和 31 天前三条记录。
     *
     * @param agentId Agent 主键
     */
    private void replaceRunsForUsageRangeScenario(long agentId) {
        JdbcClient jdbcClient = JdbcClient.create(dataSource);
        jdbcClient.sql("DELETE FROM agent_run").update();
        jdbcClient.sql(
                        """
                        INSERT INTO agent_run (
                            agent_id, workflow_source, workflow_version, session_id,
                            status, input_summary, started_at, completed_at,
                            duration_ms, request_id
                        )
                        VALUES (
                            :agentId, 'DRAFT', 1, :sessionId,
                            'SUCCEEDED', '{}'::JSONB, :startedAt, :completedAt,
                            :durationMs, :requestId
                        )
                        """)
                .param("agentId", agentId)
                .param("sessionId", "usage-current-session")
                .param("startedAt", java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).minusMinutes(1))
                .param("completedAt", java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC))
                .param("durationMs", 100L)
                .param("requestId", "usage-current")
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO agent_run (
                            agent_id, workflow_source, workflow_version, session_id,
                            status, input_summary, started_at, completed_at,
                            duration_ms, request_id
                        )
                        VALUES (
                            :agentId, 'DRAFT', 1, :sessionId,
                            'SUCCEEDED', '{}'::JSONB, :startedAt, :completedAt,
                            :durationMs, :requestId
                        )
                        """)
                .param("agentId", agentId)
                .param("sessionId", "usage-eight-days-session")
                .param("startedAt", java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).minusDays(8))
                .param("completedAt", java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).minusDays(8).plusSeconds(1))
                .param("durationMs", 200L)
                .param("requestId", "usage-eight-days")
                .update();
        jdbcClient.sql(
                        """
                        INSERT INTO agent_run (
                            agent_id, workflow_source, workflow_version, session_id,
                            status, input_summary, started_at, completed_at,
                            duration_ms, request_id
                        )
                        VALUES (
                            :agentId, 'DRAFT', 1, :sessionId,
                            'SUCCEEDED', '{}'::JSONB, :startedAt, :completedAt,
                            :durationMs, :requestId
                        )
                        """)
                .param("agentId", agentId)
                .param("sessionId", "usage-thirty-one-days-session")
                .param("startedAt", java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).minusDays(31))
                .param(
                        "completedAt",
                        java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).minusDays(31).plusSeconds(1))
                .param("durationMs", 300L)
                .param("requestId", "usage-thirty-one-days")
                .update();
    }

    /**
     * 验证使用记录分页边界返回统一校验错误。
     *
     * @param path 非法分页请求路径
     */
    private void assertUsageValidationFailure(String path) throws Exception {
        HttpResponse<String> response = sendJson("GET", path, null);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body())
                .contains("\"type\":\"urn:haozgpt:problem:validation-failed\"")
                .contains("\"status\":400")
                .doesNotContain("internal-server-error")
                .doesNotContain("ConstraintViolationException");
    }

    /**
     * 验证数据库只保存 Token 摘要。
     *
     * @param token Token 明文
     */
    private void assertStoredTokenIsDigest(String token) throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        """
                        SELECT key_digest
                        FROM sys_api_key
                        ORDER BY id DESC
                        LIMIT 1
                        """)) {
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString("key_digest"))
                    .hasSize(64)
                    .isNotEqualTo(token);
        }
    }

    /**
     * 验证发布和 Token 操作已审计，且详情不保存 Token 明文或摘要。
     *
     * @param agentId Agent 主键
     * @param tokenId Token 主键
     * @param token Token 明文
     * @param expectedOperations 预期操作名称
     */
    private void assertAuditOperations(
            long agentId,
            long tokenId,
            String token,
            String... expectedOperations) throws Exception {
        String tokenDigest;
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet tokenResult = statement.executeQuery(
                        "SELECT key_digest FROM sys_api_key WHERE id = " + tokenId)) {
            assertThat(tokenResult.next()).isTrue();
            tokenDigest = tokenResult.getString(1);
        }
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        """
                        SELECT operation, target_type, target_id, result, request_id, detail::text
                        FROM sys_audit_log
                        WHERE operation IN (
                            'AGENT_PUBLISH',
                            'OPEN_API_KEY_CREATE',
                            'OPEN_API_KEY_REVOKE'
                        )
                          AND (
                              (target_type = 'AGENT' AND target_id = '%d')
                              OR (target_type = 'OPEN_API_KEY' AND target_id = '%d')
                          )
                        ORDER BY id
                        """
                                .formatted(agentId, tokenId))) {
            java.util.Set<String> operations = new java.util.LinkedHashSet<>();
            while (resultSet.next()) {
                operations.add(resultSet.getString("operation"));
                assertThat(resultSet.getString("result")).isEqualTo("SUCCESS");
                assertThat(resultSet.getString("request_id")).isNotBlank();
                assertThat(resultSet.getString("detail"))
                        .doesNotContain(token, tokenDigest, "tokenDigest");
            }
            assertThat(operations).contains(expectedOperations);
        }
    }

    /**
     * 验证旧发布快照未被改写且只有版本 2 在线。
     *
     * @param agentId Agent 主键
     */
    private void assertPublicationHistory(long agentId) {
        JdbcClient jdbcClient = JdbcClient.create(dataSource);
        assertThat(jdbcClient.sql(
                        """
                        SELECT version_no || ':' || status
                        FROM agent_publication
                        WHERE agent_id = :agentId
                        ORDER BY version_no
                        """)
                .param("agentId", agentId)
                .query(String.class)
                .list())
                .containsExactly("1:SUPERSEDED", "2:PUBLISHED");
        String firstSnapshot = jdbcClient.sql(
                        """
                        SELECT snapshot_json::text
                        FROM agent_publication
                        WHERE agent_id = :agentId
                          AND version_no = 1
                        """)
                .param("agentId", agentId)
                .query(String.class)
                .single();
        assertThat(firstSnapshot)
                .contains("发布时提示词")
                .doesNotContain("修改后的草稿提示词");
    }

    /**
     * 创建一个归属其他管理员的门户会话。
     *
     * @param agentId Agent 主键
     * @return 会话主键
     */
    private long createForeignPortalConversation(long agentId) {
        JdbcClient jdbcClient = JdbcClient.create(dataSource);
        long ownerId = jdbcClient.sql(
                        """
                        INSERT INTO sys_user (username, password_hash, status)
                        VALUES ('portal-foreign-admin', 'unused-password-hash', 'ENABLED')
                        RETURNING id
                        """)
                .query(Long.class)
                .single();
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_conversation (
                            agent_id, workflow_source, workflow_version,
                            session_id, owner_user_id, title
                        )
                        VALUES (
                            :agentId, 'PUBLISHED', 1,
                            :sessionId, :ownerId, '其他管理员会话'
                        )
                        RETURNING id
                        """)
                .param("agentId", agentId)
                .param("sessionId", UUID.randomUUID().toString())
                .param("ownerId", ownerId)
                .query(Long.class)
                .single();
    }

    /**
     * 统计指定会话标识关联的运行记录。
     *
     * @param sessionId 会话标识
     * @return 运行数量
     */
    private long countRuns(String sessionId) {
        return JdbcClient.create(dataSource)
                .sql("SELECT COUNT(*) FROM agent_run WHERE session_id = :sessionId")
                .param("sessionId", sessionId)
                .query(Long.class)
                .single();
    }

    /**
     * 写入一条终态运行及其助手消息，用于验证门户恢复投影。
     *
     * @param conversationId 会话主键
     * @param agentId Agent 主键
     * @param sessionId 会话标识
     * @param status 运行终态
     * @param requestId 请求标识
     * @param content 助手消息正文
     */
    private void appendTerminalPortalMessage(
            long conversationId,
            long agentId,
            String sessionId,
            String status,
            String requestId,
            String content) {
        JdbcClient jdbcClient = JdbcClient.create(dataSource);
        long runId = jdbcClient.sql(
                        """
                        INSERT INTO agent_run (
                            agent_id, workflow_source, workflow_version,
                            request_id, session_id, status, input_summary,
                            error_type, error_summary, completed_at, duration_ms
                        )
                        VALUES (
                            :agentId, 'PUBLISHED', 1,
                            :requestId, :sessionId, :status, '{}'::JSONB,
                            :errorType, :errorSummary, CURRENT_TIMESTAMP, 10
                        )
                        RETURNING id
                        """)
                .param("agentId", agentId)
                .param("requestId", requestId)
                .param("sessionId", sessionId)
                .param("status", status)
                .param(
                        "errorType",
                        "FAILED".equals(status)
                                ? "workflow-node-failed"
                                : "client-disconnected")
                .param(
                        "errorSummary",
                        "FAILED".equals(status)
                                ? "运行失败"
                                : "客户端已断开连接")
                .query(Long.class)
                .single();
        jdbcClient.sql(
                        """
                        INSERT INTO agent_message (
                            conversation_id, role, content, run_id, citations
                        )
                        VALUES (
                            :conversationId, 'ASSISTANT', :content, :runId, '[]'::JSONB
                        )
                        """)
                .param("conversationId", conversationId)
                .param("content", content)
                .param("runId", runId)
                .update();
    }

    /**
     * 写入同一门户会话的一条运行中记录。
     *
     * @param agentId Agent 主键
     * @param sessionId 会话标识
     * @return 运行主键
     */
    private long createRunningPortalRun(long agentId, String sessionId) {
        return JdbcClient.create(dataSource)
                .sql(
                        """
                        INSERT INTO agent_run (
                            agent_id, workflow_source, workflow_version,
                            request_id, session_id, status, input_summary
                        )
                        VALUES (
                            :agentId, 'PUBLISHED', 1,
                            'request-running', :sessionId, 'RUNNING', '{}'::JSONB
                        )
                        RETURNING id
                        """)
                .param("agentId", agentId)
                .param("sessionId", sessionId)
                .query(Long.class)
                .single();
    }

    /**
     * 将测试占用运行结束，避免影响后续会话删除断言。
     *
     * @param runId 运行主键
     */
    private void finishRunningPortalRun(long runId) {
        JdbcClient.create(dataSource)
                .sql(
                        """
                        UPDATE agent_run
                        SET status = 'CANCELLED',
                            error_type = 'client-disconnected',
                            error_summary = '测试结束运行占用',
                            completed_at = CURRENT_TIMESTAMP,
                            duration_ms = 0
                        WHERE id = :runId
                        """)
                .param("runId", runId)
                .update();
    }

    /**
     * 直接写入一个引用无效模型的最新草稿，验证发布失败事务边界。
     *
     * @param agentId Agent 主键
     */
    private void insertInvalidLatestWorkflow(long agentId) {
        JdbcClient jdbcClient = JdbcClient.create(dataSource);
        jdbcClient.sql(
                        """
                        UPDATE agent_definition
                        SET draft_version = draft_version + 1
                        WHERE id = :agentId
                        RETURNING draft_version
                        """)
                .param("agentId", agentId)
                .query(Long.class)
                .single();
        jdbcClient.sql(
                        """
                        INSERT INTO agent_workflow_draft (
                            agent_id, version, schema_version, workflow_json
                        )
                        SELECT id, draft_version, 1, CAST(:workflow AS JSONB)
                        FROM agent_definition
                        WHERE id = :agentId
                        """)
                .param("agentId", agentId)
                .param(
                        "workflow",
                        """
                        {
                          "schemaVersion":1,
                          "nodes":[
                            {"id":"start","type":"START","name":"开始","config":{}},
                            {"id":"llm","type":"LLM","name":"回答",
                             "config":{"modelConfigId":999999,"stream":true}},
                            {"id":"end","type":"END","name":"结束",
                             "config":{"outputTemplate":"{{llm.output}}"}}
                          ],
                          "edges":[
                            {"id":"e1","sourceNodeId":"start","sourcePort":"output",
                             "targetNodeId":"llm","targetPort":"input"},
                            {"id":"e2","sourceNodeId":"llm","sourcePort":"output",
                             "targetNodeId":"end","targetPort":"input"}
                          ]
                        }
                        """)
                .update();
    }

    /**
     * 保存发布测试使用的合法工作流。
     *
     * @param agentId Agent 主键
     * @param modelId 对话模型主键
     * @return HTTP 响应
     */
    private HttpResponse<String> saveWorkflow(long agentId, long modelId) throws Exception {
        return sendJson(
                "POST",
                "/api/admin/v1/agents/" + agentId + "/workflow-drafts",
                """
                {
                  "workflow":{
                    "schemaVersion":1,
                    "nodes":[
                      {"id":"start","type":"START","name":"开始","config":{}},
                      {"id":"llm","type":"LLM","name":"回答",
                       "config":{"modelConfigId":%d,"stream":true}},
                      {"id":"end","type":"END","name":"结束",
                       "config":{"outputTemplate":"{{llm.output}}"}}
                    ],
                    "edges":[
                      {"id":"e1","sourceNodeId":"start","sourcePort":"output",
                       "targetNodeId":"llm","targetPort":"input"},
                      {"id":"e2","sourceNodeId":"llm","sourcePort":"output",
                       "targetNodeId":"end","targetPort":"input"}
                    ]
                  }
                }
                """
                        .formatted(modelId));
    }

    /**
     * 验证发布 SSE 来源和版本。
     *
     * @param response SSE 响应
     * @param version 发布版本
     */
    private void assertPublishedRun(HttpResponse<String> response, long version) {
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body())
                .startsWith("event:run_started")
                .contains("\"source\":\"PUBLISHED\"")
                .contains("\"workflowVersion\":" + version)
                .contains("event:run_completed")
                .contains("调试完成");
    }

    /**
     * 发送管理 JSON 请求。
     *
     * @param method HTTP 方法
     * @param path 请求路径
     * @param body 可选 JSON 正文
     * @return HTTP 响应
     */
    private HttpResponse<String> sendJson(
            String method,
            String path,
            String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
                .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE);
        if (!"GET".equals(method)) {
            request.header(HttpHeaders.ORIGIN, PUBLIC_ORIGIN);
        }
        if (body != null) {
            request.header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        }
        request.method(
                method,
                body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        return httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 发送工作流调试 SSE 请求。
     *
     * @param path 请求路径
     * @param body JSON 正文
     * @return SSE 响应
     */
    private HttpResponse<String> sendDebugRun(String path, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri(path))
                .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE)
                .header(HttpHeaders.ORIGIN, PUBLIC_ORIGIN)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 发送匿名聊天或 Bearer Token 开放 API SSE 请求。
     *
     * @param path 请求路径
     * @param token 可选 Token 明文
     * @return SSE 或认证错误响应
     */
    private HttpResponse<String> sendPublishedRun(String path, String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
                .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        request.POST(HttpRequest.BodyPublishers.ofString(
                """
                {"message":"验证发布调用","sessionId":"publication-session"}
                """));
        return HttpClient.newHttpClient().send(
                request.build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 从 JSON 响应读取主键。
     *
     * @param body JSON 响应
     * @param field 字段名
     * @return 主键
     */
    private long jsonLong(String body, String field) throws Exception {
        JsonNode json = objectMapper.readTree(body);
        assertThat(json.path(field).asLong()).isPositive();
        return json.path(field).asLong();
    }

    /**
     * 生成应用请求地址。
     *
     * @param path 请求路径
     * @return 完整地址
     */
    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + serverPort + path);
    }

    /**
     * 返回本地模型服务基础地址。
     *
     * @return 模型服务地址
     */
    private String modelBaseUrl() {
        return "http://127.0.0.1:" + modelServer.getAddress().getPort();
    }

    /**
     * 返回模型流式响应。
     *
     * @param exchange 当前 HTTP 交换
     * @param body SSE 正文
     */
    private static void respond(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set(
                HttpHeaders.CONTENT_TYPE,
                MediaType.TEXT_EVENT_STREAM_VALUE);
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
