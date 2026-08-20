package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.repository.PublicationRepository;
import com.haozgpt.module.agent.repository.PublicationRepository.ApiTokenRecord;
import com.haozgpt.module.agent.repository.PublicationRepository.PublicationRecord;
import com.haozgpt.operatelog.core.OperateLogRecorder;
import com.haozgpt.web.error.HaozGptProblemException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
public class PublicationService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final AgentDraftService agentDraftService;
    private final PublicationRepository repository;
    private final ObjectMapper objectMapper;
    private final OperateLogRecorder operateLogRecorder;

    /**
     * 创建 Agent 发布服务。
     *
     * @param agentDraftService Agent 草稿服务
     * @param repository 发布仓储
     * @param objectMapper JSON 编解码器
     * @param operateLogRecorder 操作日志记录器
     */
    public PublicationService(
            AgentDraftService agentDraftService,
            PublicationRepository repository,
            ObjectMapper objectMapper,
            OperateLogRecorder operateLogRecorder) {
        this.agentDraftService = agentDraftService;
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.operateLogRecorder = operateLogRecorder;
    }

    /**
     * 校验当前草稿并原子切换到新的不可变发布版本。
     *
     * @param agentId Agent 主键
     * @return 新发布版本
     */
    @Transactional
    public PublicationView publish(long agentId) {
        repository.lockAgent(agentId);
        AgentExecutionSnapshot snapshot;
        try {
            snapshot = agentDraftService.prepareDraftRun(agentId);
        } catch (HaozGptProblemException exception) {
            throw publicationInvalid(exception.getMessage());
        }
        long versionNo = repository.nextVersionNo(agentId);
        PublicationRecord publication = repository.createPublication(
                agentId,
                versionNo,
                snapshot.workflowVersion(),
                snapshot.schemaVersion(),
                writeSnapshot(snapshot));
        operateLogRecorder.recordSuccess(
                "AGENT_PUBLISH",
                "AGENT",
                agentId,
                Map.of(
                        "publicationId", publication.id(),
                        "versionNo", publication.versionNo(),
                        "draftWorkflowVersion", publication.draftWorkflowVersion()));
        return toView(publication, snapshot);
    }

    /**
     * 查询当前公开的 Agent 发布信息。
     *
     * @param agentId Agent 主键
     * @return 当前发布信息
     */
    public PublicationView getCurrentPublication(long agentId) {
        PublicationRecord publication = requireCurrentPublication(agentId);
        return toView(publication, readSnapshot(publication.snapshotJson()));
    }

    /**
     * 查询全部可用于门户的当前发布 Agent。
     *
     * @return 当前发布 Agent
     */
    public List<PublicationView> listCurrentPublications() {
        return repository.findCurrentPublications().stream()
                .map(publication -> toView(
                        publication,
                        readSnapshot(publication.snapshotJson())))
                .toList();
    }

    /**
     * 下线 Agent 当前发布版本。
     *
     * @param agentId Agent 主键
     */
    @Transactional
    public void offline(long agentId) {
        if (!repository.offlineCurrentPublication(agentId)) {
            throw new HaozGptProblemException(
                    HttpStatus.NOT_FOUND,
                    "publication-not-found",
                    "Agent 尚未发布",
                    "该 Agent 当前没有可下线的发布版本");
        }
        operateLogRecorder.recordSuccess(
                "AGENT_OFFLINE",
                "AGENT",
                agentId,
                Map.of());
    }

    /**
     * 读取匿名聊天使用的当前发布快照。
     *
     * @param agentId Agent 主键
     * @return 发布执行数据
     */
    public PublishedExecution resolvePublishedRun(long agentId) {
        PublicationRecord publication = requireCurrentPublication(agentId);
        return new PublishedExecution(
                publication.versionNo(),
                readSnapshot(publication.snapshotJson()));
    }

    /**
     * 读取门户历史会话固定使用的不可变发布快照。
     *
     * @param agentId Agent 主键
     * @param versionNo 发布版本号
     * @return 发布执行数据
     */
    public PublishedExecution resolvePublishedRun(long agentId, long versionNo) {
        PublicationRecord publication = repository.findPublication(agentId, versionNo)
                .orElseThrow(() -> new HaozGptProblemException(
                        HttpStatus.NOT_FOUND,
                        "publication-version-not-found",
                        "Agent 发布版本不存在",
                        "会话绑定的 Agent 发布版本不存在"));
        return new PublishedExecution(
                publication.versionNo(),
                readSnapshot(publication.snapshotJson()));
    }

    /**
     * 创建只授权当前 Agent 的 API Token，明文仅在本次结果中返回。
     *
     * @param agentId Agent 主键
     * @param name Token 名称
     * @return 新 Token
     */
    @Transactional
    public CreatedApiTokenView createApiToken(long agentId, String name) {
        requireCurrentPublication(agentId);
        String normalizedName = name == null ? "" : name.trim();
        if (normalizedName.isEmpty() || normalizedName.length() > 100) {
            throw new HaozGptProblemException(
                    HttpStatus.BAD_REQUEST,
                    "validation-failed",
                    "API Token 配置校验失败",
                    "API Token 名称不能为空且不能超过 100 个字符");
        }
        String token = generateToken();
        String prefix = token.substring(0, Math.min(12, token.length()));
        ApiTokenRecord record = repository.createApiToken(
                agentId,
                normalizedName,
                prefix,
                digest(token));
        operateLogRecorder.recordSuccess(
                "API_TOKEN_CREATE",
                "API_TOKEN",
                record.id(),
                Map.of(
                        "agentId", agentId,
                        "name", record.name()));
        return new CreatedApiTokenView(
                record.id(),
                record.agentId(),
                record.name(),
                record.tokenPrefix(),
                record.status(),
                record.createdAt(),
                token);
    }

    /**
     * 查询 Agent API Token，不返回摘要或明文。
     *
     * @param agentId Agent 主键
     * @return Token 管理视图
     */
    public List<ApiTokenView> listApiTokens(long agentId) {
        getCurrentPublication(agentId);
        return repository.findApiTokens(agentId).stream()
                .map(this::toTokenView)
                .toList();
    }

    /**
     * 撤销 Agent API Token。
     *
     * @param agentId Agent 主键
     * @param tokenId Token 主键
     */
    @Transactional
    public void revokeApiToken(long agentId, long tokenId) {
        if (!repository.revokeApiToken(agentId, tokenId)) {
            throw new HaozGptProblemException(
                    HttpStatus.NOT_FOUND,
                    "api-token-not-found",
                    "API Token 不存在",
                    "API Token 不存在或已经撤销");
        }
        operateLogRecorder.recordSuccess(
                "API_TOKEN_REVOKE",
                "API_TOKEN",
                tokenId,
                Map.of("agentId", agentId));
    }

    /**
     * 校验 Bearer Token 并返回其授权 Agent 的当前发布快照。
     *
     * @param agentId 路径中的 Agent 主键
     * @param authorization Authorization 请求头
     * @return 发布执行数据
     */
    public PublishedExecution authorizePublishedRun(
            long agentId,
            String authorization) {
        String token = bearerToken(authorization);
        ApiTokenRecord tokenRecord = repository.findActiveTokenByDigest(digest(token))
                .filter(record -> record.agentId() == agentId)
                .orElseThrow(this::apiTokenInvalid);
        return resolvePublishedRun(tokenRecord.agentId());
    }

    /**
     * 查询必须存在的当前发布版本。
     *
     * @param agentId Agent 主键
     * @return 当前发布记录
     */
    private PublicationRecord requireCurrentPublication(long agentId) {
        return repository.findCurrentPublication(agentId)
                .orElseThrow(() -> new HaozGptProblemException(
                        HttpStatus.NOT_FOUND,
                        "publication-not-found",
                        "Agent 尚未发布",
                        "该 Agent 当前没有可用的发布版本"));
    }

    /**
     * 解析严格的 Bearer Token 请求头。
     *
     * @param authorization Authorization 请求头
     * @return Token 明文
     */
    private String bearerToken(String authorization) {
        if (authorization == null
                || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)
                || authorization.substring(7).isBlank()) {
            throw apiTokenInvalid();
        }
        return authorization.substring(7).trim();
    }

    /**
     * 生成不可预测的开放 API Token。
     *
     * @return Token 明文
     */
    private String generateToken() {
        byte[] randomBytes = new byte[32];
        SECURE_RANDOM.nextBytes(randomBytes);
        return "hzg_" + Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
    }

    /**
     * 计算 Token 的 SHA-256 十六进制摘要。
     *
     * @param token Token 明文
     * @return 摘要
     */
    private String digest(String token) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256")
                            .digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", exception);
        }
    }

    /**
     * 序列化不可变发布快照。
     *
     * @param snapshot 执行快照
     * @return JSON 文本
     */
    private String writeSnapshot(AgentExecutionSnapshot snapshot) {
        try {
            return objectMapper.writeValueAsString(snapshot);
        } catch (JacksonException exception) {
            throw publicationInvalid("发布快照无法保存");
        }
    }

    /**
     * 解析数据库中的发布快照。
     *
     * @param snapshotJson JSON 文本
     * @return 执行快照
     */
    private AgentExecutionSnapshot readSnapshot(String snapshotJson) {
        try {
            JsonNode snapshot = objectMapper.readTree(snapshotJson);
            if (snapshot instanceof ObjectNode object
                    && !object.hasNonNull("definitionVersion")) {
                object.put(
                        "definitionVersion",
                        object.path("workflowVersion").asLong());
            }
            return objectMapper.treeToValue(snapshot, AgentExecutionSnapshot.class);
        } catch (JacksonException exception) {
            throw new IllegalStateException("数据库中的发布快照无效", exception);
        }
    }

    /**
     * 转换公开发布视图。
     *
     * @param publication 发布记录
     * @param snapshot 执行快照
     * @return 发布视图
     */
    private PublicationView toView(
            PublicationRecord publication,
            AgentExecutionSnapshot snapshot) {
        return new PublicationView(
                publication.id(),
                publication.agentId(),
                snapshot.agentName(),
                snapshot.description(),
                publication.versionNo(),
                publication.draftWorkflowVersion(),
                publication.status(),
                publication.publishedAt(),
                snapshot.agentType(),
                snapshot.conversationExperience().openingMessage(),
                snapshot.conversationExperience().suggestedQuestions(),
                snapshot.definitionVersion());
    }

    /**
     * 转换不含摘要的 Token 管理视图。
     *
     * @param token Token 记录
     * @return Token 管理视图
     */
    private ApiTokenView toTokenView(ApiTokenRecord token) {
        return new ApiTokenView(
                token.id(),
                token.agentId(),
                token.name(),
                token.tokenPrefix(),
                token.status(),
                token.createdAt(),
                token.revokedAt());
    }

    /**
     * 创建统一发布校验错误。
     *
     * @param detail 错误说明
     * @return 发布错误
     */
    private HaozGptProblemException publicationInvalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "publication-invalid",
                "Agent 发布校验失败",
                detail);
    }

    /**
     * 创建统一 Token 认证错误。
     *
     * @return Token 认证错误
     */
    private HaozGptProblemException apiTokenInvalid() {
        return new HaozGptProblemException(
                HttpStatus.UNAUTHORIZED,
                "api-token-invalid",
                "API Token 无效",
                "API Token 无效或已经撤销");
    }

    public record PublicationView(
            long id,
            long agentId,
            String name,
            String description,
            long versionNo,
            long draftWorkflowVersion,
            String status,
            Instant publishedAt,
            String agentType,
            String openingMessage,
            List<String> suggestedQuestions,
            long draftVersion) {
    }

    public record PublishedExecution(
            long versionNo,
            AgentExecutionSnapshot snapshot) {
    }

    public record ApiTokenView(
            long id,
            long agentId,
            String name,
            String prefix,
            String status,
            Instant createdAt,
            Instant revokedAt) {
    }

    public record CreatedApiTokenView(
            long id,
            long agentId,
            String name,
            String prefix,
            String status,
            Instant createdAt,
            String token) {
    }
}
