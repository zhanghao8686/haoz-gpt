package com.haozgpt.module.system.controller;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.module.system.service.ArchiveService;
import com.haozgpt.module.system.service.ArchiveService.BatchView;
import com.haozgpt.module.system.service.ArchiveService.PolicyCommand;
import com.haozgpt.module.system.service.ArchiveService.PolicyView;
import com.haozgpt.module.system.service.StorageGovernanceService.PageView;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@ExtendWith(MockitoExtension.class)
class ArchiveControllerTest {

    @Mock
    private ArchiveService service;

    @Mock
    private CurrentAdministratorApi currentAdministratorApi;

    private MockMvc mockMvc;

    /**
     * 创建带统一 Problem Details 的独立 MockMvc。
     */
    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .standaloneSetup(new ArchiveController(
                        service,
                        currentAdministratorApi))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .build();
    }

    /**
     * 验证资源类型和三个查询接口保持固定响应形状。
     */
    @Test
    void exposesSortedTypesAndPagedQueries() throws Exception {
        when(service.resourceTypes()).thenReturn(List.of(
                "AGENT_RUN",
                "WEBHOOK_DELIVERY"));
        when(service.listPolicies(1, 20)).thenReturn(
                new PageView<>(1, 20, 1, 1, List.of(policy())));
        when(service.listBatches(11L, 2, 10)).thenReturn(
                new PageView<>(2, 10, 11, 2, List.of(batch(31L))));
        when(service.listItems(21L, 1, 20)).thenReturn(
                new PageView<>(1, 20, 0, 0, List.of()));

        mockMvc.perform(get(
                        "/api/admin/v1/operations/archive-resource-types"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0]").value("AGENT_RUN"))
                .andExpect(jsonPath("$[1]").value("WEBHOOK_DELIVERY"));
        mockMvc.perform(get(
                        "/api/admin/v1/operations/archive-policies"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.totalPages").value(1))
                .andExpect(jsonPath("$.items[0].resourceType")
                        .value("AGENT_RUN"));
        mockMvc.perform(get(
                        "/api/admin/v1/operations/archive-batches")
                        .param("policyId", "11")
                        .param("page", "2")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].operationTaskId")
                        .value(31));
        mockMvc.perform(get(
                        "/api/admin/v1/operations/archive-batches/21/items"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray());
    }

    /**
     * 验证创建、预览、执行和可选恢复请求透传当前管理员。
     */
    @Test
    void exposesArchiveCommandsWithCurrentAdministrator() throws Exception {
        when(currentAdministratorApi.currentAdministratorId())
                .thenReturn(7L);
        PolicyCommand command = new PolicyCommand(
                "历史运行",
                "AGENT_RUN",
                30,
                "MANUAL",
                null,
                Map.of("limit", 25),
                "MINIO",
                "archive-bucket",
                "archive",
                true);
        when(service.createPolicy(7L, command)).thenReturn(policy());
        when(service.preview(11L, 7L)).thenReturn(batch(null));
        when(service.execute(21L, 7L)).thenReturn(batch(31L));
        when(service.restore(21L, 7L, List.of("41", "42")))
                .thenReturn(batch(32L));

        mockMvc.perform(post(
                        "/api/admin/v1/operations/archive-policies")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "历史运行",
                                  "resourceType": "AGENT_RUN",
                                  "retentionDays": 30,
                                  "executionMode": "MANUAL",
                                  "selectionConfig": {"limit": 25},
                                  "storageType": "MINIO",
                                  "archiveBucket": "archive-bucket",
                                  "archivePrefix": "archive",
                                  "enabled": true
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(11));
        mockMvc.perform(post(
                        "/api/admin/v1/operations/archive-policies/11/preview"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PREVIEWED"));
        mockMvc.perform(post(
                        "/api/admin/v1/operations/archive-batches/21/execute"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.operationTaskId").value(31));
        mockMvc.perform(post(
                        "/api/admin/v1/operations/archive-batches/21/restore")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"resourceIds":["41","42"]}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.operationTaskId").value(32));
        mockMvc.perform(post(
                        "/api/admin/v1/operations/archive-batches/21/restore"))
                .andExpect(status().isOk());

        verify(service).createPolicy(7L, command);
        verify(service).preview(11L, 7L);
        verify(service).execute(21L, 7L);
        verify(service).restore(21L, 7L, List.of("41", "42"));
        verify(service).restore(21L, 7L, null);
    }

    /**
     * 创建固定策略视图。
     *
     * @return 策略视图
     */
    private PolicyView policy() {
        OffsetDateTime now =
                OffsetDateTime.parse("2026-08-22T03:00:00Z");
        return new PolicyView(
                11L,
                "历史运行",
                "AGENT_RUN",
                30,
                "MANUAL",
                null,
                Map.of("limit", 25),
                "MINIO",
                "archive-bucket",
                "archive",
                true,
                7L,
                now,
                now);
    }

    /**
     * 创建固定批次视图。
     *
     * @param operationTaskId 可选运维任务主键
     * @return 批次视图
     */
    private BatchView batch(Long operationTaskId) {
        OffsetDateTime now =
                OffsetDateTime.parse("2026-08-22T03:00:00Z");
        return new BatchView(
                21L,
                11L,
                operationTaskId == null ? "PREVIEWED" : "SUCCEEDED",
                now.minusDays(1),
                now.minusHours(1),
                2,
                120L,
                "archive-bucket",
                "archive/21/manifest.json",
                "a".repeat(64),
                operationTaskId,
                7L,
                7L,
                now,
                now,
                now,
                null,
                now,
                now);
    }
}
