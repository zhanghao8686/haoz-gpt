package com.haozgpt.module.system.controller;

import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.module.system.service.ArchiveService;
import com.haozgpt.module.system.service.ArchiveService.BatchView;
import com.haozgpt.module.system.service.ArchiveService.ItemView;
import com.haozgpt.module.system.service.ArchiveService.PolicyCommand;
import com.haozgpt.module.system.service.ArchiveService.PolicyView;
import com.haozgpt.module.system.service.StorageGovernanceService.PageView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 历史数据归档策略、批次执行和恢复管理接口。
 */
@Tag(name = "历史数据归档")
@RestController
@RequestMapping("/api/admin/v1/operations")
public class ArchiveController {

    private final ArchiveService service;
    private final CurrentAdministratorApi currentAdministratorApi;

    /**
     * 创建归档管理控制器。
     *
     * @param service 归档服务
     * @param currentAdministratorApi 当前管理员接口
     */
    public ArchiveController(
            ArchiveService service,
            CurrentAdministratorApi currentAdministratorApi) {
        this.service = service;
        this.currentAdministratorApi = currentAdministratorApi;
    }

    /**
     * 查询按字典序排列的归档资源类型。
     *
     * @return 资源类型
     */
    @Operation(summary = "查询归档资源类型")
    @GetMapping("/archive-resource-types")
    public List<String> resourceTypes() {
        return service.resourceTypes();
    }

    /**
     * 分页查询归档策略。
     *
     * @param page 页码
     * @param size 每页数量
     * @return 策略分页
     */
    @Operation(summary = "查询归档策略")
    @GetMapping("/archive-policies")
    public PageView<PolicyView> listPolicies(
            @RequestParam(name = "page", defaultValue = "1")
            int page,
            @RequestParam(name = "size", defaultValue = "20")
            int size) {
        return service.listPolicies(page, size);
    }

    /**
     * 创建归档策略。
     *
     * @param request 策略请求
     * @return 已创建策略
     */
    @Operation(summary = "创建归档策略")
    @PostMapping("/archive-policies")
    @ResponseStatus(HttpStatus.CREATED)
    public PolicyView createPolicy(
            @Valid @RequestBody ArchivePolicyRequest request) {
        return service.createPolicy(
                currentAdministratorApi.currentAdministratorId(),
                request.toCommand());
    }

    /**
     * 更新归档策略启停状态。
     *
     * @param policyId 策略主键
     * @param request 启停请求
     * @return 更新后的策略
     */
    @Operation(summary = "更新归档策略启停状态")
    @PutMapping("/archive-policies/{policyId}/enabled")
    public PolicyView setPolicyEnabled(
            @PathVariable("policyId") long policyId,
            @Valid @RequestBody ArchivePolicyEnabledRequest request) {
        return service.setPolicyEnabled(
                policyId,
                request.enabled());
    }

    /**
     * 创建一次归档预览批次。
     *
     * @param policyId 策略主键
     * @return 预览批次
     */
    @Operation(summary = "预览归档策略")
    @PostMapping("/archive-policies/{policyId}/preview")
    @ResponseStatus(HttpStatus.CREATED)
    public BatchView preview(
            @PathVariable("policyId") long policyId) {
        return service.preview(
                policyId,
                currentAdministratorApi.currentAdministratorId());
    }

    /**
     * 分页查询归档批次。
     *
     * @param policyId 可选策略主键
     * @param page 页码
     * @param size 每页数量
     * @return 批次分页
     */
    @Operation(summary = "查询归档批次")
    @GetMapping("/archive-batches")
    public PageView<BatchView> listBatches(
            @RequestParam(name = "policyId", required = false)
            Long policyId,
            @RequestParam(name = "page", defaultValue = "1")
            int page,
            @RequestParam(name = "size", defaultValue = "20")
            int size) {
        return service.listBatches(policyId, page, size);
    }

    /**
     * 分页查询归档批次条目。
     *
     * @param batchId 批次主键
     * @param page 页码
     * @param size 每页数量
     * @return 归档项分页
     */
    @Operation(summary = "查询归档批次条目")
    @GetMapping("/archive-batches/{batchId}/items")
    public PageView<ItemView> listItems(
            @PathVariable("batchId") long batchId,
            @RequestParam(name = "page", defaultValue = "1")
            int page,
            @RequestParam(name = "size", defaultValue = "20")
            int size) {
        return service.listItems(batchId, page, size);
    }

    /**
     * 批准并执行归档批次。
     *
     * @param batchId 批次主键
     * @return 已关联导出任务的批次
     */
    @Operation(summary = "执行归档批次")
    @PostMapping("/archive-batches/{batchId}/execute")
    public BatchView execute(
            @PathVariable("batchId") long batchId) {
        return service.execute(
                batchId,
                currentAdministratorApi.currentAdministratorId());
    }

    /**
     * 创建整批或选择恢复任务。
     *
     * @param batchId 批次主键
     * @param request 可选恢复请求
     * @return 已关联恢复任务的批次
     */
    @Operation(summary = "恢复归档批次")
    @PostMapping("/archive-batches/{batchId}/restore")
    public BatchView restore(
            @PathVariable("batchId") long batchId,
            @Valid @RequestBody(required = false)
            ArchiveRestoreRequest request) {
        return service.restore(
                batchId,
                currentAdministratorApi.currentAdministratorId(),
                request == null ? null : request.resourceIds());
    }

    @Schema(name = "ArchivePolicyRequest")
    public record ArchivePolicyRequest(
            @NotBlank @Size(max = 100) String name,
            @NotBlank @Size(max = 64) String resourceType,
            @Positive int retentionDays,
            @NotBlank @Size(max = 16) String executionMode,
            @Size(max = 100) String scheduleCron,
            Map<String, Object> selectionConfig,
            @NotBlank @Size(max = 16) String storageType,
            @NotBlank @Size(max = 128) String archiveBucket,
            @NotBlank @Size(max = 512) String archivePrefix,
            @NotNull Boolean enabled) {

        /**
         * 转换为归档策略命令。
         *
         * @return 策略命令
         */
        public PolicyCommand toCommand() {
            return new PolicyCommand(
                    name,
                    resourceType,
                    retentionDays,
                    executionMode,
                    scheduleCron,
                    selectionConfig,
                    storageType,
                    archiveBucket,
                    archivePrefix,
                    enabled);
        }
    }

    @Schema(name = "ArchivePolicyEnabledRequest")
    public record ArchivePolicyEnabledRequest(
            @NotNull Boolean enabled) {
    }

    @Schema(name = "ArchiveRestoreRequest")
    public record ArchiveRestoreRequest(
            @Size(max = 1000)
            List<@NotBlank @Size(max = 128) String> resourceIds) {
    }
}
