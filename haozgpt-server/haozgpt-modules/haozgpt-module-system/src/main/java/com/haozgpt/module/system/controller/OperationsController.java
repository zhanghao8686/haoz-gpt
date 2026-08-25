package com.haozgpt.module.system.controller;

import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.module.system.service.OperationsOverviewFacade;
import com.haozgpt.module.system.service.OperationsOverviewFacade.CancellationView;
import com.haozgpt.module.system.service.OperationsOverviewFacade.OverviewView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台运行总览和全局任务取消接口。
 */
@Tag(name = "运行任务总览")
@RestController
@RequestMapping("/api/admin/v1/operations")
public class OperationsController {

    private final OperationsOverviewFacade facade;
    private final CurrentAdministratorApi currentAdministratorApi;

    /**
     * 创建运行任务管理接口。
     *
     * @param facade 运行总览 Facade
     * @param currentAdministratorApi 当前管理员接口
     */
    public OperationsController(
            OperationsOverviewFacade facade,
            CurrentAdministratorApi currentAdministratorApi) {
        this.facade = facade;
        this.currentAdministratorApi = currentAdministratorApi;
    }

    /**
     * 查询全局任务总览。
     *
     * @param type 可选任务类型
     * @param state 可选统一任务状态
     * @param from 可选开始时间
     * @param to 可选结束时间
     * @param page 页码
     * @param size 每页数量
     * @return 聚合总览
     */
    @Operation(summary = "查询运行任务总览")
    @GetMapping("/overview")
    public OverviewView overview(
            @RequestParam(name = "type", required = false) String type,
            @RequestParam(name = "state", required = false) String state,
            @RequestParam(name = "from", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            OffsetDateTime from,
            @RequestParam(name = "to", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            OffsetDateTime to,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return facade.overview(type, state, from, to, page, size);
    }

    /**
     * 请求取消一条全局运行任务。
     *
     * @param type 任务类型
     * @param id 任务主键
     * @param request 取消请求
     * @return 幂等取消结果
     */
    @Operation(summary = "取消运行任务")
    @PostMapping("/tasks/{type}/{id}/cancel")
    public CancellationView cancel(
            @PathVariable("type") String type,
            @PathVariable("id") long id,
            @Valid @RequestBody CancelTaskRequest request) {
        return facade.cancel(
                type,
                id,
                currentAdministratorApi.currentAdministratorId(),
                request.reason());
    }

    public record CancelTaskRequest(
            @NotBlank @Size(max = 500) String reason) {
    }
}
