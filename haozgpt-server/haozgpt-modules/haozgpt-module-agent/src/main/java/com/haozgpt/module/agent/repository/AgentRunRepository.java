package com.haozgpt.module.agent.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AgentRunRepository {

    private final JdbcClient jdbcClient;

    /**
     * 创建 Agent 运行仓储。
     *
     * @param jdbcClient JDBC 客户端
     */
    public AgentRunRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 创建运行记录并返回主键。
     *
     * @param agentId Agent 主键
     * @param workflowSource 工作流来源
     * @param workflowVersion 工作流版本
     * @param requestId 请求标识
     * @param inputSummary 已脱敏输入摘要 JSON
     * @return 运行主键
     */
    public long createRun(
            long agentId,
            String workflowSource,
            long workflowVersion,
            String requestId,
            String inputSummary) {
        return createRun(
                agentId,
                workflowSource,
                workflowVersion,
                requestId,
                null,
                null,
                inputSummary);
    }

    /**
     * 创建带会话标识的运行记录并返回主键。
     *
     * @param agentId Agent 主键
     * @param workflowSource 工作流来源
     * @param workflowVersion 工作流版本
     * @param requestId 请求标识
     * @param sessionId 会话标识
     * @param inputSummary 已脱敏输入摘要 JSON
     * @return 运行主键
     */
    public long createRun(
            long agentId,
            String workflowSource,
            long workflowVersion,
            String requestId,
            String sessionId,
            String inputSummary) {
        return createRun(
                agentId,
                workflowSource,
                workflowVersion,
                requestId,
                sessionId,
                null,
                inputSummary);
    }

    /**
     * 创建直接关联持久化会话的运行记录。
     *
     * @param agentId Agent 主键
     * @param workflowSource 工作流来源
     * @param workflowVersion 工作流版本
     * @param requestId 请求标识
     * @param sessionId 会话标识
     * @param conversationId 持久化会话主键
     * @param inputSummary 已脱敏输入摘要 JSON
     * @return 运行主键
     */
    public long createRun(
            long agentId,
            String workflowSource,
            long workflowVersion,
            String requestId,
            String sessionId,
            Long conversationId,
            String inputSummary) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_run (
                            agent_id, workflow_source, workflow_version,
                            request_id, session_id, conversation_id, input_summary
                        )
                        VALUES (
                            :agentId, :workflowSource, :workflowVersion,
                            :requestId, :sessionId, :conversationId,
                            CAST(:inputSummary AS JSONB)
                        )
                        RETURNING id
                        """)
                .param("agentId", agentId)
                .param("workflowSource", workflowSource)
                .param("workflowVersion", workflowVersion)
                .param("requestId", requestId)
                .param("sessionId", sessionId)
                .param("conversationId", conversationId)
                .param("inputSummary", inputSummary)
                .query(Long.class)
                .single();
    }

    /**
     * 记录节点开始执行。
     *
     * @param runId 运行主键
     * @param sequenceNo 实际执行顺序
     * @param nodeId 节点标识
     * @param nodeType 节点类型
     * @param inputSummary 已脱敏输入摘要 JSON
     */
    public void startNode(
            long runId,
            int sequenceNo,
            String nodeId,
            String nodeType,
            String inputSummary) {
        jdbcClient.sql(
                        """
                        INSERT INTO agent_run_node (
                            run_id, sequence_no, node_id, node_type, input_summary
                        )
                        VALUES (
                            :runId, :sequenceNo, :nodeId, :nodeType,
                            CAST(:inputSummary AS JSONB)
                        )
                        """)
                .param("runId", runId)
                .param("sequenceNo", sequenceNo)
                .param("nodeId", nodeId)
                .param("nodeType", nodeType)
                .param("inputSummary", inputSummary)
                .update();
    }

    /**
     * 标记节点成功并保存脱敏输出摘要。
     *
     * @param runId 运行主键
     * @param nodeId 节点标识
     * @param outputSummary 已脱敏输出摘要 JSON
     * @param durationMs 节点耗时
     */
    public void completeNode(
            long runId,
            String nodeId,
            String outputSummary,
            long durationMs) {
        jdbcClient.sql(
                        """
                        UPDATE agent_run_node
                        SET status = 'SUCCEEDED',
                            output_summary = CAST(:outputSummary AS JSONB),
                            completed_at = CURRENT_TIMESTAMP,
                            duration_ms = :durationMs
                        WHERE run_id = :runId
                          AND node_id = :nodeId
                        """)
                .param("runId", runId)
                .param("nodeId", nodeId)
                .param("outputSummary", outputSummary)
                .param("durationMs", durationMs)
                .update();
    }

    /**
     * 标记节点失败并保存稳定错误。
     *
     * @param runId 运行主键
     * @param nodeId 节点标识
     * @param errorType 稳定错误类型
     * @param errorSummary 已脱敏错误摘要
     * @param durationMs 节点耗时
     */
    public void failNode(
            long runId,
            String nodeId,
            String errorType,
            String errorSummary,
            long durationMs) {
        jdbcClient.sql(
                        """
                        UPDATE agent_run_node
                        SET status = 'FAILED',
                            error_type = :errorType,
                            error_summary = :errorSummary,
                            completed_at = CURRENT_TIMESTAMP,
                            duration_ms = :durationMs
                        WHERE run_id = :runId
                          AND node_id = :nodeId
                        """)
                .param("runId", runId)
                .param("nodeId", nodeId)
                .param("errorType", errorType)
                .param("errorSummary", errorSummary)
                .param("durationMs", durationMs)
                .update();
    }

    /**
     * 标记运行成功。
     *
     * @param runId 运行主键
     * @param finalOutput 已脱敏最终输出
     * @param durationMs 运行耗时
     * @return 是否从运行中转换为成功
     */
    public boolean completeRun(long runId, String finalOutput, long durationMs) {
        return jdbcClient.sql(
                        """
                        UPDATE agent_run
                        SET status = 'SUCCEEDED',
                            final_output = :finalOutput,
                            failed_node_id = NULL,
                            error_type = NULL,
                            error_summary = NULL,
                            completed_at = CURRENT_TIMESTAMP,
                            duration_ms = :durationMs
                        WHERE id = :runId
                          AND status = 'RUNNING'
                        """)
                .param("runId", runId)
                .param("finalOutput", finalOutput)
                .param("durationMs", durationMs)
                .update() == 1;
    }

    /**
     * 标记运行失败。
     *
     * @param runId 运行主键
     * @param failedNodeId 失败节点标识
     * @param errorType 稳定错误类型
     * @param errorSummary 已脱敏错误摘要
     * @param durationMs 运行耗时
     * @return 是否从运行中转换为失败
     */
    public boolean failRun(
            long runId,
            String failedNodeId,
            String errorType,
            String errorSummary,
            long durationMs) {
        return finishRun(
                runId,
                "FAILED",
                failedNodeId,
                errorType,
                errorSummary,
                durationMs);
    }

    /**
     * 标记客户端断开导致的运行取消。
     *
     * @param runId 运行主键
     * @param failedNodeId 中断时节点标识
     * @param durationMs 运行耗时
     * @return 是否从运行中转换为取消
     */
    public boolean cancelRun(long runId, String failedNodeId, long durationMs) {
        return finishRun(
                runId,
                "CANCELLED",
                failedNodeId,
                "client-disconnected",
                "客户端已断开连接",
                durationMs);
    }

    /**
     * 查询一条运行记录。
     *
     * @param runId 运行主键
     * @return 运行记录
     */
    public Optional<AgentRunRecord> findRun(long runId) {
        return jdbcClient.sql(
                        """
                        SELECT run.id, run.agent_id, run.workflow_source,
                               run.workflow_version,
                               agent.agent_type,
                               run.conversation_id, run.request_id,
                               run.session_id, run.input_summary::text,
                               run.started_at, run.completed_at,
                               run.status, run.failed_node_id, run.final_output,
                               run.error_type, run.error_summary,
                               run.duration_ms
                        FROM agent_run run
                        JOIN agent_definition agent ON agent.id = run.agent_id
                        WHERE run.id = :runId
                        """)
                .param("runId", runId)
                .query(this::mapRun)
                .optional();
    }

    /**
     * 查询当前管理员拥有的调试运行记录。
     *
     * @param runId 运行主键
     * @param ownerUserId 管理员主键
     * @return 调试运行记录
     */
    public Optional<AgentRunRecord> findOwnedDebugRun(
            long runId,
            long ownerUserId) {
        return jdbcClient.sql(
                        """
                        SELECT run.id, run.agent_id, run.workflow_source,
                               run.workflow_version, agent.agent_type,
                               run.conversation_id, run.request_id,
                               run.session_id, run.input_summary::text,
                               run.started_at, run.completed_at, run.status,
                               run.failed_node_id, run.final_output,
                               run.error_type, run.error_summary, run.duration_ms
                        FROM agent_run run
                        JOIN agent_definition agent
                          ON agent.id = run.agent_id
                        JOIN agent_conversation conversation
                          ON conversation.id = run.conversation_id
                        WHERE run.id = :runId
                          AND conversation.owner_user_id = :ownerUserId
                          AND conversation.conversation_scope = 'DEBUG'
                        """)
                .param("runId", runId)
                .param("ownerUserId", ownerUserId)
                .query(this::mapRun)
                .optional();
    }

    /**
     * 查询一次运行的节点执行记录。
     *
     * @param runId 运行主键
     * @return 节点执行记录
     */
    public List<AgentRunNodeRecord> findNodes(long runId) {
        return jdbcClient.sql(
                        """
                SELECT run_id, sequence_no, node_id, node_type,
                               status, input_summary::text,
                               output_summary::text, error_type,
                               error_summary, started_at, completed_at, duration_ms
                        FROM agent_run_node
                        WHERE run_id = :runId
                        ORDER BY sequence_no
                        """)
                .param("runId", runId)
                .query(this::mapNode)
                .list();
    }

    /**
     * 用指定终态结束运行。
     *
     * @param runId 运行主键
     * @param status 终态
     * @param failedNodeId 失败节点标识
     * @param errorType 稳定错误类型
     * @param errorSummary 已脱敏错误摘要
     * @param durationMs 运行耗时
     * @return 是否完成状态转换
     */
    private boolean finishRun(
            long runId,
            String status,
            String failedNodeId,
            String errorType,
            String errorSummary,
            long durationMs) {
        return jdbcClient.sql(
                        """
                        UPDATE agent_run
                        SET status = :status,
                            failed_node_id = :failedNodeId,
                            final_output = NULL,
                            error_type = :errorType,
                            error_summary = :errorSummary,
                            completed_at = CURRENT_TIMESTAMP,
                            duration_ms = :durationMs
                        WHERE id = :runId
                          AND status = 'RUNNING'
                        """)
                .param("runId", runId)
                .param("status", status)
                .param("failedNodeId", failedNodeId)
                .param("errorType", errorType)
                .param("errorSummary", errorSummary)
                .param("durationMs", durationMs)
                .update() == 1;
    }

    /**
     * 将查询行转换为运行记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 运行记录
     * @throws SQLException 字段读取失败
     */
    private AgentRunRecord mapRun(ResultSet resultSet, int rowNumber) throws SQLException {
        return new AgentRunRecord(
                resultSet.getLong("id"),
                resultSet.getLong("agent_id"),
                resultSet.getString("workflow_source"),
                resultSet.getLong("workflow_version"),
                resultSet.getString("agent_type"),
                nullableLong(resultSet, "conversation_id"),
                resultSet.getString("request_id"),
                resultSet.getString("session_id"),
                resultSet.getString("input_summary"),
                resultSet.getObject("started_at", OffsetDateTime.class),
                resultSet.getObject("completed_at", OffsetDateTime.class),
                resultSet.getString("status"),
                resultSet.getString("failed_node_id"),
                resultSet.getString("final_output"),
                resultSet.getString("error_type"),
                resultSet.getString("error_summary"),
                nullableLong(resultSet, "duration_ms"));
    }

    /**
     * 将查询行转换为节点执行记录。
     *
     * @param resultSet 查询结果
     * @param rowNumber 行号
     * @return 节点执行记录
     * @throws SQLException 字段读取失败
     */
    private AgentRunNodeRecord mapNode(ResultSet resultSet, int rowNumber) throws SQLException {
        return new AgentRunNodeRecord(
                resultSet.getLong("run_id"),
                resultSet.getInt("sequence_no"),
                resultSet.getString("node_id"),
                resultSet.getString("node_type"),
                resultSet.getString("status"),
                resultSet.getString("input_summary"),
                resultSet.getString("output_summary"),
                resultSet.getString("error_type"),
                resultSet.getString("error_summary"),
                resultSet.getObject("started_at", OffsetDateTime.class),
                resultSet.getObject("completed_at", OffsetDateTime.class),
                nullableLong(resultSet, "duration_ms"));
    }

    /**
     * 读取可空 BIGINT。
     *
     * @param resultSet 查询结果
     * @param column 字段名
     * @return 长整数或空值
     * @throws SQLException 字段读取失败
     */
    private Long nullableLong(ResultSet resultSet, String column) throws SQLException {
        long value = resultSet.getLong(column);
        return resultSet.wasNull() ? null : value;
    }

    public record AgentRunRecord(
            long id,
            long agentId,
            String workflowSource,
            long workflowVersion,
            String agentType,
            Long conversationId,
            String requestId,
            String sessionId,
            String inputSummary,
            OffsetDateTime startedAt,
            OffsetDateTime completedAt,
            String status,
            String failedNodeId,
            String finalOutput,
            String errorType,
            String errorSummary,
            Long durationMs) {

        /**
         * 兼容旧仓储测试和调用方的运行记录构造方式。
         *
         * @param id 运行主键
         * @param agentId Agent 主键
         * @param workflowSource 工作流来源
         * @param workflowVersion 工作流版本
         * @param requestId 请求标识
         * @param sessionId 会话标识
         * @param inputSummary 输入摘要
         * @param status 运行状态
         * @param failedNodeId 失败节点
         * @param finalOutput 最终输出
         * @param errorType 错误类型
         * @param errorSummary 错误摘要
         * @param durationMs 运行耗时
         */
        public AgentRunRecord(
                long id,
                long agentId,
                String workflowSource,
                long workflowVersion,
                String requestId,
                String sessionId,
                String inputSummary,
                String status,
                String failedNodeId,
                String finalOutput,
                String errorType,
                String errorSummary,
                Long durationMs) {
            this(
                    id,
                    agentId,
                    workflowSource,
                    workflowVersion,
                    "WORKFLOW",
                    null,
                    requestId,
                    sessionId,
                    inputSummary,
                    null,
                    null,
                    status,
                    failedNodeId,
                    finalOutput,
                    errorType,
                    errorSummary,
                    durationMs);
        }
    }

    public record AgentRunNodeRecord(
            long runId,
            int sequenceNo,
            String nodeId,
            String nodeType,
            String status,
            String inputSummary,
            String outputSummary,
            String errorType,
            String errorSummary,
            OffsetDateTime startedAt,
            OffsetDateTime completedAt,
            Long durationMs) {

        /**
         * 兼容旧节点记录构造方式。
         *
         * @param runId 运行主键
         * @param sequenceNo 执行序号
         * @param nodeId 节点标识
         * @param nodeType 节点类型
         * @param status 节点状态
         * @param inputSummary 输入摘要
         * @param outputSummary 输出摘要
         * @param errorType 错误类型
         * @param errorSummary 错误摘要
         * @param durationMs 节点耗时
         */
        public AgentRunNodeRecord(
                long runId,
                int sequenceNo,
                String nodeId,
                String nodeType,
                String status,
                String inputSummary,
                String outputSummary,
                String errorType,
                String errorSummary,
                Long durationMs) {
            this(
                    runId,
                    sequenceNo,
                    nodeId,
                    nodeType,
                    status,
                    inputSummary,
                    outputSummary,
                    errorType,
                    errorSummary,
                    null,
                    null,
                    durationMs);
        }
    }

}
