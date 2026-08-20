package com.haozgpt.module.agent.controller;

import com.haozgpt.module.agent.service.AgentRunDetailService;
import com.haozgpt.module.agent.service.AgentRunDetailService.AgentRunDetail;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Agent 运行详情接口。
 */
@Tag(name = "Agent 运行详情")
@RestController
@RequestMapping("/api/admin/v1/agent-runs")
public class AgentRunDetailController {

    private final AgentRunDetailService runDetailService;

    /**
     * 创建运行详情控制器。
     *
     * @param runDetailService 运行详情服务
     */
    public AgentRunDetailController(AgentRunDetailService runDetailService) {
        this.runDetailService = runDetailService;
    }

    /**
     * 查询当前管理员有权查看的运行详情。
     *
     * @param runId 运行主键
     * @return 脱敏运行详情
     */
    @Operation(summary = "查询 Agent 运行详情")
    @GetMapping("/{runId}")
    public AgentRunDetail get(@PathVariable("runId") long runId) {
        return runDetailService.get(runId);
    }
}
