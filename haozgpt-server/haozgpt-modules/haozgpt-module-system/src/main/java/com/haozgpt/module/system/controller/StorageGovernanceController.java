package com.haozgpt.module.system.controller;

import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.module.system.service.StorageGovernanceService;
import com.haozgpt.module.system.service.StorageGovernanceService.CleanupApprovalCommand;
import com.haozgpt.module.system.service.StorageGovernanceService.PageView;
import com.haozgpt.module.system.service.StorageGovernanceService.StorageCleanupView;
import com.haozgpt.module.system.service.StorageGovernanceService.StorageIssueView;
import com.haozgpt.module.system.service.StorageGovernanceService.StorageScanCommand;
import com.haozgpt.module.system.service.StorageGovernanceService.StorageScanView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 对象存储扫描、问题和孤儿清理审批管理接口。
 */
@Tag(name = "对象存储治理")
@RestController
@RequestMapping("/api/admin/v1/operations")
public class StorageGovernanceController {

    private final StorageGovernanceService service;
    private final CurrentAdministratorApi currentAdministratorApi;

    /**
     * 创建对象存储治理控制器。
     *
     * @param service 存储治理服务
     * @param currentAdministratorApi 当前管理员接口
     */
    public StorageGovernanceController(
            StorageGovernanceService service,
            CurrentAdministratorApi currentAdministratorApi) {
        this.service = service;
        this.currentAdministratorApi = currentAdministratorApi;
    }

    /**
     * 分页查询存储扫描历史。
     *
     * @param page 页码
     * @param size 每页数量
     * @return 扫描分页
     */
    @Operation(summary = "查询存储扫描")
    @GetMapping("/storage-scans")
    public PageView<StorageScanView> listScans(
            @RequestParam(name = "page", defaultValue = "1")
            int page,
            @RequestParam(name = "size", defaultValue = "20")
            int size) {
        return service.listScans(page, size);
    }

    /**
     * 创建存储快照或一致性扫描。
     *
     * @param request 扫描请求
     * @return 已创建扫描
     */
    @Operation(summary = "创建存储扫描")
    @PostMapping("/storage-scans")
    @ResponseStatus(HttpStatus.CREATED)
    public StorageScanView createScan(
            @Valid @RequestBody StorageScanRequest request) {
        return service.createScan(
                currentAdministratorApi.currentAdministratorId(),
                request.toCommand());
    }

    /**
     * 按问题类型和状态分页查询存储问题。
     *
     * @param issueType 可选问题类型
     * @param status 可选问题状态
     * @param page 页码
     * @param size 每页数量
     * @return 问题分页
     */
    @Operation(summary = "查询存储问题")
    @GetMapping("/storage-issues")
    public PageView<StorageIssueView> listIssues(
            @RequestParam(name = "issueType", required = false)
            String issueType,
            @RequestParam(name = "status", required = false)
            String status,
            @RequestParam(name = "page", defaultValue = "1")
            int page,
            @RequestParam(name = "size", defaultValue = "20")
            int size) {
        return service.listIssues(
                issueType,
                status,
                page,
                size);
    }

    /**
     * 为开放孤儿问题创建清理申请。
     *
     * @param issueId 存储问题主键
     * @param request 申请请求
     * @return 清理申请
     */
    @Operation(summary = "创建孤儿对象清理申请")
    @PostMapping("/storage-issues/{issueId}/cleanups")
    @ResponseStatus(HttpStatus.CREATED)
    public StorageCleanupView createCleanup(
            @PathVariable("issueId") long issueId,
            @Valid @RequestBody StorageCleanupRequest request) {
        return service.createCleanup(
                issueId,
                currentAdministratorApi.currentAdministratorId(),
                request.requestReason());
    }

    /**
     * 按状态分页查询清理申请。
     *
     * @param status 可选申请状态
     * @param page 页码
     * @param size 每页数量
     * @return 清理申请分页
     */
    @Operation(summary = "查询存储清理申请")
    @GetMapping("/storage-cleanups")
    public PageView<StorageCleanupView> listCleanups(
            @RequestParam(name = "status", required = false)
            String status,
            @RequestParam(name = "page", defaultValue = "1")
            int page,
            @RequestParam(name = "size", defaultValue = "20")
            int size) {
        return service.listCleanups(status, page, size);
    }

    /**
     * 批准或拒绝清理申请。
     *
     * @param cleanupId 清理申请主键
     * @param request 审批请求
     * @return 当前清理申请
     */
    @Operation(summary = "审批存储清理申请")
    @PostMapping("/storage-cleanups/{cleanupId}/approve")
    public StorageCleanupView decideCleanup(
            @PathVariable("cleanupId") long cleanupId,
            @Valid @RequestBody StorageCleanupApprovalRequest request) {
        return service.decideCleanup(
                cleanupId,
                currentAdministratorApi.currentAdministratorId(),
                request.toCommand());
    }

    @Schema(name = "StorageScanRequest")
    public record StorageScanRequest(
            @NotBlank String scanType,
            @Size(max = 128) String bucket,
            @Size(max = 512) String objectPrefix) {

        /**
         * 转换为扫描命令。
         *
         * @return 扫描命令
         */
        public StorageScanCommand toCommand() {
            return new StorageScanCommand(
                    scanType,
                    bucket,
                    objectPrefix);
        }
    }

    @Schema(name = "StorageCleanupRequest")
    public record StorageCleanupRequest(
            @NotBlank @Size(max = 1000) String requestReason) {
    }

    @Schema(name = "StorageCleanupApprovalRequest")
    public record StorageCleanupApprovalRequest(
            @NotNull Boolean approved,
            @Size(max = 1000) String decisionNote,
            @Positive Integer retentionDays) {

        /**
         * 转换为清理审批命令。
         *
         * @return 清理审批命令
         */
        public CleanupApprovalCommand toCommand() {
            return new CleanupApprovalCommand(
                    approved,
                    decisionNote,
                    retentionDays);
        }
    }
}
