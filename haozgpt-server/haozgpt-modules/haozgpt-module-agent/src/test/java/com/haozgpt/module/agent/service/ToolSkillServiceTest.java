package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.haozgpt.module.agent.repository.AgentRepository;
import com.haozgpt.module.agent.repository.ToolSkillRepository;
import com.haozgpt.module.agent.repository.ToolSkillRepository.SkillRecord;
import com.haozgpt.module.agent.repository.ToolSkillRepository.ToolRecord;
import com.haozgpt.module.agent.service.ToolSkillService.SkillWriteCommand;
import com.haozgpt.module.agent.service.ToolSkillService.AgentToolBindingCommand;
import com.haozgpt.module.agent.service.ToolSkillService.AgentCapabilityCommand;
import com.haozgpt.module.agent.service.ToolSkillService.ToolWriteCommand;
import com.haozgpt.module.agent.skill.SkillManifestValidator;
import com.haozgpt.module.agent.tool.HttpToolExecutor;
import com.haozgpt.module.agent.tool.HttpToolExecutor.HttpToolResult;
import com.haozgpt.module.agent.tool.HttpToolTargetPolicy;
import com.haozgpt.module.agent.tool.PlatformToolHandler;
import com.haozgpt.module.knowledge.api.KnowledgeBaseAvailabilityApi;
import com.haozgpt.operatelog.core.OperateLogRecorder;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import com.haozgpt.web.error.HaozGptProblemException;
import java.net.InetAddress;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import tools.jackson.databind.ObjectMapper;

class ToolSkillServiceTest {

    @Mock
    private ToolSkillRepository repository;

    @Mock
    private AgentRepository agentRepository;

    @Mock
    private KnowledgeBaseAvailabilityApi knowledgeBaseAvailabilityApi;

    @Mock
    private HttpToolExecutor executor;

    @Mock
    private OperateLogRecorder operateLogRecorder;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ToolSkillService service;

    /**
     * 创建工具与技能服务。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        AesGcmCredentialCipher cipher = AesGcmCredentialCipher.fromBase64(
                Base64.getEncoder().encodeToString(new byte[32]));
        HttpToolTargetPolicy targetPolicy = new HttpToolTargetPolicy(
                Set.of("api.example.com"),
                host -> new InetAddress[] {InetAddress.getByName("8.8.8.8")});
        service = new ToolSkillService(
                repository,
                agentRepository,
                knowledgeBaseAvailabilityApi,
                targetPolicy,
                executor,
                new SkillManifestValidator(),
                cipher,
                objectMapper,
                operateLogRecorder,
                List.of(
                        PlatformToolHandler.of(
                                "BUILTIN",
                                "current_time",
                                parameters -> PlatformToolHandler.ToolExecutionResult.of(
                                        objectMapper.createObjectNode().put(
                                                "value",
                                                "2026-08-20T12:00:00Z"))),
                        PlatformToolHandler.of(
                                "BUSINESS_API",
                                "order_query",
                                parameters -> PlatformToolHandler.ToolExecutionResult.http(
                                        200,
                                        objectMapper.createObjectNode().put(
                                                "orderId",
                                                "A-1")))));
    }

    /**
     * 验证未在部署允许列表的 HTTP 主机不能保存。
     */
    @Test
    void rejectsToolOutsideDeploymentAllowList() {
        ToolWriteCommand command = new ToolWriteCommand(
                "订单查询",
                null,
                "GET",
                "https://blocked.example.com/orders",
                List.of("blocked.example.com"),
                Map.of(),
                null,
                objectMapper.createObjectNode(),
                null,
                1000,
                1000,
                1024,
                1024,
                null,
                null,
                "ENABLED");

        assertThatThrownBy(() -> service.createTool(command))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessageContaining("目标主机未被部署允许");

        verify(repository, never()).createTool(any());
    }

    /**
     * 验证敏感请求头只能通过服务端加密凭证配置。
     */
    @Test
    void rejectsSensitiveHeaderStoredInPlainRequestHeaders() {
        ToolWriteCommand command = new ToolWriteCommand(
                "订单查询",
                null,
                "GET",
                "https://api.example.com/orders",
                List.of("api.example.com"),
                Map.of("X-API-Key", "{{key}}"),
                objectMapper.createObjectNode(),
                objectMapper.createObjectNode(),
                null,
                1000,
                1000,
                1024,
                1024,
                null,
                null,
                "ENABLED");

        assertThatThrownBy(() -> service.createTool(command))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessageContaining("敏感请求头");

        verify(repository, never()).createTool(any());
    }

    /**
     * 验证管理列表不会回显历史普通请求头中的敏感信息。
     */
    @Test
    void filtersSensitiveHeadersFromHistoricalToolManagementView() {
        when(repository.findAllTools()).thenReturn(List.of(historicalDirtyTool()));

        var tools = service.listTools();

        assertThat(tools).singleElement().satisfies(tool ->
                assertThat(tool.requestHeaders())
                        .containsExactly(Map.entry("X-Trace-Id", "trace-1")));
    }

    /**
     * 验证历史脏工具在运行时被拒绝，且不会调用外部接口。
     */
    @Test
    void rejectsHistoricalSensitiveHeadersBeforeExecutingTool() {
        when(agentRepository.findAgent(3L)).thenReturn(Optional.of(
                new AgentRepository.AgentRecord(
                        3L,
                        "客服助手",
                        null,
                        "DRAFT",
                        7L,
                        "回答问题",
                        1L,
                        null)));
        when(repository.findBoundEnabledToolIds(3L, Set.of(21L))).thenReturn(Set.of(21L));
        when(repository.findTool(21L)).thenReturn(Optional.of(historicalDirtyTool()));

        assertThatThrownBy(() -> service.executeBoundTool(
                        3L,
                        21L,
                        Set.of(),
                        Map.of("message", "查询订单")))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessageContaining("敏感请求头");

        verify(executor, never()).execute(any(), any());
    }

    /**
     * 验证创建工具后只记录安全摘要字段。
     */
    @Test
    void auditsCreatedToolWithoutCredential() {
        ToolWriteCommand command = new ToolWriteCommand(
                "订单查询",
                null,
                "GET",
                "https://api.example.com/orders",
                List.of("api.example.com"),
                Map.of(),
                objectMapper.createObjectNode(),
                objectMapper.createObjectNode(),
                null,
                1000,
                1000,
                1024,
                1024,
                "Authorization",
                "Bearer service-secret",
                "ENABLED");
        when(repository.createTool(any())).thenReturn(7L);
        when(repository.findTool(7L)).thenReturn(Optional.of(existingTool()));

        service.createTool(command);

        verify(operateLogRecorder).recordSuccess(
                eq("HTTP_TOOL_CREATE"),
                eq("HTTP_TOOL"),
                eq(7L),
                eq(Map.of(
                        "name", "订单查询",
                        "method", "GET",
                        "status", "ENABLED")));
    }

    /**
     * 验证内置工具必须使用已注册编码且不会保存 HTTP 配置。
     */
    @Test
    void createsRegisteredBuiltinToolWithoutHttpConfiguration() {
        ToolWriteCommand command = new ToolWriteCommand(
                "当前时间",
                "返回服务器当前时间",
                "BUILTIN",
                "current_time",
                null,
                null,
                null,
                List.of(),
                Map.of(),
                objectMapper.createObjectNode(),
                objectMapper.createObjectNode(),
                null,
                1000,
                1000,
                1024,
                1024,
                null,
                null,
                objectMapper.createObjectNode(),
                "LOW",
                "NONE",
                "ENABLED");
        when(repository.createTool(any())).thenReturn(8L);
        when(repository.findTool(8L)).thenReturn(Optional.of(new ToolRecord(
                8L,
                "当前时间",
                "返回服务器当前时间",
                "BUILTIN",
                "current_time",
                null,
                null,
                null,
                null,
                "{}",
                "{}",
                "{}",
                null,
                1000,
                1000,
                1024,
                1024,
                null,
                null,
                "{}",
                "LOW",
                "NONE",
                "ENABLED")));

        service.createTool(command);

        ArgumentCaptor<ToolRecord> toolCaptor = ArgumentCaptor.forClass(ToolRecord.class);
        verify(repository).createTool(toolCaptor.capture());
        assertThat(toolCaptor.getValue().toolType()).isEqualTo("BUILTIN");
        assertThat(toolCaptor.getValue().builtinCode()).isEqualTo("current_time");
        assertThat(toolCaptor.getValue().method()).isNull();
        assertThat(toolCaptor.getValue().urlTemplate()).isNull();
    }

    /**
     * 验证业务 API 工具只能引用编译期注册编码。
     */
    @Test
    void rejectsUnregisteredBusinessApiTool() {
        ToolWriteCommand command = new ToolWriteCommand(
                "未知业务接口",
                null,
                "BUSINESS_API",
                null,
                "missing_api",
                null,
                null,
                List.of(),
                Map.of(),
                objectMapper.createObjectNode(),
                objectMapper.createObjectNode(),
                null,
                1000,
                1000,
                1024,
                1024,
                null,
                null,
                objectMapper.createObjectNode(),
                "HIGH",
                "EACH_CALL",
                "ENABLED");

        assertThatThrownBy(() -> service.createTool(command))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessageContaining("业务 API 工具编码未注册");

        verify(repository, never()).createTool(any());
    }

    /**
     * 验证技能引用未注册工具时导入失败。
     */
    @Test
    void rejectsManifestReferencingUnregisteredTool() {
        when(repository.findEnabledToolIds(Set.of(21L))).thenReturn(Set.of());
        SkillWriteCommand command = new SkillWriteCommand(
                objectMapper.readTree(
                        """
                        {
                          "schemaVersion":1,
                          "name":"订单售后",
                          "prompt":"先查询订单",
                          "knowledgeBaseIds":[],
                          "toolIds":[21]
                        }
                        """),
                "ENABLED");

        assertThatThrownBy(() -> service.createSkill(command))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessageContaining("工具 21 不存在或不可用");

        verify(repository, never()).createSkill(any());
    }

    /**
     * 验证技能只能引用 Knowledge 模块确认可用的知识库。
     */
    @Test
    void rejectsManifestReferencingUnavailableKnowledgeBase() {
        when(knowledgeBaseAvailabilityApi.findAvailableKnowledgeBaseIds(Set.of(11L, 12L)))
                .thenReturn(Set.of(11L));
        SkillWriteCommand command = new SkillWriteCommand(
                objectMapper.readTree(
                        """
                        {
                          "schemaVersion":1,
                          "name":"知识问答",
                          "prompt":"只根据知识库回答",
                          "knowledgeBaseIds":[11,12],
                          "toolIds":[]
                        }
                        """),
                "ENABLED");

        assertThatThrownBy(() -> service.createSkill(command))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessageContaining("知识库 12 不存在或不可用");

        verify(repository, never()).createSkill(any());
    }

    /**
     * 验证更新工具时凭证留空会保留已有服务端密文。
     */
    @Test
    void keepsEncryptedCredentialWhenUpdateLeavesCredentialBlank() {
        ToolRecord existing = existingTool();
        when(repository.findTool(7L)).thenReturn(Optional.of(existing));
        ToolWriteCommand command = new ToolWriteCommand(
                "订单查询",
                null,
                "GET",
                "https://api.example.com/orders",
                List.of("api.example.com"),
                Map.of(),
                objectMapper.createObjectNode(),
                objectMapper.createObjectNode(),
                null,
                1000,
                1000,
                1024,
                1024,
                "Authorization",
                "",
                "ENABLED");

        service.updateTool(7L, command);

        ArgumentCaptor<ToolRecord> toolCaptor = ArgumentCaptor.forClass(ToolRecord.class);
        verify(repository).updateTool(toolCaptor.capture());
        assertThat(toolCaptor.getValue().encryptedCredential()).isEqualTo("v1:encrypted");
        assertThat(toolCaptor.getValue().credentialHeader()).isEqualTo("Authorization");
        verify(operateLogRecorder).recordSuccess(
                eq("HTTP_TOOL_UPDATE"),
                eq("HTTP_TOOL"),
                eq(7L),
                eq(Map.of(
                        "name", "订单查询",
                        "method", "GET",
                        "status", "ENABLED")));
    }

    /**
     * 验证绑定技能会把提示词、知识库和工具一起解析为运行时能力。
     */
    @Test
    void resolvesBoundSkillRuntimeCapabilities() {
        when(agentRepository.findAgent(3L)).thenReturn(Optional.ofNullable(
                new AgentRepository.AgentRecord(
                        3L,
                        "客服助手",
                        null,
                        "DRAFT",
                        7L,
                        "回答问题",
                        1L,
                        null)));
        when(repository.findAgentSkillIds(3L)).thenReturn(Set.of(31L));
        when(repository.findEnabledSkillIds(Set.of(31L))).thenReturn(Set.of(31L));
        when(repository.findSkill(31L)).thenReturn(Optional.of(new SkillRecord(
                31L,
                "订单售后",
                null,
                """
                {
                  "schemaVersion":1,
                  "name":"订单售后",
                  "prompt":"先检索订单规则",
                  "knowledgeBaseIds":[11],
                  "toolIds":[21]
                }
                """,
                "ENABLED",
                "VALID")));
        when(repository.findEnabledToolIds(Set.of(21L))).thenReturn(Set.of(21L));
        when(knowledgeBaseAvailabilityApi.findAvailableKnowledgeBaseIds(Set.of(11L)))
                .thenReturn(Set.of(11L));

        var capabilities = service.resolveBoundSkillCapabilities(3L);

        assertThat(capabilities.prompt()).isEqualTo("先检索订单规则");
        assertThat(capabilities.knowledgeBaseIds()).containsExactly(11L);
        assertThat(capabilities.toolIds()).containsExactly(21L);
    }

    /**
     * 验证技能声明的启用工具可以参与当前 Agent 运行。
     */
    @Test
    void executesToolDeclaredByBoundSkill() {
        when(agentRepository.findAgent(3L)).thenReturn(Optional.of(
                new AgentRepository.AgentRecord(
                        3L,
                        "客服助手",
                        null,
                        "DRAFT",
                        7L,
                        "回答问题",
                        1L,
                        null)));
        ToolRecord tool = new ToolRecord(
                21L,
                "订单查询",
                null,
                "HTTP",
                "GET",
                "https://api.example.com/orders",
                "[\"api.example.com\"]",
                "{}",
                "{}",
                "{}",
                null,
                1000,
                1000,
                1024,
                1024,
                null,
                null,
                "ENABLED");
        HttpToolResult expected =
                new HttpToolResult(200, objectMapper.createObjectNode().put("orderId", "A-1"));
        when(repository.findBoundEnabledToolIds(3L, Set.of(21L))).thenReturn(Set.of());
        when(repository.findTool(21L)).thenReturn(Optional.of(tool));
        when(executor.execute(any(), eq(Map.of("message", "查询订单"))))
                .thenReturn(expected);

        HttpToolResult result = service.executeBoundTool(
                3L,
                21L,
                Set.of(21L),
                Map.of("message", "查询订单"));

        assertThat(result).isSameAs(expected);
    }

    /**
     * 验证 Agent 工具绑定保存确认策略和稳定顺序。
     */
    @Test
    void savesAgentToolConfirmationPolicyAndOrder() {
        when(agentRepository.findAgent(3L)).thenReturn(Optional.of(
                new AgentRepository.AgentRecord(
                        3L,
                        "客服助手",
                        null,
                        "DRAFT",
                        7L,
                        "回答问题",
                        1L,
                        null)));
        when(repository.findEnabledToolIds(Set.of(21L, 22L))).thenReturn(Set.of(21L, 22L));
        when(repository.findAgentToolBindings(3L)).thenReturn(List.of(
                new ToolSkillRepository.AgentToolBindingRecord(22L, "EACH_CALL", 0),
                new ToolSkillRepository.AgentToolBindingRecord(21L, "NONE", 1)));
        when(repository.findAgentSkillIds(3L)).thenReturn(Set.of());

        var result = service.updateAgentBindings(
                3L,
                new AgentCapabilityCommand(
                        List.of(),
                        List.of(
                                new AgentToolBindingCommand(22L, "EACH_CALL", 0),
                                new AgentToolBindingCommand(21L, "NONE", 1)),
                        List.of()));

        verify(repository).replaceAgentBindings(
                3L,
                List.of(
                        new ToolSkillRepository.AgentToolBindingRecord(
                                22L,
                                "EACH_CALL",
                                0),
                        new ToolSkillRepository.AgentToolBindingRecord(
                                21L,
                                "NONE",
                                1)),
                Set.of());
        assertThat(result.tools())
                .extracting(
                        ToolSkillService.AgentToolBindingView::toolId,
                        ToolSkillService.AgentToolBindingView::confirmationPolicy,
                        ToolSkillService.AgentToolBindingView::toolOrder)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(22L, "EACH_CALL", 0),
                        org.assertj.core.groups.Tuple.tuple(21L, "NONE", 1));
    }

    /**
     * 验证发布快照会把继承策略解析为工具当前默认值并固化风险等级。
     */
    @Test
    void resolvesEffectiveToolBindingsForExecutionSnapshot() {
        when(repository.findAgentToolBindings(3L)).thenReturn(List.of(
                new ToolSkillRepository.AgentToolBindingRecord(21L, "INHERIT", 0)));
        when(repository.findTool(21L)).thenReturn(Optional.of(new ToolRecord(
                21L,
                "订单退款",
                null,
                "BUSINESS_API",
                null,
                "order_query",
                null,
                null,
                null,
                "{}",
                "{}",
                "{}",
                null,
                1000,
                1000,
                1024,
                1024,
                null,
                null,
                "{}",
                "HIGH",
                "EACH_CALL",
                "ENABLED")));

        var bindings = service.resolveExecutionToolBindings(3L, Set.of());

        assertThat(bindings).containsExactly(
                new AgentExecutionSnapshot.ToolBindingConfiguration(
                        21L,
                        "订单退款",
                        "BUSINESS_API",
                        "HIGH",
                        "EACH_CALL",
                        0));
    }

    /**
     * 创建带服务端密文的测试工具记录。
     *
     * @return 工具记录
     */
    private ToolRecord existingTool() {
        return new ToolRecord(
                7L,
                "订单查询",
                null,
                "HTTP",
                null,
                null,
                "GET",
                "https://api.example.com/orders",
                "[\"api.example.com\"]",
                "{}",
                "{}",
                "{}",
                null,
                1000,
                1000,
                1024,
                1024,
                "Authorization",
                "v1:encrypted",
                "{}",
                "LOW",
                "NONE",
                "ENABLED");
    }

    /**
     * 创建含历史明文敏感请求头的工具记录。
     *
     * @return 历史脏工具记录
     */
    private ToolRecord historicalDirtyTool() {
        return new ToolRecord(
                21L,
                "历史订单查询",
                null,
                "HTTP",
                null,
                null,
                "GET",
                "https://api.example.com/orders",
                "[\"api.example.com\"]",
                """
                {
                  "Authorization":"Bearer legacy-secret",
                  "X-API-Key":"legacy-api-key",
                  "X-Trace-Id":"trace-1"
                }
                """,
                "{}",
                "{}",
                null,
                1000,
                1000,
                1024,
                1024,
                null,
                null,
                "{}",
                "LOW",
                "NONE",
                "ENABLED");
    }
}
