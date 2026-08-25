package com.haozgpt.module.system.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTask;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskState;
import com.haozgpt.module.system.api.OperationsTaskContributor.TaskStatusCounts;
import com.haozgpt.module.system.service.OperationsOverviewFacade;
import com.haozgpt.module.system.service.OperationsOverviewFacade.CancellationView;
import com.haozgpt.module.system.service.OperationsOverviewFacade.HealthSummary;
import com.haozgpt.module.system.service.OperationsOverviewFacade.OverviewView;
import com.haozgpt.module.system.service.OperationsOverviewFacade.StorageCapacitySummary;
import com.haozgpt.module.system.service.OperationsOverviewFacade.TaskPage;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class OperationsControllerTest {

    @Mock
    private OperationsOverviewFacade facade;

    @Mock
    private CurrentAdministratorApi currentAdministratorApi;

    private MockMvc mockMvc;

    /**
     * 创建只包含运行总览接口的 MVC 测试环境。
     */
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        when(currentAdministratorApi.currentAdministratorId()).thenReturn(7L);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new OperationsController(
                        facade,
                        currentAdministratorApi))
                .setControllerAdvice(new HaozGptProblemDetailsHandler())
                .build();
    }

    /**
     * 验证总览接口严格位于约定路径并透传筛选分页。
     */
    @Test
    void getsOverviewFromRequiredPath() throws Exception {
        when(facade.overview(
                        eq("AGENT_RUN"),
                        eq("RUNNING"),
                        any(OffsetDateTime.class),
                        any(OffsetDateTime.class),
                        eq(2),
                        eq(10)))
                .thenReturn(new OverviewView(
                        new TaskStatusCounts(1, 2, 3, 4, 5),
                        new TaskPage(2, 10, 0, 0, List.of()),
                        new HealthSummary(
                                2,
                                "READY",
                                "15",
                                new StorageCapacitySummary(
                                        "AVAILABLE",
                                        2048L,
                                        null))));

        mockMvc.perform(get("/api/admin/v1/operations/overview")
                        .param("type", "AGENT_RUN")
                        .param("state", "RUNNING")
                        .param("from", "2026-08-21T00:00:00Z")
                        .param("to", "2026-08-22T00:00:00Z")
                        .param("page", "2")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.counts.running").value(2))
                .andExpect(jsonPath("$.health.flywayStatus").value("READY"))
                .andExpect(jsonPath("$.health.flywayVersion").value("15"))
                .andExpect(jsonPath("$.health.storage.status")
                        .value("AVAILABLE"))
                .andExpect(jsonPath("$.health.storage.usedBytes")
                        .value(2048));
    }

    /**
     * 验证取消接口严格位于约定路径并返回幂等标识。
     */
    @Test
    void cancelsTaskFromRequiredPath() throws Exception {
        OffsetDateTime now = OffsetDateTime.parse("2026-08-21T08:00:00Z");
        OperationTask task = new OperationTask(
                "AGENT_RUN",
                11L,
                OperationTaskState.CANCELLED,
                "CANCELLED",
                null,
                null,
                null,
                null,
                null,
                now,
                now,
                now,
                now,
                null,
                false);
        when(facade.cancel(
                        "AGENT_RUN",
                        11L,
                        7L,
                        "任务长时间无响应"))
                .thenReturn(new CancellationView(
                        "AGENT_RUN",
                        11L,
                        false,
                        task));

        mockMvc.perform(post(
                                "/api/admin/v1/operations/tasks"
                                        + "/AGENT_RUN/11/cancel")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {"reason":"任务长时间无响应"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("AGENT_RUN"))
                .andExpect(jsonPath("$.id").value(11))
                .andExpect(jsonPath("$.idempotent").value(false))
                .andExpect(jsonPath("$.task.state").value("CANCELLED"));
    }
}
