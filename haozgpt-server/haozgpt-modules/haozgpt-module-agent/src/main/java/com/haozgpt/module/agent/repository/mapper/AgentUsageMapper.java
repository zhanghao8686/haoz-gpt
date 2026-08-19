package com.haozgpt.module.agent.repository.mapper;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.time.OffsetDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface AgentUsageMapper {

    /**
     * 汇总指定时间范围内的真实 Agent 运行记录。
     *
     * @param startedAfter 可选开始时间
     * @return 运行汇总
     */
    @Select("""
            <script>
            SELECT COUNT(*) AS totalRuns,
                   COUNT(*) FILTER (WHERE run.status = 'SUCCEEDED') AS succeededRuns,
                   COUNT(*) FILTER (WHERE run.status = 'FAILED') AS failedRuns,
                   COUNT(*) FILTER (WHERE run.status = 'CANCELLED') AS cancelledRuns,
                   CAST(COALESCE(AVG(run.duration_ms), 0) AS BIGINT) AS averageDurationMs
            FROM agent_run run
            <if test="startedAfter != null">
            WHERE run.started_at &gt;= #{startedAfter}
            </if>
            </script>
            """)
    UsageSummaryRow selectSummary(
            @Param("startedAfter") OffsetDateTime startedAfter);

    /**
     * 分页查询指定时间范围内的真实 Agent 运行记录。
     *
     * @param page 分页参数
     * @param startedAfter 可选开始时间
     * @return 运行明细分页
     */
    @Select("""
            <script>
            SELECT run.id,
                   run.agent_id AS agentId,
                   agent.name AS agentName,
                   run.workflow_source AS workflowSource,
                   run.workflow_version AS workflowVersion,
                   run.status,
                   run.started_at AS startedAt,
                   run.duration_ms AS durationMs,
                   run.request_id AS requestId
            FROM agent_run run
            JOIN agent_definition agent ON agent.id = run.agent_id
            <if test="startedAfter != null">
            WHERE run.started_at &gt;= #{startedAfter}
            </if>
            ORDER BY run.started_at DESC, run.id DESC
            </script>
            """)
    IPage<UsageRecordRow> selectUsagePage(
            Page<UsageRecordRow> page,
            @Param("startedAfter") OffsetDateTime startedAfter);

    record UsageSummaryRow(
            long totalRuns,
            long succeededRuns,
            long failedRuns,
            long cancelledRuns,
            long averageDurationMs) {
    }

    record UsageRecordRow(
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
