package com.haozgpt.module.system.controller;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.module.system.service.StorageGovernanceService;
import com.haozgpt.module.system.service.StorageGovernanceService.CleanupApprovalCommand;
import com.haozgpt.module.system.service.StorageGovernanceService.PageView;
import com.haozgpt.module.system.service.StorageGovernanceService.StorageCleanupView;
import com.haozgpt.module.system.service.StorageGovernanceService.StorageIssueView;
import com.haozgpt.module.system.service.StorageGovernanceService.StorageScanCommand;
import com.haozgpt.module.system.service.StorageGovernanceService.StorageScanView;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@ExtendWith(MockitoExtension.class)
class StorageGovernanceControllerTest {

    @Mock
    private StorageGovernanceService service;

    @Mock
    private CurrentAdministratorApi currentAdministratorApi;

    private MockMvc mockMvc;

    /**
     * 创建带统一 Problem Details 的独立 MockMvc。
     */
    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .standaloneSetup(new StorageGovernanceController(
                        service,
                        currentAdministratorApi))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .build();
        org.mockito.Mockito.lenient()
                .when(currentAdministratorApi.currentAdministratorId())
                .thenReturn(7L);
    }

    /**
     * 验证扫描、问题和清理列表契约及筛选参数。
     */
    @Test
    void exposesStorageGovernanceQueries() throws Exception {
        when(service.listScans(1, 20)).thenReturn(
                new PageView<>(1, 20, 1, 1, List.of(scan())));
        when(service.listIssues("ORPHAN", "OPEN", 2, 10))
                .thenReturn(new PageView<>(
                        2,
                        10,
                        11,
                        2,
                        List.of(issue())));
        when(service.listCleanups("WAITING_RETENTION", 1, 20))
                .thenReturn(new PageView<>(
                        1,
                        20,
                        1,
                        1,
                        List.of(cleanup("WAITING_RETENTION"))));

        mockMvc.perform(get(
                        "/api/admin/v1/operations/storage-scans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(11));
        mockMvc.perform(get(
                        "/api/admin/v1/operations/storage-issues")
                        .param("issueType", "ORPHAN")
                        .param("status", "OPEN")
                        .param("page", "2")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(11));
        mockMvc.perform(get(
                        "/api/admin/v1/operations/storage-cleanups")
                        .param("status", "WAITING_RETENTION"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].status")
                        .value("WAITING_RETENTION"));
    }

    /**
     * 验证扫描创建、清理申请和审批请求透传当前管理员。
     */
    @Test
    void exposesStorageGovernanceCommands() throws Exception {
        when(service.createScan(
                7L,
                new StorageScanCommand(
                        "CONSISTENCY",
                        null,
                        "documents/"))).thenReturn(scan());
        when(service.createCleanup(
                41L,
                7L,
                "清理无引用对象")).thenReturn(cleanup("PENDING"));
        when(service.decideCleanup(
                31L,
                7L,
                new CleanupApprovalCommand(
                        true,
                        "批准清理",
                        7))).thenReturn(cleanup(
                                "WAITING_RETENTION"));

        mockMvc.perform(post(
                        "/api/admin/v1/operations/storage-scans")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "scanType": "CONSISTENCY",
                                  "objectPrefix": "documents/"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.operationTaskId").value(21));
        mockMvc.perform(post(
                        "/api/admin/v1/operations/storage-issues/41/cleanups")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"requestReason":"清理无引用对象"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(31));
        mockMvc.perform(post(
                        "/api/admin/v1/operations/storage-cleanups/31/approve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "approved": true,
                                  "decisionNote": "批准清理",
                                  "retentionDays": 7
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status")
                        .value("WAITING_RETENTION"));

        verify(service).createScan(
                7L,
                new StorageScanCommand(
                        "CONSISTENCY",
                        null,
                        "documents/"));
        verify(service).createCleanup(
                41L,
                7L,
                "清理无引用对象");
    }

    /**
     * 验证批准请求的正数保留期在 Controller 信任边界生效。
     */
    @Test
    void rejectsNonPositiveRetentionDays() throws Exception {
        mockMvc.perform(post(
                        "/api/admin/v1/operations/storage-cleanups/31/approve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "approved": true,
                                  "retentionDays": 0
                                }
                                """))
                .andExpect(status().isBadRequest());
    }

    /**
     * 创建固定扫描视图。
     *
     * @return 扫描视图
     */
    private StorageScanView scan() {
        OffsetDateTime now =
                OffsetDateTime.parse("2026-08-21T08:00:00Z");
        return new StorageScanView(
                11L,
                21L,
                "CONSISTENCY",
                "MINIO",
                "haozgpt",
                "documents/",
                null,
                null,
                null,
                0,
                0,
                0,
                0,
                0,
                null,
                now);
    }

    /**
     * 创建固定问题视图。
     *
     * @return 问题视图
     */
    private StorageIssueView issue() {
        OffsetDateTime now =
                OffsetDateTime.parse("2026-08-21T08:00:00Z");
        return new StorageIssueView(
                41L,
                11L,
                "ORPHAN",
                "MINIO",
                "haozgpt",
                "documents/orphan.pdf",
                12L,
                null,
                null,
                null,
                "OPEN",
                null,
                null,
                null,
                now,
                now);
    }

    /**
     * 创建固定清理申请视图。
     *
     * @param status 申请状态
     * @return 清理申请视图
     */
    private StorageCleanupView cleanup(String status) {
        OffsetDateTime now =
                OffsetDateTime.parse("2026-08-21T08:00:00Z");
        return new StorageCleanupView(
                31L,
                41L,
                status,
                "清理无引用对象",
                7L,
                "PENDING".equals(status) ? null : 7L,
                "批准清理",
                "PENDING".equals(status) ? null : now,
                "WAITING_RETENTION".equals(status)
                        ? now.plusDays(7)
                        : null,
                "WAITING_RETENTION".equals(status) ? 51L : null,
                null,
                null,
                now,
                now,
                "ORPHAN",
                "haozgpt",
                "documents/orphan.pdf",
                12L);
    }
}
