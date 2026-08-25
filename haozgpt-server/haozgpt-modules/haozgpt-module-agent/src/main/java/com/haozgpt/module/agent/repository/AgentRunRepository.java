package com.haozgpt.module.agent.repository;

import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTask;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskContribution;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskQuery;
import com.haozgpt.module.system.api.OperationsTaskContributor.OperationTaskState;
import com.haozgpt.module.system.api.OperationsTaskContributor.TaskStatusCounts;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.math.BigDecimal;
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
                null,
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
        return createRun(
                agentId,
                workflowSource,
                workflowVersion,
                requestId,
                sessionId,
                conversationId,
                null,
                null,
                inputSummary);
    }

    /**
     * 创建带渠道和平台 Key 事实的运行记录。
     *
     * @param agentId Agent 主键
     * @param workflowSource 工作流来源
     * @param workflowVersion 工作流版本
     * @param requestId 请求标识
     * @param sessionId 会话标识
     * @param conversationId 持久化会话主键
     * @param channelId 渠道主键
     * @param apiKeyId 平台 API Key 主键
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
            Long channelId,
            Long apiKeyId,
            String inputSummary) {
        return jdbcClient.sql(
                        """
                        INSERT INTO agent_run (
                            agent_id, workflow_source, workflow_version,
                            request_id, trace_id, session_id, conversation_id,
                            channel_id, api_key_id, input_summary
                        )
                        VALUES (
                            :agentId, :workflowSource, :workflowVersion,
                            :requestId, :requestId, :sessionId, :conversationId,
                            :channelId, :apiKeyId, CAST(:inputSummary AS JSONB)
                        )
                        RETURNING id
                        """)
                .param("agentId", agentId)
                .param("workflowSource", workflowSource)
                .param("workflowVersion", workflowVersion)
                .param("requestId", requestId)
                .param("sessionId", sessionId)
                .param("conversationId", conversationId)
                .param("channelId", channelId)
                .param("apiKeyId", apiKeyId)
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
     * 按知识节点幂等保存每个知识库的召回、命中和引用事实。
     *
     * @param runId 运行主键
     * @param nodeId 知识节点标识
     * @param usages 知识库使用事实
     */
    public void saveKnowledgeUsages(
            long runId,
            String nodeId,
            List<KnowledgeUsageRecord> usages) {
        for (KnowledgeUsageRecord usage : usages) {
            jdbcClient.sql(
                            """
                            INSERT INTO agent_run_knowledge_usage (
                                run_id, run_node_id, knowledge_base_id,
                                retrieved_count, hit_count, citation_count,
                                maximum_score, score_type, used_in_answer
                            )
                            SELECT
                                :runId, node.id, :knowledgeBaseId,
                                :retrievedCount, :hitCount, :citationCount,
                                :maximumScore, :scoreType, :usedInAnswer
                            FROM agent_run_node node
                            WHERE node.run_id = :runId
                              AND node.node_id = :nodeId
                            ON CONFLICT (run_node_id, knowledge_base_id)
                            DO UPDATE SET
                                retrieved_count = EXCLUDED.retrieved_count,
                                hit_count = EXCLUDED.hit_count,
                                citation_count = EXCLUDED.citation_count,
                                maximum_score = EXCLUDED.maximum_score,
                                score_type = EXCLUDED.score_type,
                                used_in_answer = EXCLUDED.used_in_answer
                            """)
                    .param("runId", runId)
                    .param("nodeId", nodeId)
                    .param("knowledgeBaseId", usage.knowledgeBaseId())
                    .param("retrievedCount", usage.retrievedCount())
                    .param("hitCount", usage.hitCount())
                    .param("citationCount", usage.citationCount())
                    .param("maximumScore", usage.maximumScore())
                    .param("scoreType", usage.scoreType())
                    .param("usedInAnswer", usage.usedInAnswer())
                    .update();
        }
    }

    /**
     * 根据运行全部知识使用事实更新是否存在有效知识命中。
     *
     * @param runId 运行主键
     */
    public void updateKnowledgeHit(long runId) {
        jdbcClient.sql(
                        """
                        UPDATE agent_run
                        SET knowledge_hit = EXISTS (
                            SELECT 1
                            FROM agent_run_knowledge_usage usage
                            WHERE usage.run_id = :runId
                              AND usage.hit_count > 0
                        )
                        WHERE id = :runId
                        """)
                .param("runId", runId)
                .update();
    }

    /**
     * 保存本次运行最终采用的意图和目标。
     *
     * @param runId 运行主键
     * @param intentCode 意图编码
     * @param intentMethod 识别方式
     * @param routeTarget 路由目标
     */
    public void updateRoutingFacts(
            long runId,
            String intentCode,
            String intentMethod,
            String routeTarget) {
        jdbcClient.sql(
                        """
                        UPDATE agent_run
                        SET intent_code = :intentCode,
                            intent_method = :intentMethod,
                            route_target = :routeTarget
                        WHERE id = :runId
                        """)
                .param("runId", runId)
                .param("intentCode", intentCode)
                .param("intentMethod", intentMethod)
                .param("routeTarget", routeTarget)
                .update();
    }

    /**
     * 更新本次运行是否采用知识未命中兜底。
     *
     * @param runId 运行主键
     * @param fallbackApplied 是否采用兜底
     */
    public void updateFallbackApplied(long runId, boolean fallbackApplied) {
        jdbcClient.sql(
                        """
                        UPDATE agent_run
                        SET fallback_applied = :fallbackApplied
                        WHERE id = :runId
                        """)
                .param("runId", runId)
                .param("fallbackApplied", fallbackApplied)
                .update();
    }

    /**
     * 增加本次运行的模型调用数量。
     *
     * @param runId 运行主键
     */
    public void incrementModelCallCount(long runId) {
        jdbcClient.sql(
                        """
                        UPDATE agent_run
                        SET model_call_count = model_call_count + 1
                        WHERE id = :runId
                        """)
                .param("runId", runId)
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
                          AND cancel_requested_at IS NULL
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
     * 记录运行取消请求，供当前进程执行器在阶段边界停止。
     *
     * @param runId 运行主键
     * @return 是否仍处于可取消状态
     */
    public boolean requestCancellation(long runId) {
        return requestCancellation(runId, null, "用户请求停止运行");
    }

    /**
     * 记录管理员运行取消请求和审计信息。
     *
     * @param runId 运行主键
     * @param administratorId 可选管理员主键
     * @param reason 取消原因
     * @return 是否仍处于可取消状态
     */
    public boolean requestCancellation(
            long runId,
            Long administratorId,
            String reason) {
        return jdbcClient.sql(
                        """
                        UPDATE agent_run
                        SET cancel_requested_at = COALESCE(
                                cancel_requested_at,
                                CURRENT_TIMESTAMP
                            ),
                            cancelled_by_user_id = COALESCE(
                                cancelled_by_user_id,
                                :administratorId
                            ),
                            cancel_reason = COALESCE(
                                cancel_reason,
                                :reason
                            )
                        WHERE id = :runId
                          AND status = 'RUNNING'
                        """)
                .param("runId", runId)
                .param(
                        "administratorId",
                        administratorId,
                        java.sql.Types.BIGINT)
                .param("reason", reason)
                .update() == 1;
    }

    /**
     * 将当前进程已无法接管的取消请求直接收敛为取消终态。
     *
     * @param runId 运行主键
     * @return 是否完成状态转换
     */
    public boolean cancelRequestedRun(long runId) {
        return jdbcClient.sql(
                        """
                        UPDATE agent_run
                        SET status = 'CANCELLED',
                            failed_node_id = NULL,
                            final_output = NULL,
                            error_type = 'administrator-cancelled',
                            error_summary = '管理员已取消运行',
                            completed_at = CURRENT_TIMESTAMP,
                            duration_ms = GREATEST(
                                0,
                                (
                                    EXTRACT(
                                        EPOCH FROM (
                                            CURRENT_TIMESTAMP - started_at
                                        )
                                    ) * 1000
                                )::BIGINT
                            )
                        WHERE id = :runId
                          AND status = 'RUNNING'
                          AND cancel_requested_at IS NOT NULL
                        """)
                .param("runId", runId)
                .update() == 1;
    }

    /**
     * 查询 Agent 运行对全局任务总览的贡献。
     *
     * @param query 统一任务查询
     * @return Agent 运行贡献
     */
    public OperationTaskContribution findOperationTasks(
            OperationTaskQuery query) {
        List<OperationTask> items = jdbcClient.sql(
                        """
                        SELECT id, agent_id, status, started_at,
                               completed_at, error_summary,
                               cancel_requested_at
                        FROM agent_run
                        WHERE (
                            CAST(:from AS TIMESTAMPTZ) IS NULL
                            OR started_at >= :from
                        )
                          AND (
                            CAST(:to AS TIMESTAMPTZ) IS NULL
                            OR started_at < :to
                          )
                          AND (
                            CAST(:status AS VARCHAR) IS NULL
                            OR status = :status
                          )
                        ORDER BY started_at DESC, id DESC
                        LIMIT :limit
                        """)
                .param(
                        "from",
                        query.from(),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param(
                        "to",
                        query.to(),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param(
                        "status",
                        query.sourceStatus(),
                        java.sql.Types.VARCHAR)
                .param("limit", query.limit())
                .query((resultSet, rowNumber) -> mapOperationTask(resultSet))
                .list();
        long[] counts = jdbcClient.sql(
                        """
                        SELECT COUNT(*) AS total,
                               0::BIGINT AS queued,
                               COUNT(*) FILTER (
                                   WHERE status = 'RUNNING'
                               ) AS running,
                               COUNT(*) FILTER (
                                   WHERE status = 'FAILED'
                               ) AS failed,
                               COUNT(*) FILTER (
                                   WHERE status = 'CANCELLED'
                               ) AS cancelled,
                               COUNT(*) FILTER (
                                   WHERE status = 'SUCCEEDED'
                               ) AS completed,
                               COUNT(*) FILTER (
                                   WHERE status = 'FAILED'
                                     AND EXISTS (
                                         SELECT 1
                                         FROM agent_run_node node
                                         WHERE node.run_id = agent_run.id
                                           AND node.status = 'FAILED'
                                           AND node.node_type = 'LLM'
                                           AND node.error_summary = '模型调用失败'
                                     )
                               ) AS model_failures
                        FROM agent_run
                        WHERE (
                            CAST(:from AS TIMESTAMPTZ) IS NULL
                            OR started_at >= :from
                        )
                          AND (
                            CAST(:to AS TIMESTAMPTZ) IS NULL
                            OR started_at < :to
                          )
                          AND (
                            CAST(:status AS VARCHAR) IS NULL
                            OR status = :status
                          )
                        """)
                .param(
                        "from",
                        query.from(),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param(
                        "to",
                        query.to(),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param(
                        "status",
                        query.sourceStatus(),
                        java.sql.Types.VARCHAR)
                .query((resultSet, rowNumber) -> new long[]{
                        resultSet.getLong("total"),
                        resultSet.getLong("queued"),
                        resultSet.getLong("running"),
                        resultSet.getLong("failed"),
                        resultSet.getLong("cancelled"),
                        resultSet.getLong("completed"),
                        resultSet.getLong("model_failures")})
                .single();
        return new OperationTaskContribution(
                items,
                counts[0],
                new TaskStatusCounts(
                        counts[1],
                        counts[2],
                        counts[3],
                        counts[4],
                        counts[5]),
                counts[6]);
    }

    /**
     * 查询一条 Agent 运行的统一任务详情。
     *
     * @param runId 运行主键
     * @return 统一任务详情
     */
    public Optional<OperationTask> findOperationTask(long runId) {
        return jdbcClient.sql(
                        """
                        SELECT id, agent_id, status, started_at,
                               completed_at, error_summary,
                               cancel_requested_at
                        FROM agent_run
                        WHERE id = :runId
                        """)
                .param("runId", runId)
                .query((resultSet, rowNumber) -> mapOperationTask(resultSet))
                .optional();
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
                               run.intent_code, run.intent_method,
                               run.route_target, run.knowledge_hit,
                               run.fallback_applied, run.model_call_count,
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
     * 判断开放运行是否属于指定会话、Agent 和 API Key。
     *
     * @param runId 运行主键
     * @param conversationId 会话主键
     * @param agentId Agent 主键
     * @param apiKeyId API Key 主键
     * @return 是否属于当前开放调用
     */
    public boolean isOwnedOpenApiRun(
            long runId,
            long conversationId,
            long agentId,
            long apiKeyId) {
        return jdbcClient.sql(
                        """
                        SELECT EXISTS (
                            SELECT 1
                            FROM agent_run
                            WHERE id = :runId
                              AND conversation_id = :conversationId
                              AND agent_id = :agentId
                              AND api_key_id = :apiKeyId
                        )
                        """)
                .param("runId", runId)
                .param("conversationId", conversationId)
                .param("agentId", agentId)
                .param("apiKeyId", apiKeyId)
                .query(Boolean.class)
                .single();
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
                               run.error_type, run.error_summary,
                               run.intent_code, run.intent_method,
                               run.route_target, run.knowledge_hit,
                               run.fallback_applied, run.model_call_count,
                               run.duration_ms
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
                          AND (
                              :status = 'CANCELLED'
                              OR cancel_requested_at IS NULL
                          )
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
     * 将 Agent 运行查询行转换为统一任务详情。
     *
     * @param resultSet 查询结果
     * @return 统一任务详情
     * @throws SQLException 字段读取失败
     */
    private OperationTask mapOperationTask(ResultSet resultSet)
            throws SQLException {
        String status = resultSet.getString("status");
        OperationTaskState state = switch (status) {
            case "RUNNING" -> OperationTaskState.RUNNING;
            case "FAILED" -> OperationTaskState.FAILED;
            case "CANCELLED" -> OperationTaskState.CANCELLED;
            default -> OperationTaskState.COMPLETED;
        };
        OffsetDateTime startedAt = resultSet.getObject(
                "started_at",
                OffsetDateTime.class);
        OffsetDateTime completedAt = resultSet.getObject(
                "completed_at",
                OffsetDateTime.class);
        return new OperationTask(
                "AGENT_RUN",
                resultSet.getLong("id"),
                state,
                status,
                "RUNNING".equals(status) ? "MODEL_STREAM" : "COMPLETED",
                null,
                null,
                "AGENT",
                Long.toString(resultSet.getLong("agent_id")),
                startedAt,
                startedAt,
                completedAt,
                completedAt == null ? startedAt : completedAt,
                resultSet.getString("error_summary"),
                "RUNNING".equals(status)
                        && resultSet.getObject(
                                "cancel_requested_at",
                                OffsetDateTime.class) == null);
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
                resultSet.getString("intent_code"),
                resultSet.getString("intent_method"),
                resultSet.getString("route_target"),
                resultSet.getObject("knowledge_hit", Boolean.class),
                resultSet.getBoolean("fallback_applied"),
                resultSet.getInt("model_call_count"),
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
            String intentCode,
            String intentMethod,
            String routeTarget,
            Boolean knowledgeHit,
            boolean fallbackApplied,
            int modelCallCount,
            Long durationMs) {

        /**
         * 兼容尚未读取意图和兜底事实的完整运行记录构造方式。
         *
         * @param id 运行主键
         * @param agentId Agent 主键
         * @param workflowSource 工作流来源
         * @param workflowVersion 工作流版本
         * @param agentType Agent 类型
         * @param conversationId 会话主键
         * @param requestId 请求标识
         * @param sessionId 会话标识
         * @param inputSummary 输入摘要
         * @param startedAt 开始时间
         * @param completedAt 完成时间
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
            this(
                    id,
                    agentId,
                    workflowSource,
                    workflowVersion,
                    agentType,
                    conversationId,
                    requestId,
                    sessionId,
                    inputSummary,
                    startedAt,
                    completedAt,
                    status,
                    failedNodeId,
                    finalOutput,
                    errorType,
                    errorSummary,
                    null,
                    null,
                    null,
                    null,
                    false,
                    0,
                    durationMs);
        }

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
                    null,
                    null,
                    null,
                    null,
                    false,
                    0,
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

    /**
     * 单个知识库在一次知识节点中的使用事实。
     *
     * @param knowledgeBaseId 知识库主键
     * @param retrievedCount 召回数量
     * @param hitCount 命中数量
     * @param citationCount 引用数量
     * @param maximumScore 最高分
     * @param scoreType 分数类型
     * @param usedInAnswer 是否进入回答上下文
     */
    public record KnowledgeUsageRecord(
            long knowledgeBaseId,
            int retrievedCount,
            int hitCount,
            int citationCount,
            BigDecimal maximumScore,
            String scoreType,
            boolean usedInAnswer) {
    }

}
