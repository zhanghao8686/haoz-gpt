package com.haozgpt.module.agent.controller;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.haozgpt.module.agent.repository.mapper.AgentUsageMapper;
import com.haozgpt.module.agent.repository.mapper.AgentUsageMapper.UsageRecordRow;
import com.haozgpt.module.agent.repository.mapper.AgentUsageMapper.UsageSummaryRow;
import com.haozgpt.web.error.HaozGptProblemException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "账号使用记录")
@Validated
@RestController
@RequestMapping("/api/admin/v1/account/usage")
public class AgentUsageController {

    private final AgentUsageMapper usageMapper;

    /**
     * 创建账号使用记录接口。
     *
     * @param usageMapper 运行记录查询 Mapper
     */
    public AgentUsageController(AgentUsageMapper usageMapper) {
        this.usageMapper = usageMapper;
    }

    /**
     * 查询真实 Agent 运行汇总和分页明细。
     *
     * @param range 时间范围
     * @param page 页码
     * @param size 每页数量
     * @return 使用记录响应
     */
    @Operation(summary = "查询账号使用记录")
    @GetMapping
    public UsageResponse getUsage(
            @RequestParam(name = "range", defaultValue = "30D") String range,
            @RequestParam(name = "page", defaultValue = "1") @Min(1) int page,
            @RequestParam(name = "size", defaultValue = "20")
            @Min(1) @Max(100) int size) {
        OffsetDateTime startedAfter = resolveStartedAfter(range);
        UsageSummaryRow summary = usageMapper.selectSummary(startedAfter);
        IPage<UsageRecordRow> records = usageMapper.selectUsagePage(
                Page.of(page, size),
                startedAfter);
        return new UsageResponse(
                range,
                new UsageSummaryResponse(
                        summary.totalRuns(),
                        summary.succeededRuns(),
                        summary.failedRuns(),
                        summary.cancelledRuns(),
                        summary.averageDurationMs()),
                records.getCurrent(),
                records.getSize(),
                records.getTotal(),
                records.getPages(),
                records.getRecords().stream().map(this::toResponse).toList());
    }

    /**
     * 将时间范围转换为查询开始时间。
     *
     * @param range 时间范围
     * @return 查询开始时间，全部范围返回空值
     */
    private OffsetDateTime resolveStartedAfter(String range) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        return switch (range) {
            case "7D" -> now.minusDays(7);
            case "30D" -> now.minusDays(30);
            case "ALL" -> null;
            default -> throw new HaozGptProblemException(
                    HttpStatus.BAD_REQUEST,
                    "invalid-usage-range",
                    "使用记录范围无效",
                    "时间范围只支持 7D、30D 或 ALL");
        };
    }

    /**
     * 将运行查询行转换为接口响应。
     *
     * @param row 运行查询行
     * @return 运行明细响应
     */
    private UsageRecordResponse toResponse(UsageRecordRow row) {
        return new UsageRecordResponse(
                row.id(),
                row.agentId(),
                row.agentName(),
                row.workflowSource(),
                row.workflowVersion(),
                row.status(),
                row.startedAt(),
                row.durationMs(),
                row.requestId());
    }

    public record UsageResponse(
            String range,
            UsageSummaryResponse summary,
            long page,
            long size,
            long total,
            long totalPages,
            List<UsageRecordResponse> records) {
    }

    public record UsageSummaryResponse(
            long totalRuns,
            long succeededRuns,
            long failedRuns,
            long cancelledRuns,
            long averageDurationMs) {
    }

    public record UsageRecordResponse(
            long id,
            long agentId,
            String agentName,
            String workflowSource,
            long workflowVersion,
            String status,
            OffsetDateTime startedAt,
            Long durationMs,
            String requestId) {
    }
}
