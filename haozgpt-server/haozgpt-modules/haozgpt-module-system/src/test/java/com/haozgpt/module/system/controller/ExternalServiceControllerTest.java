package com.haozgpt.module.system.controller;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.module.system.service.ExternalServiceConfigurationService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ExternalServiceControllerTest {

    @Mock
    private ExternalServiceConfigurationService configurationService;

    @Mock
    private CurrentAdministratorApi currentAdministratorApi;

    private MockMvc mockMvc;

    /**
     * 创建只包含外部服务管理接口的测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new ExternalServiceController(
                        configurationService,
                        currentAdministratorApi))
                .build();
    }

    /**
     * 验证外部服务管理接口位于运维路径下。
     */
    @Test
    void listsExternalServicesUnderOperationsPath() throws Exception {
        when(configurationService.list(null)).thenReturn(List.of());

        mockMvc.perform(get(
                        "/api/admin/v1/operations/external-services"))
                .andExpect(status().isOk());
    }
}
