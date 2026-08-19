<script setup lang="ts">
import { computed, inject, onMounted, ref } from 'vue'
import { apiErrorMessage, apiRequest } from '../../api'
import KnowledgeSearchPanel from './KnowledgeSearchPanel.vue'
import { knowledgeContextKey } from './knowledgeContext'

interface ModelOption {
  id: number
  name: string
  capability: 'CHAT' | 'EMBEDDING' | 'RERANK'
  status: 'ENABLED' | 'DISABLED'
}

interface ProviderSummary {
  models: ModelOption[]
}

const knowledgeContext = inject(knowledgeContextKey)
const rerankModels = ref<ModelOption[]>([])
const pageError = ref('')

const knowledgeBases = computed(() =>
  knowledgeContext?.knowledge.value ? [knowledgeContext.knowledge.value] : [],
)

/**
 * 查询检索测试可用的 Rerank 模型。
 */
async function loadRerankModels(): Promise<void> {
  pageError.value = ''
  try {
    const providers = await apiRequest<ProviderSummary[]>('/api/admin/v1/model-providers')
    rerankModels.value = providers.flatMap(provider => provider.models)
      .filter(model => model.capability === 'RERANK' && model.status === 'ENABLED')
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载 Rerank 模型')
  }
}

onMounted(loadRerankModels)
</script>

<template>
  <section class="knowledge-search-page">
    <p v-if="pageError" class="knowledge-search-page__error" role="alert">{{ pageError }}</p>
    <KnowledgeSearchPanel
      :knowledge-bases="knowledgeBases"
      :rerank-models="rerankModels"
      :preferred-knowledge-base-id="knowledgeContext?.knowledge.value?.id"
      lock-knowledge-base-selection
    />
  </section>
</template>

<style scoped>
.knowledge-search-page {
  height: 100%;
  overflow: auto;
  padding: 24px 28px 44px;
}

.knowledge-search-page__error {
  max-width: 1120px;
  margin: 0 auto 12px;
  color: var(--color-danger);
  font-size: 10px;
}

@media (max-width: 760px) {
  .knowledge-search-page {
    padding: 18px 14px 36px;
  }
}
</style>
