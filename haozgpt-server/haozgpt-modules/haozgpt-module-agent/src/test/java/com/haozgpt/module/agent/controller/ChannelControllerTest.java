package com.haozgpt.module.agent.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.agent.service.ChannelService;
import com.haozgpt.module.agent.service.ChannelService.ChannelPage;
import com.haozgpt.module.agent.service.ChannelService.ChannelView;
import com.haozgpt.module.agent.service.ChannelService.SelfCheckView;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;

class ChannelControllerTest {

    @Mock
    private ChannelService service;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private MockMvc mockMvc;

    /**
     * 创建只包含渠道管理接口的 MVC 测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders.standaloneSetup(new ChannelController(service))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .build();
    }

    /**
     * 验证渠道分页、增删改查和自检接口保持稳定契约。
     */
    @Test
    void managesChannelsThroughAdminApi() throws Exception {
        ChannelView channel = channel();
        when(service.list(any())).thenReturn(new ChannelPage(
                1, 20, 1L, 1L, List.of(channel)));
        when(service.get(7L)).thenReturn(channel);
        when(service.create(any())).thenReturn(channel);
        when(service.update(any(Long.class), any())).thenReturn(channel);
        when(service.selfCheck(7L)).thenReturn(new SelfCheckView(
                7L, "SUCCEEDED", OffsetDateTime.parse("2026-08-20T08:00:00Z"), null));

        mockMvc.perform(get("/api/admin/v1/channels")
                        .param("agentId", "3")
                        .param("status", "ENABLED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].channelKey").value("web-key"));
        mockMvc.perform(get("/api/admin/v1/channels/7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessPolicy").value("ANONYMOUS"));

        String request = objectMapper.writeValueAsString(
                new ChannelController.ChannelRequest(
                        "官网咨询",
                        "WEB",
                        3L,
                        "CURRENT",
                        null,
                        true,
                        "ANONYMOUS",
                        "你好",
                        "暂时无法回答",
                        60,
                        1000,
                        List.of("127.0.0.1/32"),
                        List.of("example.com"),
                        1,
                        objectMapper.createObjectNode(),
                        null,
                        Set.of(11L)));
        mockMvc.perform(post("/api/admin/v1/channels")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(7));
        mockMvc.perform(put("/api/admin/v1/channels/7")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("官网咨询"));
        mockMvc.perform(post("/api/admin/v1/channels/7/self-check"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));
        mockMvc.perform(delete("/api/admin/v1/channels/7"))
                .andExpect(status().isNoContent());

        verify(service).delete(7L);
    }

    /**
     * 创建控制器契约使用的渠道视图。
     *
     * @return 渠道视图
     */
    private ChannelView channel() {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-20T08:00:00Z");
        return new ChannelView(
                7L,
                "web-key",
                "官网咨询",
                "WEB",
                3L,
                "CURRENT",
                null,
                1L,
                "ENABLED",
                "ANONYMOUS",
                "你好",
                "暂时无法回答",
                60,
                1000,
                List.of("127.0.0.1/32"),
                List.of("example.com"),
                1,
                objectMapper.createObjectNode(),
                false,
                "UNTESTED",
                null,
                null,
                Set.of(11L),
                now,
                now);
    }
}
