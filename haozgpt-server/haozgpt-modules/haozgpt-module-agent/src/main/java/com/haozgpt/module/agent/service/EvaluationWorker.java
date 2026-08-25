package com.haozgpt.module.agent.service;

import com.haozgpt.ai.core.model.ChatResult;
import com.haozgpt.module.agent.repository.AgentRunRepository;
import com.haozgpt.module.agent.repository.AgentRunRepository.AgentRunRecord;
import com.haozgpt.module.agent.repository.EvaluationRepository;
import com.haozgpt.module.agent.repository.EvaluationRepository.EvaluationLease;
import com.haozgpt.module.agent.repository.EvaluationRepository.EvaluationResultRecord;
import com.haozgpt.module.agent.service.PublicationService.PublishedExecution;
import java.lang.management.ManagementFactory;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
public class EvaluationWorker {

    private static final Duration LEASE_DURATION = Duration.ofMinutes(2);
    private static final Duration RUN_TIMEOUT = Duration.ofMinutes(10);
    private static final Duration RUN_POLL_INTERVAL = Duration.ofMillis(100);
    private static final int MAX_ERROR_CHARACTERS = 512;
    private static final Set<String> TERMINAL_RUN_STATUSES =
            Set.of("SUCCEEDED", "FAILED", "CANCELLED");

    private final EvaluationRepository repository;
    private final PublicationService publicationService;
    private final AgentRunService agentRunService;
    private final AgentRunRepository agentRunRepository;
    private final AgentModelInvoker modelInvoker;
    private final AgentRunSanitizer sanitizer;
    private final ObjectMapper objectMapper;
    private final String workerId =
            ManagementFactory.getRuntimeMXBean().getName();

    /**
     * 创建批量评测 Worker。
     *
     * @param repository 评测仓储
     * @param publicationService 发布服务
     * @param agentRunService Agent 运行服务
     * @param agentRunRepository Agent 运行仓储
     * @param modelInvoker 模型调用器
     * @param sanitizer 脱敏器
     * @param objectMapper JSON 编解码器
     */
    public EvaluationWorker(
            EvaluationRepository repository,
            PublicationService publicationService,
            AgentRunService agentRunService,
            AgentRunRepository agentRunRepository,
            AgentModelInvoker modelInvoker,
            AgentRunSanitizer sanitizer,
            ObjectMapper objectMapper) {
        this.repository = repository;
        this.publicationService = publicationService;
        this.agentRunService = agentRunService;
        this.agentRunRepository = agentRunRepository;
        this.modelInvoker = modelInvoker;
        this.sanitizer = sanitizer;
        this.objectMapper = objectMapper;
    }

    /**
     * 定时领取并执行一个自动评测批次。
     */
    @Scheduled(
            fixedDelayString = "${haozgpt.evaluation.poll-interval:1000}",
            initialDelayString = "${haozgpt.evaluation.initial-delay:5000}")
    public void processNext() {
        repository.claimNext(workerId, Instant.now(), LEASE_DURATION)
                .ifPresent(this::process);
    }

    /**
     * 执行当前租约中的全部待处理样本。
     *
     * @param lease 当前评测租约
     */
    private void process(EvaluationLease lease) {
        PublishedExecution publication = publicationService.resolvePublishedRun(
                lease.agentId(),
                lease.publicationVersion());
        for (EvaluationResultRecord result
                : repository.findPendingResults(lease)) {
            if (!repository.renewLease(
                    lease,
                    Instant.now(),
                    LEASE_DURATION)) {
                return;
            }
            if (!processResult(lease, publication, result)) {
                return;
            }
        }
        repository.finishRun(lease);
    }

    /**
     * 执行并评分单个评测样本。
     *
     * @param lease 当前评测租约
     * @param publication 固定发布执行快照
     * @param result 当前样本结果
     * @return 是否仍可继续当前批次
     */
    private boolean processResult(
            EvaluationLease lease,
            PublishedExecution publication,
            EvaluationResultRecord result) {
        Long agentRunId = null;
        try {
            String question = requiredSnapshotText(
                    result.sampleSnapshot(),
                    "question",
                    "评测问题");
            agentRunId = agentRunService.startPublishedDetachedRun(
                    publication.snapshot(),
                    publication.versionNo(),
                    question,
                    "evaluation-" + lease.runId() + "-" + result.id());
            if (!repository.attachAgentRun(
                    lease,
                    result.id(),
                    agentRunId)) {
                agentRunService.requestCancellation(agentRunId);
                return false;
            }
            AgentRunRecord agentRun = waitForRun(lease, agentRunId);
            Score score = score(lease, result, agentRun.finalOutput());
            return repository.completeResult(
                    lease,
                    result.id(),
                    agentRun.finalOutput(),
                    agentRunId,
                    score.ruleScore(),
                    score.llmScore(),
                    score.evidence());
        } catch (LeaseLostException exception) {
            if (agentRunId != null) {
                agentRunService.requestCancellation(agentRunId);
            }
            return false;
        } catch (RuntimeException exception) {
            return repository.failResult(
                    lease,
                    result.id(),
                    errorSummary(exception));
        }
    }

    /**
     * 等待 Agent 运行进入成功终态并在等待期间续租。
     *
     * @param lease 当前评测租约
     * @param agentRunId Agent 运行主键
     * @return 成功运行记录
     */
    private AgentRunRecord waitForRun(
            EvaluationLease lease,
            long agentRunId) {
        Instant deadline = Instant.now().plus(RUN_TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            if (!repository.renewLease(
                    lease,
                    Instant.now(),
                    LEASE_DURATION)) {
                throw new LeaseLostException();
            }
            AgentRunRecord run = agentRunRepository.findRun(agentRunId)
                    .orElse(null);
            if (run == null || !TERMINAL_RUN_STATUSES.contains(run.status())) {
                sleep();
                continue;
            }
            if (!"SUCCEEDED".equals(run.status())) {
                throw new IllegalStateException(
                        run.errorSummary() == null
                                ? "Agent 评测运行失败"
                                : run.errorSummary());
            }
            if (run.finalOutput() == null) {
                throw new IllegalStateException("Agent 评测运行没有最终回答");
            }
            return run;
        }
        agentRunService.requestCancellation(agentRunId);
        throw new IllegalStateException("Agent 评测运行超时");
    }

    /**
     * 按固定评测方式计算并保留原始证据。
     *
     * @param lease 当前评测租约
     * @param result 当前样本结果
     * @param answer Agent 回答
     * @return 评分结果
     */
    private Score score(
            EvaluationLease lease,
            EvaluationResultRecord result,
            String answer) {
        return switch (lease.evaluationType()) {
            case "RULE" -> ruleScore(
                    lease.evaluationConfig(),
                    result.sampleSnapshot(),
                    answer);
            case "LLM" -> llmScore(
                    lease,
                    result.sampleSnapshot(),
                    answer);
            default -> throw new IllegalStateException("自动 Worker 不支持人工评测");
        };
    }

    /**
     * 使用首期字符串规则评分。
     *
     * @param config 固定评测配置
     * @param sampleSnapshot 样本快照
     * @param answer Agent 回答
     * @return 规则评分
     */
    private Score ruleScore(
            JsonNode config,
            JsonNode sampleSnapshot,
            String answer) {
        String expectedAnswer = requiredSnapshotText(
                sampleSnapshot,
                "expectedAnswer",
                "期望答案");
        String mode = config.path("mode").asString("CONTAINS")
                .trim()
                .toUpperCase(Locale.ROOT);
        boolean matched = switch (mode) {
            case "CONTAINS" -> answer.contains(expectedAnswer);
            case "EQUALS" -> answer.equals(expectedAnswer);
            case "CONTAINS_IGNORE_CASE" -> answer.toLowerCase(Locale.ROOT)
                    .contains(expectedAnswer.toLowerCase(Locale.ROOT));
            default -> throw new IllegalArgumentException("规则评测模式无效");
        };
        ObjectNode evidence = objectMapper.createObjectNode()
                .put("mode", mode)
                .put("matched", matched);
        return new Score(
                matched ? BigDecimal.ONE : BigDecimal.ZERO,
                null,
                evidence);
    }

    /**
     * 使用现有模型调用器评分并解析 JSON 证据。
     *
     * @param lease 当前评测租约
     * @param sampleSnapshot 样本快照
     * @param answer Agent 回答
     * @return LLM 评分
     */
    private Score llmScore(
            EvaluationLease lease,
            JsonNode sampleSnapshot,
            String answer) {
        String expectedAnswer = sampleSnapshot.path("expectedAnswer")
                .asString("");
        String configuredPrompt =
                lease.evaluationConfig().path("prompt").asString("");
        String systemPrompt = (configuredPrompt.isBlank()
                        ? "根据期望答案评价实际回答。"
                        : configuredPrompt + "\n")
                + "只返回 JSON 对象，格式为"
                + "{\"score\":数字,\"reason\":\"简短依据\"}。";
        String userPrompt = "问题："
                + requiredSnapshotText(
                        sampleSnapshot,
                        "question",
                        "评测问题")
                + "\n期望答案："
                + expectedAnswer
                + "\n实际回答："
                + answer;
        ChatResult modelResult = modelInvoker.chat(
                lease.evaluatorModelConfigId(),
                systemPrompt,
                userPrompt,
                List.of(),
                ignored -> {
                });
        JsonNode evidence;
        try {
            evidence = objectMapper.readTree(modelResult.content());
        } catch (JacksonException exception) {
            throw new IllegalArgumentException("LLM 评测返回不是有效 JSON", exception);
        }
        JsonNode scoreNode = evidence.path("score");
        if (!evidence.isObject() || !scoreNode.isNumber()) {
            throw new IllegalArgumentException("LLM 评测返回缺少数字分数");
        }
        return new Score(
                null,
                scoreNode.decimalValue(),
                sanitizer.sanitize(evidence));
    }

    /**
     * 读取样本快照中的必填文本。
     *
     * @param snapshot 样本快照
     * @param fieldName 字段名
     * @param displayName 字段说明
     * @return 文本
     */
    private String requiredSnapshotText(
            JsonNode snapshot,
            String fieldName,
            String displayName) {
        String value = snapshot.path(fieldName).asString("").trim();
        if (value.isBlank()) {
            throw new IllegalArgumentException(displayName + "不能为空");
        }
        return value;
    }

    /**
     * 创建脱敏且有长度上限的错误摘要。
     *
     * @param exception 执行异常
     * @return 安全错误摘要
     */
    private String errorSummary(RuntimeException exception) {
        String message = exception.getMessage() == null
                ? "评测样本处理失败"
                : exception.getMessage();
        String sanitized = sanitizer.sanitizeText(message);
        return sanitized.length() <= MAX_ERROR_CHARACTERS
                ? sanitized
                : sanitized.substring(0, MAX_ERROR_CHARACTERS);
    }

    /**
     * 等待下一次运行状态轮询。
     */
    private void sleep() {
        try {
            Thread.sleep(RUN_POLL_INTERVAL);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("评测 Worker 已中断", exception);
        }
    }

    private record Score(
            BigDecimal ruleScore,
            BigDecimal llmScore,
            JsonNode evidence) {
    }

    private static final class LeaseLostException
            extends RuntimeException {
    }
}
