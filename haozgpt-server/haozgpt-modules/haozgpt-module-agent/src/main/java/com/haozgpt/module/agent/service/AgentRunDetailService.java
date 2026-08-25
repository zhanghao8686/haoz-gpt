package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.repository.AgentRunRepository;
import com.haozgpt.module.agent.repository.AgentRunRepository.AgentRunNodeRecord;
import com.haozgpt.module.agent.repository.AgentRunRepository.AgentRunRecord;
import com.haozgpt.module.system.api.CurrentAdministratorApi;
import com.haozgpt.web.error.HaozGptProblemException;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 运行详情查询服务。
 */
@Service
public class AgentRunDetailService {

    private final CurrentAdministratorApi currentAdministratorApi;
    private final AgentRunRepository runRepository;
    private final ObjectMapper objectMapper;

    /**
     * 创建运行详情服务。
     *
     * @param currentAdministratorApi 当前管理员接口
     * @param runRepository 运行仓储
     * @param objectMapper JSON 编解码器
     */
    public AgentRunDetailService(
            CurrentAdministratorApi currentAdministratorApi,
            AgentRunRepository runRepository,
            ObjectMapper objectMapper) {
        this.currentAdministratorApi = currentAdministratorApi;
        this.runRepository = runRepository;
        this.objectMapper = objectMapper;
    }

    /**
     * 查询当前管理员拥有的调试运行详情。
     *
     * @param runId 运行主键
     * @return 已脱敏运行详情
     */
    public AgentRunDetail get(long runId) {
        long ownerUserId = currentAdministratorApi.currentAdministratorId();
        AgentRunRecord run = runRepository.findOwnedDebugRun(
                        runId,
                        ownerUserId)
                .orElseThrow(this::notFound);
        List<AgentRunStep> steps = runRepository.findNodes(runId)
                .stream()
                .map(this::toStep)
                .toList();
        return new AgentRunDetail(
                run.id(),
                run.agentId(),
                run.agentType(),
                run.workflowSource(),
                run.workflowVersion(),
                run.workflowVersion(),
                run.status(),
                run.startedAt(),
                run.completedAt(),
                run.durationMs(),
                run.failedNodeId(),
                run.errorType(),
                run.errorSummary(),
                run.requestId(),
                run.inputSummary(),
                run.finalOutput(),
                run.intentCode(),
                run.intentMethod(),
                run.routeTarget(),
                run.knowledgeHit(),
                run.fallbackApplied(),
                run.modelCallCount(),
                steps);
    }

    /**
     * 将节点记录转换为只包含安全摘要的接口对象。
     *
     * @param node 节点记录
     * @return 节点详情
     */
    private AgentRunStep toStep(AgentRunNodeRecord node) {
        return new AgentRunStep(
                node.sequenceNo(),
                node.nodeId(),
                node.nodeType(),
                node.status(),
                node.startedAt(),
                node.completedAt(),
                node.durationMs(),
                readJson(node.inputSummary()),
                readJson(node.outputSummary()),
                node.errorType(),
                node.errorSummary());
    }

    /**
     * 读取安全摘要 JSON；空值统一返回空对象。
     *
     * @param json JSON 文本
     * @return JSON 摘要
     */
    private JsonNode readJson(String json) {
        if (json == null || json.isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            return objectMapper.readTree(json);
        } catch (JacksonException exception) {
            return objectMapper.createObjectNode();
        }
    }

    /**
     * 创建运行详情不存在错误。
     *
     * @return 资源不存在异常
     */
    private HaozGptProblemException notFound() {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "agent-run-not-found",
                "运行记录不存在",
                "运行记录不存在或无权访问");
    }

    /**
     * 运行详情。
     *
     * @param id 运行主键
     * @param agentId Agent 主键
     * @param agentType Agent 类型
     * @param source 执行来源
     * @param definitionVersion 执行版本
     * @param workflowVersion 兼容版本字段
     * @param status 运行状态
     * @param startedAt 开始时间
     * @param completedAt 完成时间
     * @param durationMs 耗时
     * @param failedNodeId 失败节点
     * @param errorType 错误类型
     * @param errorSummary 错误摘要
     * @param requestId 请求标识
     * @param inputSummary 输入摘要
     * @param finalOutput 最终输出
     * @param intentCode 最终意图编码
     * @param intentMethod 识别方式
     * @param routeTarget 路由目标
     * @param knowledgeHit 是否知识命中
     * @param fallbackApplied 是否采用兜底
     * @param modelCallCount 模型调用数量
     * @param steps 节点步骤
     */
    public record AgentRunDetail(
            long id,
            long agentId,
            String agentType,
            String source,
            long definitionVersion,
            long workflowVersion,
            String status,
            OffsetDateTime startedAt,
            OffsetDateTime completedAt,
            Long durationMs,
            String failedNodeId,
            String errorType,
            String errorSummary,
            String requestId,
            String inputSummary,
            String finalOutput,
            String intentCode,
            String intentMethod,
            String routeTarget,
            Boolean knowledgeHit,
            boolean fallbackApplied,
            int modelCallCount,
            List<AgentRunStep> steps) {

        /**
         * 兼容尚未展示意图和兜底事实的运行详情构造方式。
         *
         * @param id 运行主键
         * @param agentId Agent 主键
         * @param agentType Agent 类型
         * @param source 执行来源
         * @param definitionVersion 执行版本
         * @param workflowVersion 兼容版本字段
         * @param status 运行状态
         * @param startedAt 开始时间
         * @param completedAt 完成时间
         * @param durationMs 耗时
         * @param failedNodeId 失败节点
         * @param errorType 错误类型
         * @param errorSummary 错误摘要
         * @param requestId 请求标识
         * @param inputSummary 输入摘要
         * @param finalOutput 最终输出
         * @param steps 节点步骤
         */
        public AgentRunDetail(
                long id,
                long agentId,
                String agentType,
                String source,
                long definitionVersion,
                long workflowVersion,
                String status,
                OffsetDateTime startedAt,
                OffsetDateTime completedAt,
                Long durationMs,
                String failedNodeId,
                String errorType,
                String errorSummary,
                String requestId,
                String inputSummary,
                String finalOutput,
                List<AgentRunStep> steps) {
            this(
                    id,
                    agentId,
                    agentType,
                    source,
                    definitionVersion,
                    workflowVersion,
                    status,
                    startedAt,
                    completedAt,
                    durationMs,
                    failedNodeId,
                    errorType,
                    errorSummary,
                    requestId,
                    inputSummary,
                    finalOutput,
                    null,
                    null,
                    null,
                    null,
                    false,
                    0,
                    steps);
        }
    }

    /**
     * 节点运行详情。
     *
     * @param sequenceNo 执行序号
     * @param nodeId 节点标识
     * @param nodeType 节点类型
     * @param status 节点状态
     * @param startedAt 开始时间
     * @param completedAt 完成时间
     * @param durationMs 耗时
     * @param inputSummary 输入摘要
     * @param outputSummary 输出摘要
     * @param errorType 错误类型
     * @param errorSummary 错误摘要
     */
    public record AgentRunStep(
            int sequenceNo,
            String nodeId,
            String nodeType,
            String status,
            OffsetDateTime startedAt,
            OffsetDateTime completedAt,
            Long durationMs,
            JsonNode inputSummary,
            JsonNode outputSummary,
            String errorType,
            String errorSummary) {
    }
}
