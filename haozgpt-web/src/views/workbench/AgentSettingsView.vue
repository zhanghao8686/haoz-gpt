<script setup lang="ts">
import { inject, onMounted, ref } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import { apiErrorMessage, apiRequest } from '../../api'
import AgentConfigurationPanel from '../agent/components/AgentConfigurationPanel.vue'
import { agentContextKey } from './agentContext'

interface SelectionOption {
  id: number
  name: string
  status: 'ENABLED' | 'DISABLED' | 'ACTIVE' | 'ARCHIVED'
  capability?: 'CHAT' | 'EMBEDDING' | 'RERANK'
}

interface ProviderSummary {
  models: SelectionOption[]
}

const agentContext = inject(agentContextKey)
const chatModels = ref<SelectionOption[]>([])
const knowledgeBases = ref<SelectionOption[]>([])
const pageError = ref('')
const hasUnsavedChanges = ref(false)

/**
 * 查询 Agent 基础配置页需要的模型和知识库。
 */
async function loadOptions(): Promise<void> {
  pageError.value = ''
  try {
    const [providers, knowledgeResponse] = await Promise.all([
      apiRequest<ProviderSummary[]>('/api/admin/v1/model-providers'),
      apiRequest<SelectionOption[]>('/api/admin/v1/knowledge-bases'),
    ])
    chatModels.value = providers.flatMap(provider => provider.models)
      .filter(model => model.capability === 'CHAT' && model.status === 'ENABLED')
    knowledgeBases.value = knowledgeResponse.filter(item => item.status === 'ACTIVE')
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载 Agent 配置选项')
  }
}

onMounted(loadOptions)
onBeforeRouteLeave(() =>
  !hasUnsavedChanges.value
  || confirm('基础配置还有未保存修改，确定离开当前页面吗？'),
)
</script>

<template>
  <section class="agent-settings">
    <AgentConfigurationPanel
      :agent="agentContext?.agent.value"
      :models="chatModels"
      :knowledge-bases="knowledgeBases"
      @updated="agentContext?.refreshAgent()"
      @dirty="hasUnsavedChanges = $event"
    />
    <p v-if="pageError" class="agent-settings__error" role="alert">{{ pageError }}</p>
  </section>
</template>

<style scoped>
.agent-settings {
  height: 100%;
  overflow: auto;
  padding: 24px 28px 44px;
}

.agent-settings :deep(.agent-configuration) {
  max-width: 900px;
  margin: 0 auto;
}

.agent-settings__error {
  max-width: 900px;
  margin: 12px auto 0;
  color: var(--color-danger);
  font-size: 10px;
}

@media (max-width: 720px) {
  .agent-settings {
    padding: 18px 14px 36px;
  }
}
</style>
