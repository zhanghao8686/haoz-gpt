package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.repository.AnalyticsRepository.AnalyticsOverview;
import com.haozgpt.module.agent.service.AnalyticsService;
import com.haozgpt.module.agent.service.AnalyticsService.AnalyticsOverviewQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.OffsetDateTime;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端问答统计接口。
 */
@Tag(name = "问答统计")
@RestController
@RequestMapping("/api/admin/v1/analytics")
public class AnalyticsController {

    private final AnalyticsService service;

    /**
     * 创建问答统计接口。
     *
     * @param service 统计服务
     */
    public AnalyticsController(AnalyticsService service) {
        this.service = service;
    }

    /**
     * 查询问答统计总览。
     *
     * @param createdFrom 开始时间
     * @param createdTo 结束时间
     * @param agentId Agent 主键
     * @param channelId 渠道主键
     * @param knowledgeBaseId 知识库主键
     * @param subjectKeyHash 主体摘要
     * @return 问答总览
     */
    @Operation(summary = "查询问答统计总览")
    @GetMapping("/overview")
    public AnalyticsOverview overview(
            @RequestParam(name = "createdFrom", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            OffsetDateTime createdFrom,
            @RequestParam(name = "createdTo", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            OffsetDateTime createdTo,
            @RequestParam(name = "agentId", required = false) Long agentId,
            @RequestParam(name = "channelId", required = false) Long channelId,
            @RequestParam(name = "knowledgeBaseId", required = false)
            Long knowledgeBaseId,
            @RequestParam(name = "subjectKeyHash", required = false)
            String subjectKeyHash) {
        return service.overview(new AnalyticsOverviewQuery(
                createdFrom,
                createdTo,
                agentId,
                channelId,
                knowledgeBaseId,
                subjectKeyHash));
    }
}
