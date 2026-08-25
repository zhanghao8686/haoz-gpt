<script setup lang="ts">
import { inject, onMounted, ref } from 'vue'
import {
  Check,
  FlaskConical,
  LoaderCircle,
  PanelLeft,
  Rocket,
  Save,
  Settings2,
} from '@lucide/vue'
import { onBeforeRouteLeave, useRouter } from 'vue-router'
import { apiErrorMessage, apiRequest } from '../../api'
import ConversationAgentConfiguration from '../agent/components/ConversationAgentConfiguration.vue'
import ConversationDebugPreview from '../agent/components/ConversationDebugPreview.vue'
import { agentContextKey } from './agentContext'

interface ModelSummary {
  id: number
  name: string
  capability: 'CHAT' | 'EMBEDDING' | 'RERANK'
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

interface ToolSummary {
  id: number
  name: string
  status: string
  riskLevel?: string
  defaultConfirmationPolicy?: string
}

interface ToolBinding {
  toolId: number
  confirmationPolicy: 'INHERIT' | 'NONE' | 'EACH_CALL'
  toolOrder: number
}

interface AgentCapabilityView {
  toolIds: number[]
  tools: ToolBinding[]
  skillIds: number[]
}

interface ConversationAgentDraft {
  id: number
  agentType: 'CONVERSATION'
  name: string
  description?: string
  status: string
  modelConfigId: number
  systemPrompt: string
  draftVersion: number
  knowledgeBaseIds: number[]
  openingMessage?: string
  suggestedQuestions: string[]
  retrievalMode: string
  minimumRelevance?: number | null
  citationTokenBudget: number
  rerankModelConfigId?: number | null
  queryOptimization: boolean
  enabled?: boolean
  avatarStorageType?: string | null
  avatarBucket?: string | null
  avatarObjectKey?: string | null
  temperature?: number
  contextMessageCount?: number
  topK?: number | null
  sortStrategy?: string
  knowledgeBindings?: Array<{
    knowledgeBaseId: number
    enabled: boolean
    weight: number
    priority: number
    filterExpression: unknown
  }>
  intentRoutingEnabled?: boolean
  intentModelConfigId?: number | null
  fallbackPolicy?: string
  fallbackMessage?: string | null
  updatedAt?: string
}

interface ConfigurationHandle {
  save: () => Promise<ConversationAgentDraft | undefined>
}

interface PublicationView {
  versionNo: number
}

const router = useRouter()
const agentContext = inject(agentContextKey)
const configuration = ref<ConfigurationHandle>()
const draft = ref<ConversationAgentDraft>()
const chatModels = ref<ModelSummary[]>([])
const rerankModels = ref<ModelSummary[]>([])
const knowledgeBases = ref<KnowledgeBaseSummary[]>([])
const tools = ref<ToolSummary[]>([])
const capabilities = ref<AgentCapabilityView>({
  toolIds: [],
  tools: [],
  skillIds: [],
})
const isLoading = ref(true)
const isSaving = ref(false)
const isPublishing = ref(false)
const hasUnsavedChanges = ref(false)
const activePane = ref<'configuration' | 'debug'>('configuration')
const pageError = ref('')
const releaseMessage = ref('')

/**
 * 读取当前 Agent 主键。
 *
 * @return Agent 主键
 */
function agentId(): number {
  return agentContext?.agent.value?.id ?? 0
}

/**
 * 加载对话草稿、模型和知识库选项。
 */
async function loadEditor(): Promise<void> {
  const currentAgentId = agentId()
  if (!currentAgentId) {
    return
  }
  isLoading.value = true
  pageError.value = ''
  try {
    const [
      draftResponse,
      providers,
      knowledgeResponse,
      toolResponse,
      capabilityResponse,
    ] = await Promise.all([
      apiRequest<ConversationAgentDraft>(
        `/api/admin/v1/agents/${currentAgentId}/conversation-draft`,
      ),
      apiRequest<ProviderSummary[]>('/api/admin/v1/model-providers'),
      apiRequest<KnowledgeBaseSummary[]>('/api/admin/v1/knowledge-bases'),
      apiRequest<ToolSummary[]>('/api/admin/v1/tools'),
      apiRequest<AgentCapabilityView>(
        `/api/admin/v1/agents/${currentAgentId}/capabilities`,
      ),
    ])
    draft.value = draftResponse
    const models = providers.flatMap(provider => provider.models)
      .filter(model => model.status === 'ENABLED')
    chatModels.value = models.filter(model => model.capability === 'CHAT')
    rerankModels.value = models.filter(model => model.capability === 'RERANK')
    knowledgeBases.value = knowledgeResponse.filter(item => item.status === 'ACTIVE')
    tools.value = toolResponse
    capabilities.value = capabilityResponse
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载对话 Agent 编辑器')
  } finally {
    isLoading.value = false
  }
}

/**
 * 同步配置组件保存后的草稿和页面标题。
 *
 * @param savedDraft 保存后的草稿
 */
function acceptSavedDraft(savedDraft: ConversationAgentDraft): void {
  draft.value = savedDraft
  if (agentContext?.agent.value) {
    agentContext.agent.value = {
      ...agentContext.agent.value,
      name: savedDraft.name,
      description: savedDraft.description,
      modelConfigId: savedDraft.modelConfigId,
      systemPrompt: savedDraft.systemPrompt,
      knowledgeBaseIds: [...savedDraft.knowledgeBaseIds],
      draftVersion: savedDraft.draftVersion,
    }
  }
}

/**
 * 保存当前配置；没有修改时直接视为成功。
 *
 * @return 保存是否成功
 */
async function ensureSaved(): Promise<boolean> {
  if (!draft.value || !configuration.value) {
    return false
  }
  if (!hasUnsavedChanges.value) {
    return true
  }
  return Boolean(await configuration.value.save())
}

/**
 * 处理顶部保存按钮。
 */
async function saveConfiguration(): Promise<void> {
  pageError.value = ''
  releaseMessage.value = ''
  if (!await ensureSaved()) {
    pageError.value = '配置保存失败，请修正后重试'
  }
}

/**
 * 保存当前配置后发布不可变版本。
 */
async function saveAndPublish(): Promise<void> {
  if (isPublishing.value || !draft.value) {
    return
  }
  pageError.value = ''
  releaseMessage.value = ''
  if (!await ensureSaved()) {
    pageError.value = '配置保存失败，未执行发布'
    return
  }
  isPublishing.value = true
  try {
    const publication = await apiRequest<PublicationView>(
      `/api/admin/v1/agents/${draft.value.id}/publications`,
      { method: 'POST' },
    )
    releaseMessage.value = `已发布 v${publication.versionNo}`
  } catch (error) {
    pageError.value = apiErrorMessage(error, '发布对话 Agent 失败')
  } finally {
    isPublishing.value = false
  }
}

/**
 * 进入共享发布管理页面。
 */
async function openPublicationManagement(): Promise<void> {
  if (draft.value) {
    await router.push(`/workbench/agents/${draft.value.id}/publish`)
  }
}

onMounted(loadEditor)
onBeforeRouteLeave(() =>
  !hasUnsavedChanges.value
  || confirm(`对话 Agent“${draft.value?.name ?? ''}”还有未保存修改，确定离开吗？`),
)
</script>

<template>
  <section class="conversation-editor">
    <div v-if="isLoading" class="conversation-editor__state" aria-live="polite">
      <LoaderCircle class="spin" :size="20" />
      正在加载对话 Agent
    </div>

    <div v-else-if="!draft" class="conversation-editor__state" role="alert">
      <strong>对话 Agent 不可用</strong>
      <span>{{ pageError }}</span>
    </div>

    <template v-else>
      <header class="conversation-editor__toolbar">
        <div class="conversation-editor__identity">
          <strong>{{ draft.name }}</strong>
          <span>
            对话 Agent ·
            <template v-if="isSaving">保存中</template>
            <template v-else-if="hasUnsavedChanges">未保存</template>
            <template v-else>已保存 · 无未保存修改</template>
          </span>
        </div>
        <div class="conversation-editor__tabs" aria-label="编辑区域">
          <button
            type="button"
            :class="{ active: activePane === 'configuration' }"
            @click="activePane = 'configuration'"
          >
            <PanelLeft :size="15" />
            配置
          </button>
          <button
            type="button"
            :class="{ active: activePane === 'debug' }"
            @click="activePane = 'debug'"
          >
            <FlaskConical :size="15" />
            调试
          </button>
        </div>
        <div class="conversation-editor__actions">
          <button
            type="button"
            title="发布管理"
            aria-label="发布管理"
            @click="openPublicationManagement"
          >
            <Settings2 :size="15" />
          </button>
          <button
            type="button"
            :disabled="isSaving || isPublishing"
            @click="saveConfiguration"
          >
            <Save :size="15" />
            <span class="action-label">保存</span>
          </button>
          <button
            class="primary"
            type="button"
            data-testid="save-and-publish-conversation"
            :disabled="isSaving || isPublishing"
            @click="saveAndPublish"
          >
            <LoaderCircle v-if="isPublishing" class="spin" :size="15" />
            <Rocket v-else :size="15" />
            <span class="action-label">保存并发布</span>
          </button>
        </div>
      </header>

      <main class="conversation-editor__workspace">
        <aside
          class="conversation-editor__configuration"
          :class="{ hidden: activePane !== 'configuration' }"
          data-testid="conversation-config-pane"
        >
          <ConversationAgentConfiguration
            ref="configuration"
            :draft="draft"
            :models="chatModels"
            :rerank-models="rerankModels"
            :knowledge-bases="knowledgeBases"
            :tools="tools"
            :capabilities="capabilities"
            @dirty="hasUnsavedChanges = $event"
            @saving="isSaving = $event"
            @saved="acceptSavedDraft"
          />
        </aside>
        <section
          class="conversation-editor__debug"
          :class="{ hidden: activePane !== 'debug' }"
          data-testid="conversation-debug-pane"
        >
          <ConversationDebugPreview
            :agent-id="draft.id"
            :opening-message="draft.openingMessage"
            :suggested-questions="draft.suggestedQuestions"
            :ensure-saved="ensureSaved"
          />
        </section>
      </main>

      <p v-if="pageError" class="conversation-editor__error" role="alert">{{ pageError }}</p>
      <p v-else-if="releaseMessage" class="conversation-editor__success" role="status">
        <Check :size="14" />
        {{ releaseMessage }}
      </p>
    </template>
  </section>
</template>

<style scoped>
.conversation-editor {
  position: relative;
  width: 100%;
  height: 100%;
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-rows: 56px minmax(0, 1fr);
  overflow: hidden;
  background: #f7f9fc;
}

.conversation-editor__toolbar {
  min-width: 0;
  display: grid;
  grid-template-columns: minmax(150px, 1fr) auto minmax(260px, 1fr);
  align-items: center;
  gap: 12px;
  padding: 0 14px;
  background: #ffffff;
  border-bottom: 1px solid var(--color-line);
}

.conversation-editor__identity {
  min-width: 0;
}

.conversation-editor__identity strong,
.conversation-editor__identity span {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.conversation-editor__identity strong {
  color: var(--color-ink);
  font-size: 11px;
}

.conversation-editor__identity span {
  margin-top: 3px;
  color: var(--color-subtle);
  font-size: 8px;
}

.conversation-editor__tabs {
  display: none;
  align-items: center;
  padding: 3px;
  background: #eef1f5;
  border-radius: 6px;
}

.conversation-editor__tabs button {
  min-height: 30px;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 0 10px;
  color: #657184;
  background: transparent;
  border: 0;
  border-radius: 4px;
  font-size: 9px;
}

.conversation-editor__tabs button.active {
  color: #255fd6;
  background: #ffffff;
}

.conversation-editor__actions {
  display: flex;
  justify-content: flex-end;
  gap: 6px;
}

.conversation-editor__actions button {
  min-height: 32px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 0 10px;
  color: #4f5b6d;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 5px;
  font-size: 9px;
  font-weight: 700;
}

.conversation-editor__actions button:first-child {
  width: 32px;
  padding: 0;
}

.conversation-editor__actions button.primary {
  color: #ffffff;
  background: var(--color-accent-strong);
  border-color: var(--color-accent-strong);
}

.conversation-editor__workspace {
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-columns: clamp(420px, 34vw, 480px) minmax(0, 1fr);
  overflow: hidden;
}

.conversation-editor__configuration,
.conversation-editor__debug {
  min-width: 0;
  min-height: 0;
}

.conversation-editor__configuration {
  overflow: auto;
  background: #fbfcfe;
  border-right: 1px solid var(--color-line);
}

.conversation-editor__debug {
  overflow: hidden;
}

.conversation-editor__state {
  grid-row: 1 / -1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 24px;
  color: var(--color-muted);
  font-size: 10px;
}

.conversation-editor__error,
.conversation-editor__success {
  position: absolute;
  top: 64px;
  left: 50%;
  z-index: 50;
  display: flex;
  align-items: center;
  gap: 6px;
  max-width: calc(100% - 32px);
  margin: 0;
  padding: 8px 10px;
  border-radius: 5px;
  transform: translateX(-50%);
  font-size: 9px;
}

.conversation-editor__error {
  color: #963b35;
  background: #fff4f2;
  border: 1px solid #efcfcb;
}

.conversation-editor__success {
  color: #17685f;
  background: #edf8f5;
  border: 1px solid #cee9e3;
}

@media (max-width: 900px) {
  .conversation-editor__toolbar {
    grid-template-columns: minmax(0, 1fr) auto auto;
  }

  .conversation-editor__tabs {
    display: flex;
  }

  .conversation-editor__actions {
    grid-column: auto;
    gap: 4px;
  }

  .conversation-editor__actions button:not(:first-child) {
    width: 32px;
    padding: 0;
  }

  .conversation-editor__actions .action-label {
    display: none;
  }

  .conversation-editor__workspace {
    display: block;
  }

  .conversation-editor__configuration,
  .conversation-editor__debug {
    width: 100%;
    height: 100%;
  }

  .conversation-editor__configuration.hidden,
  .conversation-editor__debug.hidden {
    display: none;
  }
}
</style>
