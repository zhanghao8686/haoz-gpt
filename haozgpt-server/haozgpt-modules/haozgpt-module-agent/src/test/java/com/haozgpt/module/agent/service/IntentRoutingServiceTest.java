package com.haozgpt.module.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.haozgpt.module.agent.repository.AgentRepository;
import com.haozgpt.module.agent.repository.IntentRouteRepository;
import com.haozgpt.module.agent.service.AgentExecutionSnapshot.IntentRouteDefinition;
import com.haozgpt.module.agent.service.AgentExecutionSnapshot.RoutingConfiguration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class IntentRoutingServiceTest {

    private final AgentRepository agentRepository = mock(AgentRepository.class);
    private final IntentRouteRepository repository = mock(IntentRouteRepository.class);
    private final AgentModelInvoker modelInvoker = mock(AgentModelInvoker.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private IntentRoutingService service;

    /**
     * 创建受控的意图路由服务。
     */
    @BeforeEach
    void setUp() {
        service = new IntentRoutingService(
                agentRepository,
                repository,
                modelInvoker,
                objectMapper);
    }

    /**
     * 验证安全规则优先于普通高优先级规则，避免被正常问答链路绕过。
     */
    @Test
    void prioritizesSafetyRulesBeforeNormalRoutes() {
        RoutingConfiguration configuration = new RoutingConfiguration(
                true,
                null,
                "KNOWLEDGE_FIRST",
                null,
                List.of(
                        route(
                                1L,
                                "PRODUCT",
                                "RULE",
                                "KNOWLEDGE_QA",
                                100,
                                false,
                                "退款"),
                        route(
                                2L,
                                "SENSITIVE",
                                "RULE",
                                "SAFETY_SENSITIVE",
                                1,
                                false,
                                "退款")));

        var result = service.detect(configuration, 7L, "退款密码怎么获取");

        assertThat(result.intentCode()).isEqualTo("SENSITIVE");
        assertThat(result.method()).isEqualTo("RULE");
        assertThat(result.targetType()).isEqualTo("SAFETY_SENSITIVE");
        assertThat(result.modelCalled()).isFalse();
        verifyNoInteractions(modelInvoker);
    }

    /**
     * 验证混合识别在规则未命中后调用模型，并只接受已配置的意图编码。
     */
    @Test
    void usesModelAfterHybridRuleMiss() {
        IntentRouteDefinition route = route(
                3L,
                "HUMAN",
                "HYBRID",
                "HUMAN_SERVICE",
                10,
                false,
                "人工");
        RoutingConfiguration configuration = new RoutingConfiguration(
                true,
                9L,
                "KNOWLEDGE_FIRST",
                null,
                List.of(route));
        when(modelInvoker.detectIntent(eq(9L), eq("我要找客服"), anyList()))
                .thenReturn("HUMAN");

        var result = service.detect(configuration, 7L, "我要找客服");

        assertThat(result.intentCode()).isEqualTo("HUMAN");
        assertThat(result.method()).isEqualTo("HYBRID");
        assertThat(result.targetType()).isEqualTo("HUMAN_SERVICE");
        assertThat(result.modelCalled()).isTrue();
    }

    /**
     * 验证模型返回未知编码时使用唯一默认路由。
     */
    @Test
    void fallsBackToDefaultRouteWhenModelReturnsUnknownCode() {
        IntentRouteDefinition modelRoute = route(
                4L,
                "BUSINESS",
                "MODEL",
                "BUSINESS_CONSULT",
                10,
                false,
                null);
        IntentRouteDefinition defaultRoute = route(
                5L,
                "DEFAULT",
                "RULE",
                "SMALL_TALK",
                0,
                true,
                null);
        RoutingConfiguration configuration = new RoutingConfiguration(
                true,
                null,
                "KNOWLEDGE_FIRST",
                null,
                List.of(modelRoute, defaultRoute));
        when(modelInvoker.detectIntent(7L, "你好", List.of(modelRoute)))
                .thenReturn("UNKNOWN");

        var result = service.detect(configuration, 7L, "你好");

        assertThat(result.intentCode()).isEqualTo("DEFAULT");
        assertThat(result.method()).isEqualTo("DEFAULT");
        assertThat(result.targetType()).isEqualTo("SMALL_TALK");
        assertThat(result.modelCalled()).isTrue();
    }

    /**
     * 创建测试用意图路由定义。
     *
     * @param id 路由主键
     * @param intentCode 意图编码
     * @param recognitionMode 识别方式
     * @param targetType 目标类型
     * @param priority 优先级
     * @param defaultRoute 是否默认路由
     * @param keyword 可选关键词
     * @return 路由定义
     */
    private IntentRouteDefinition route(
            long id,
            String intentCode,
            String recognitionMode,
            String targetType,
            int priority,
            boolean defaultRoute,
            String keyword) {
        var recognitionConfig = objectMapper.createObjectNode().put("schemaVersion", 1);
        if (keyword != null) {
            recognitionConfig.putArray("keywords").add(keyword);
        }
        return new IntentRouteDefinition(
                id,
                intentCode,
                intentCode,
                null,
                recognitionMode,
                recognitionConfig,
                targetType,
                objectMapper.createObjectNode(),
                priority,
                true,
                defaultRoute);
    }
}
