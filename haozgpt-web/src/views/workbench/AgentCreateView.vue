<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ArrowLeft, Bot, LoaderCircle, MessageCircle, Plus, Workflow } from '@lucide/vue'
import { useRouter } from 'vue-router'
import { apiErrorMessage, apiRequest } from '../../api'
import {
  agentEditorPath,
  type AgentType,
} from './agentContext'

interface ModelSummary {
  id: number
  name: string
  capability: string
  status: string
}

interface ProviderSummary {
  models: ModelSummary[]
}

interface KnowledgeBaseSummary {
  id: number
  name: string
  status: string
}

interface CreatedAgent {
  id: number
  agentType: AgentType
}

const router = useRouter()
const chatModels = ref<ModelSummary[]>([])
const knowledgeBases = ref<KnowledgeBaseSummary[]>([])
const isLoading = ref(true)
const isSaving = ref(false)
const pageError = ref('')
const selectedAgentType = ref<AgentType>()

const form = reactive({
  name: '',
  description: '',
  modelConfigId: 0,
  systemPrompt: '请准确回答用户问题，信息不足时明确说明。',
  knowledgeBaseIds: [] as number[],
})

/**
 * 查询创建 Agent 所需的模型和知识库。
 */
async function loadOptions(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    const [providers, knowledgeResponse] = await Promise.all([
      apiRequest<ProviderSummary[]>('/api/admin/v1/model-providers'),
      apiRequest<KnowledgeBaseSummary[]>('/api/admin/v1/knowledge-bases'),
    ])
    chatModels.value = providers.flatMap(provider => provider.models)
      .filter(model => model.capability === 'CHAT' && model.status === 'ENABLED')
    knowledgeBases.value = knowledgeResponse.filter(item => item.status === 'ACTIVE')
    form.modelConfigId = chatModels.value[0]?.id ?? 0
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载 Agent 创建选项')
  } finally {
    isLoading.value = false
  }
}

/**
 * 创建 Agent 后进入独立基础配置页。
 */
async function createAgent(): Promise<void> {
  if (isSaving.value || !form.modelConfigId || !selectedAgentType.value) {
    return
  }
  const agentType = selectedAgentType.value
  isSaving.value = true
  pageError.value = ''
  try {
    const agent = await apiRequest<CreatedAgent>('/api/admin/v1/agents', {
      method: 'POST',
      body: JSON.stringify({
        name: form.name.trim(),
        description: form.description.trim(),
        modelConfigId: form.modelConfigId,
        systemPrompt: form.systemPrompt.trim(),
        knowledgeBaseIds: [...form.knowledgeBaseIds],
        agentType,
      }),
    })
    await router.push(agentEditorPath({
      id: agent.id,
      agentType,
    }))
  } catch (error) {
    pageError.value = apiErrorMessage(error, '创建 Agent 失败')
  } finally {
    isSaving.value = false
  }
}

onMounted(loadOptions)
</script>

<template>
  <section class="agent-create">
    <header>
      <RouterLink to="/workbench" title="返回工作台" aria-label="返回工作台">
        <ArrowLeft :size="17" />
      </RouterLink>
      <div>
        <span>NEW AGENT</span>
        <h1>创建 Agent</h1>
        <p>先选择构建方式，再填写基础配置。</p>
      </div>
    </header>

    <div v-if="isLoading" class="agent-create__state">
      <LoaderCircle class="spin" :size="20" />
      正在加载创建选项
    </div>

    <section v-else-if="!selectedAgentType" class="agent-create__types">
      <button
        type="button"
        data-testid="agent-type-conversation"
        @click="selectedAgentType = 'CONVERSATION'"
      >
        <MessageCircle :size="22" />
        <strong>对话 Agent</strong>
        <span>配置模型、提示词和知识库，在同一页面完成真实对话调试。</span>
      </button>
      <button
        type="button"
        data-testid="agent-type-workflow"
        @click="selectedAgentType = 'WORKFLOW'"
      >
        <Workflow :size="22" />
        <strong>工作流 Agent</strong>
        <span>使用可视化节点编排复杂流程、工具和技能。</span>
      </button>
    </section>

    <form
      v-else
      class="agent-create__form"
      data-testid="agent-create-form"
      @submit.prevent="createAgent"
    >
      <section>
        <div class="agent-create__section-title">
          <Bot :size="16" />
          <strong>
            {{ selectedAgentType === 'CONVERSATION' ? '对话 Agent' : '工作流 Agent' }}
          </strong>
          <button type="button" @click="selectedAgentType = undefined">重新选择</button>
        </div>
        <div class="agent-create__grid">
          <label>
            <span>Agent 名称</span>
            <input v-model="form.name" name="agentName" maxlength="100" required />
          </label>
          <label>
            <span>默认对话模型</span>
            <select v-model="form.modelConfigId" name="agentModelConfigId" required>
              <option v-for="model in chatModels" :key="model.id" :value="model.id">
                {{ model.name }}
              </option>
            </select>
          </label>
          <label class="wide">
            <span>说明</span>
            <input v-model="form.description" name="agentDescription" maxlength="500" />
          </label>
          <label class="wide">
            <span>系统提示词</span>
            <textarea
              v-model="form.systemPrompt"
              name="agentSystemPrompt"
              rows="7"
              required
            />
          </label>
        </div>
        <p v-if="!chatModels.length" class="agent-create__warning">
          请先在账号的模型配置中启用一个对话模型。
        </p>
      </section>

      <section>
        <div class="agent-create__section-title"><strong>知识库</strong></div>
        <div v-if="knowledgeBases.length" class="agent-create__options">
          <label v-for="knowledgeBase in knowledgeBases" :key="knowledgeBase.id">
            <input
              v-model="form.knowledgeBaseIds"
              type="checkbox"
              name="agentKnowledgeBaseIds"
              :value="knowledgeBase.id"
            />
            <span>{{ knowledgeBase.name }}</span>
          </label>
        </div>
        <p v-else class="agent-create__hint">当前没有可用知识库，可以稍后再绑定。</p>
      </section>

      <p v-if="pageError" class="agent-create__error" role="alert">{{ pageError }}</p>

      <footer>
        <RouterLink to="/workbench">取消</RouterLink>
        <button type="submit" :disabled="isSaving || !chatModels.length">
          <LoaderCircle v-if="isSaving" class="spin" :size="16" />
          <Plus v-else :size="16" />
          {{ isSaving ? '创建中' : '创建并继续配置' }}
        </button>
      </footer>
    </form>
  </section>
</template>

<style scoped>
.agent-create {
  height: 100%;
  overflow: auto;
  padding: 30px 34px 48px;
}

.agent-create > header {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  max-width: 880px;
  margin: 0 auto;
  padding-bottom: 20px;
  border-bottom: 1px solid var(--color-line);
}

.agent-create > header > a {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  color: #596579;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.agent-create header span {
  color: var(--color-accent-strong);
  font-size: 9px;
  font-weight: 800;
}

.agent-create h1 {
  margin: 4px 0 0;
  font-size: 23px;
}

.agent-create header p {
  margin: 7px 0 0;
  color: var(--color-muted);
  font-size: 11px;
}

.agent-create__form {
  max-width: 880px;
  margin: 18px auto 0;
}

.agent-create__types {
  max-width: 880px;
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  margin: 22px auto 0;
}

.agent-create__types button {
  min-width: 0;
  min-height: 150px;
  display: grid;
  align-content: center;
  justify-items: start;
  gap: 9px;
  padding: 22px;
  color: #344054;
  text-align: left;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

.agent-create__types button:hover,
.agent-create__types button:focus-visible {
  color: var(--color-accent-strong);
  border-color: #9eb8ed;
  background: #f7f9ff;
}

.agent-create__types strong {
  font-size: 14px;
}

.agent-create__types span {
  color: var(--color-muted);
  font-size: 10px;
  line-height: 1.7;
}

.agent-create__form > section {
  padding: 18px 0;
  border-bottom: 1px solid var(--color-line);
}

.agent-create__section-title {
  display: flex;
  align-items: center;
  gap: 7px;
  margin-bottom: 13px;
  color: #344054;
  font-size: 11px;
}

.agent-create__section-title button {
  margin-left: auto;
  padding: 4px 7px;
  color: var(--color-accent-strong);
  background: transparent;
  border: 0;
  font-size: 9px;
}

.agent-create__grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.agent-create__grid label {
  min-width: 0;
  display: grid;
  gap: 6px;
}

.agent-create__grid label > span {
  color: #667085;
  font-size: 10px;
}

.agent-create__grid .wide {
  grid-column: 1 / -1;
}

.agent-create__grid input,
.agent-create__grid select,
.agent-create__grid textarea {
  width: 100%;
  min-width: 0;
  padding: 9px 10px;
  color: #273142;
  background: #ffffff;
  border: 1px solid #d8dfe9;
  border-radius: 6px;
  font-size: 11px;
}

.agent-create__grid textarea {
  resize: vertical;
}

.agent-create__options {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
}

.agent-create__options label {
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 9px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
  font-size: 10px;
}

.agent-create__hint,
.agent-create__warning,
.agent-create__error {
  color: var(--color-muted);
  font-size: 10px;
}

.agent-create__warning {
  color: var(--color-warning);
}

.agent-create__error {
  color: var(--color-danger);
}

.agent-create footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  padding-top: 18px;
}

.agent-create footer a,
.agent-create footer button {
  min-height: 36px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  padding: 0 13px;
  border-radius: 6px;
  font-size: 10px;
  font-weight: 700;
  text-decoration: none;
}

.agent-create footer a {
  color: #536071;
  background: #ffffff;
  border: 1px solid var(--color-line);
}

.agent-create footer button {
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
}

.agent-create__state {
  min-height: 300px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--color-muted);
  font-size: 11px;
}

@media (max-width: 720px) {
  .agent-create {
    padding: 24px 16px 36px;
  }

  .agent-create__grid,
  .agent-create__options,
  .agent-create__types {
    grid-template-columns: 1fr;
  }

  .agent-create__grid .wide {
    grid-column: auto;
  }
}
</style>
