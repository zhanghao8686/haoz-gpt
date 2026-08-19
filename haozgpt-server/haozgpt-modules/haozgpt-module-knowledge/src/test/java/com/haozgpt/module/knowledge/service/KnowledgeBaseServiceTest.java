package com.haozgpt.module.knowledge.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.haozgpt.module.knowledge.repository.KnowledgeRepository;
import com.haozgpt.module.knowledge.repository.KnowledgeRepository.KnowledgeBaseRecord;
import com.haozgpt.module.system.api.ModelRuntimeConfiguration;
import com.haozgpt.module.system.api.ModelRuntimeConfigurationService;
import com.haozgpt.web.error.HaozGptProblemException;
import java.util.Map;
import org.junit.jupiter.api.Test;

class KnowledgeBaseServiceTest {

    private final KnowledgeRepository repository = mock(KnowledgeRepository.class);
    private final ModelRuntimeConfigurationService modelConfigurationService =
            mock(ModelRuntimeConfigurationService.class);
    private final KnowledgeBaseService service =
            new KnowledgeBaseService(repository, modelConfigurationService);

    /**
     * 验证已有活动索引时更换模型只创建重建任务，不立即替换当前模型。
     */
    @Test
    void queuesEmbeddingRebuildBeforeSwitchingActiveModel() {
        when(repository.findKnowledgeBase(7L))
                .thenReturn(java.util.Optional.of(knowledgeBase(11L, 2L, null, "IDLE", null)))
                .thenReturn(java.util.Optional.of(
                        knowledgeBase(11L, 2L, 12L, "PENDING", null)));
        when(modelConfigurationService.resolve(12L)).thenReturn(embeddingModel(12L));
        when(repository.nextIndexVersion(7L)).thenReturn(3L);
        when(repository.createEmbeddingRebuildJob(7L, 12L, 3L)).thenReturn(true);

        var result = service.update(
                7L,
                new KnowledgeBaseService.KnowledgeBaseUpdateCommand(
                        "产品知识",
                        "更新说明",
                        "ACTIVE",
                        12L));

        verify(repository).updateKnowledgeBase(7L, "产品知识", "更新说明", "ACTIVE");
        verify(repository).createEmbeddingRebuildJob(7L, 12L, 3L);
        verify(repository, never()).switchEmbeddingModelImmediately(7L, 12L);
        assertThat(result.embeddingModelConfigId()).isEqualTo(11L);
        assertThat(result.pendingEmbeddingModelConfigId()).isEqualTo(12L);
        assertThat(result.embeddingRebuildStatus()).isEqualTo("PENDING");
    }

    /**
     * 验证尚无活动索引时可以直接切换模型，无需创建空重建任务。
     */
    @Test
    void switchesEmbeddingModelImmediatelyWithoutActiveIndex() {
        when(repository.findKnowledgeBase(7L))
                .thenReturn(java.util.Optional.of(
                        knowledgeBase(11L, null, null, "IDLE", null)))
                .thenReturn(java.util.Optional.of(
                        knowledgeBase(12L, null, null, "IDLE", null)));
        when(modelConfigurationService.resolve(12L)).thenReturn(embeddingModel(12L));

        var result = service.update(
                7L,
                new KnowledgeBaseService.KnowledgeBaseUpdateCommand(
                        "产品知识",
                        null,
                        "ACTIVE",
                        12L));

        verify(repository).switchEmbeddingModelImmediately(7L, 12L);
        verify(repository, never()).createEmbeddingRebuildJob(
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong());
        assertThat(result.embeddingModelConfigId()).isEqualTo(12L);
        assertThat(result.embeddingRebuildStatus()).isEqualTo("IDLE");
    }

    /**
     * 验证创建知识库时说明不能为空白。
     */
    @Test
    void rejectsBlankDescriptionWhenCreatingKnowledgeBase() {
        assertThatThrownBy(() -> service.create(
                        new KnowledgeBaseService.KnowledgeBaseCommand(
                                "产品知识",
                                " ",
                                11L)))
                .isInstanceOf(HaozGptProblemException.class)
                .hasMessage("知识库名称、说明和 Embedding 模型不能为空");

        verifyNoInteractions(repository, modelConfigurationService);
    }

    /**
     * 创建固定知识库记录。
     *
     * @param modelConfigId 当前模型主键
     * @param activeIndexVersion 活动索引版本
     * @param pendingModelConfigId 待切换模型主键
     * @param rebuildStatus 重建状态
     * @param rebuildError 重建错误
     * @return 知识库记录
     */
    private KnowledgeBaseRecord knowledgeBase(
            long modelConfigId,
            Long activeIndexVersion,
            Long pendingModelConfigId,
            String rebuildStatus,
            String rebuildError) {
        return new KnowledgeBaseRecord(
                7L,
                "产品知识",
                "产品文档",
                modelConfigId,
                "ACTIVE",
                activeIndexVersion,
                pendingModelConfigId,
                rebuildStatus,
                rebuildError);
    }

    /**
     * 创建可用的 Embedding 模型配置。
     *
     * @param modelConfigId 模型主键
     * @return 模型运行配置
     */
    private ModelRuntimeConfiguration embeddingModel(long modelConfigId) {
        return new ModelRuntimeConfiguration(
                modelConfigId,
                "OPENAI_COMPATIBLE",
                "EMBEDDING",
                "http://localhost",
                "test-key",
                "embedding-model",
                1024,
                null,
                Map.of());
    }
}
