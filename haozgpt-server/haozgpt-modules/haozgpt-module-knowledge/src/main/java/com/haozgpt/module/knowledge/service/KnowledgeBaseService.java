package com.haozgpt.module.knowledge.service;

import com.haozgpt.module.knowledge.api.KnowledgeBaseAvailabilityApi;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository.KnowledgeBaseRecord;
import com.haozgpt.module.system.api.ModelRuntimeConfiguration;
import com.haozgpt.module.system.api.ModelRuntimeConfigurationService;
import com.haozgpt.web.error.HaozGptProblemException;
import java.util.List;
import java.util.Set;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KnowledgeBaseService implements KnowledgeBaseAvailabilityApi {

    private final KnowledgeRepository repository;
    private final ModelRuntimeConfigurationService modelConfigurationService;

    /**
     * 创建知识库管理服务。
     *
     * @param repository 知识库仓储
     * @param modelConfigurationService 模型运行配置服务
     */
    public KnowledgeBaseService(
            KnowledgeRepository repository,
            ModelRuntimeConfigurationService modelConfigurationService) {
        this.repository = repository;
        this.modelConfigurationService = modelConfigurationService;
    }

    /**
     * 查询全部知识库。
     *
     * @return 知识库视图
     */
    public List<KnowledgeBaseView> list() {
        return repository.findAllKnowledgeBases().stream().map(this::toView).toList();
    }

    /**
     * 查询一条知识库详情。
     *
     * @param knowledgeBaseId 知识库主键
     * @return 知识库视图
     */
    public KnowledgeBaseView get(long knowledgeBaseId) {
        return toView(requireKnowledgeBase(knowledgeBaseId));
    }

    /**
     * 批量查询给定主键中仍处于可用状态的知识库及其 Embedding 模型。
     *
     * @param knowledgeBaseIds 待检查知识库主键
     * @return 可用知识库摘要
     */
    @Override
    public List<KnowledgeBaseSummary> findAvailableKnowledgeBases(
            Set<Long> knowledgeBaseIds) {
        Set<Long> requestedIds =
                knowledgeBaseIds == null ? Set.of() : Set.copyOf(knowledgeBaseIds);
        if (requestedIds.isEmpty()) {
            return List.of();
        }
        return repository.findAllKnowledgeBases().stream()
                .filter(knowledgeBase -> requestedIds.contains(knowledgeBase.id()))
                .filter(knowledgeBase -> "ACTIVE".equals(knowledgeBase.status()))
                .map(knowledgeBase -> new KnowledgeBaseSummary(
                        knowledgeBase.id(),
                        knowledgeBase.embeddingModelConfigId()))
                .sorted(java.util.Comparator.comparingLong(KnowledgeBaseSummary::id))
                .toList();
    }

    /**
     * 查询给定主键中仍处于可用状态的知识库。
     *
     * @param knowledgeBaseIds 待检查知识库主键
     * @return 可用知识库主键
     */
    @Override
    public Set<Long> findAvailableKnowledgeBaseIds(Set<Long> knowledgeBaseIds) {
        return repository.findAvailableKnowledgeBaseIds(
                knowledgeBaseIds == null ? Set.of() : Set.copyOf(knowledgeBaseIds));
    }

    /**
     * 创建绑定有效 Embedding 模型的知识库。
     *
     * @param command 创建命令
     * @return 新知识库视图
     */
    @Transactional
    public KnowledgeBaseView create(KnowledgeBaseCommand command) {
        validate(command);
        try {
            long knowledgeBaseId = repository.createKnowledgeBase(
                    command.name().trim(),
                    blankToNull(command.description()),
                    command.embeddingModelConfigId());
            return toView(requireKnowledgeBase(knowledgeBaseId));
        } catch (DataIntegrityViolationException exception) {
            throw conflict("知识库名称已存在");
        }
    }

    /**
     * 更新知识库名称、说明和归档状态。
     *
     * @param knowledgeBaseId 知识库主键
     * @param command 更新命令
     * @return 更新后的知识库视图
     */
    @Transactional
    public KnowledgeBaseView update(
            long knowledgeBaseId,
            KnowledgeBaseUpdateCommand command) {
        KnowledgeBaseRecord current = requireKnowledgeBase(knowledgeBaseId);
        String status = command.status() == null ? "ACTIVE" : command.status();
        if (command.name() == null
                || command.name().isBlank()
                || command.name().length() > 100
                || !List.of("ACTIVE", "ARCHIVED").contains(status)) {
            throw invalid("知识库名称或状态不合法");
        }
        long targetModelConfigId = command.embeddingModelConfigId() == null
                ? current.embeddingModelConfigId()
                : command.embeddingModelConfigId();
        if (targetModelConfigId != current.embeddingModelConfigId()) {
            validateEmbeddingModel(targetModelConfigId);
            if (List.of("PENDING", "RUNNING").contains(current.embeddingRebuildStatus())) {
                throw conflict("知识库正在重建嵌入索引");
            }
        }
        try {
            repository.updateKnowledgeBase(
                    knowledgeBaseId,
                    command.name().trim(),
                    blankToNull(command.description()),
                    status);
            if (targetModelConfigId != current.embeddingModelConfigId()) {
                if (current.activeIndexVersion() == null) {
                    repository.switchEmbeddingModelImmediately(
                            knowledgeBaseId,
                            targetModelConfigId);
                } else if (!repository.createEmbeddingRebuildJob(
                        knowledgeBaseId,
                        targetModelConfigId,
                        repository.nextIndexVersion(knowledgeBaseId))) {
                    throw conflict("知识库正在重建嵌入索引");
                }
            }
            return toView(requireKnowledgeBase(knowledgeBaseId));
        } catch (DataIntegrityViolationException exception) {
            throw conflict("知识库名称已存在");
        }
    }

    /**
     * 校验知识库创建命令和 Embedding 模型能力。
     *
     * @param command 创建命令
     */
    private void validate(KnowledgeBaseCommand command) {
        if (command == null
                || command.name() == null
                || command.name().isBlank()
                || command.name().length() > 100
                || command.description() == null
                || command.description().isBlank()
                || command.description().length() > 500
                || command.embeddingModelConfigId() <= 0) {
            throw invalid("知识库名称、说明和 Embedding 模型不能为空");
        }
        validateEmbeddingModel(command.embeddingModelConfigId());
    }

    /**
     * 校验目标模型具备 Embedding 能力。
     *
     * @param modelConfigId 模型配置主键
     */
    private void validateEmbeddingModel(long modelConfigId) {
        ModelRuntimeConfiguration model = modelConfigurationService.resolve(modelConfigId);
        if (!"EMBEDDING".equals(model.capability())) {
            throw invalid("知识库只能绑定 Embedding 模型");
        }
    }

    /**
     * 查询必须存在的知识库。
     *
     * @param knowledgeBaseId 知识库主键
     * @return 知识库记录
     */
    private KnowledgeBaseRecord requireKnowledgeBase(long knowledgeBaseId) {
        return repository.findKnowledgeBase(knowledgeBaseId)
                .orElseThrow(() -> new HaozGptProblemException(
                        HttpStatus.NOT_FOUND,
                        "knowledge-base-not-found",
                        "知识库不存在",
                        "知识库不存在"));
    }

    /**
     * 转换知识库管理视图。
     *
     * @param record 知识库记录
     * @return 知识库视图
     */
    private KnowledgeBaseView toView(KnowledgeBaseRecord record) {
        return new KnowledgeBaseView(
                record.id(),
                record.name(),
                record.description(),
                record.embeddingModelConfigId(),
                record.status(),
                record.activeIndexVersion(),
                record.pendingEmbeddingModelConfigId(),
                record.embeddingRebuildStatus(),
                record.embeddingRebuildErrorSummary());
    }

    /**
     * 将空白说明转换为空值。
     *
     * @param value 原始说明
     * @return 非空说明或空值
     */
    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 创建输入校验错误。
     *
     * @param detail 错误说明
     * @return 输入错误
     */
    private HaozGptProblemException invalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "invalid-knowledge-base",
                "知识库配置无效",
                detail);
    }

    /**
     * 创建知识库配置冲突错误。
     *
     * @param detail 错误说明
     * @return 冲突错误
     */
    private HaozGptProblemException conflict(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "knowledge-base-conflict",
                "知识库配置冲突",
                detail);
    }

    public record KnowledgeBaseCommand(
            String name,
            String description,
            long embeddingModelConfigId) {
    }

    public record KnowledgeBaseUpdateCommand(
            String name,
            String description,
            String status,
            Long embeddingModelConfigId) {
    }

    public record KnowledgeBaseView(
            long id,
            String name,
            String description,
            long embeddingModelConfigId,
            String status,
            Long activeIndexVersion,
            Long pendingEmbeddingModelConfigId,
            String embeddingRebuildStatus,
            String embeddingRebuildErrorSummary) {
    }
}
