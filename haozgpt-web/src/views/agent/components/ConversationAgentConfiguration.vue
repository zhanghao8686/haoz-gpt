<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import {
  Bot,
  Database,
  GitBranch,
  LoaderCircle,
  MessageSquareText,
  Plus,
  Save,
  Sparkles,
  Trash2,
  Wrench,
} from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../../api'
import IntentRouteConfiguration from './IntentRouteConfiguration.vue'

interface SelectionOption {
  id: number
  name: string
}

interface ToolOption extends SelectionOption {
  status?: string
  riskLevel?: string
  defaultConfirmationPolicy?: string
}

interface KnowledgeBinding {
  knowledgeBaseId: number
  enabled: boolean
  weight: number
  priority: number
  filterExpression: unknown
}

interface KnowledgeBindingForm extends Omit<KnowledgeBinding, 'filterExpression'> {
  filterExpression: string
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
  knowledgeBindings?: KnowledgeBinding[]
  intentRoutingEnabled?: boolean
  intentModelConfigId?: number | null
  fallbackPolicy?: string
  fallbackMessage?: string | null
  updatedAt?: string
}

interface ConversationFormSnapshot {
  name: string
  description: string
  modelConfigId: number
  systemPrompt: string
  knowledgeBaseIds: number[]
  openingMessage: string
  suggestedQuestions: string[]
  retrievalMode: string
  minimumRelevance: number | null
  citationTokenBudget: number
  rerankModelConfigId: number | null
  queryOptimization: boolean
  avatarStorageType: string
  avatarBucket: string
  avatarObjectKey: string
  temperature: number
  contextMessageCount: number
  topK: number | null
  sortStrategy: string
  knowledgeBindings: KnowledgeBindingForm[]
  intentRoutingEnabled: boolean
  intentModelConfigId: number | null
  fallbackPolicy: string
  fallbackMessage: string
  toolBindings: ToolBinding[]
  skillIds: number[]
}

const props = defineProps<{
  draft: ConversationAgentDraft
  models: SelectionOption[]
  rerankModels: SelectionOption[]
  knowledgeBases: SelectionOption[]
  tools: ToolOption[]
  capabilities: AgentCapabilityView
}>()

const emit = defineEmits<{
  dirty: [value: boolean]
  saved: [draft: ConversationAgentDraft]
  saving: [value: boolean]
}>()

const isSaving = ref(false)
const errorMessage = ref('')
const successMessage = ref('')
const baseline = ref('')
let activeSave: Promise<ConversationAgentDraft | undefined> | undefined

const form = reactive<ConversationFormSnapshot>({
  name: '',
  description: '',
  modelConfigId: 0,
  systemPrompt: '',
  knowledgeBaseIds: [],
  openingMessage: '',
  suggestedQuestions: [],
  retrievalMode: 'HYBRID',
  minimumRelevance: null,
  citationTokenBudget: 3000,
  rerankModelConfigId: null,
  queryOptimization: false,
  avatarStorageType: '',
  avatarBucket: '',
  avatarObjectKey: '',
  temperature: 0.3,
  contextMessageCount: 8,
  topK: null,
  sortStrategy: 'SCORE',
  knowledgeBindings: [],
  intentRoutingEnabled: false,
  intentModelConfigId: null,
  fallbackPolicy: 'KNOWLEDGE_FIRST',
  fallbackMessage: '',
  toolBindings: [],
  skillIds: [],
})

const hasKnowledgeBases = computed(() => form.knowledgeBaseIds.length > 0)
const isDirty = computed(() => selectionKey(currentSnapshot()) !== baseline.value)

/**
 * 从服务端草稿生成可编辑快照。
 *
 * @param draft 服务端对话草稿
 * @return 可编辑快照
 */
function snapshotFromDraft(draft: ConversationAgentDraft): ConversationFormSnapshot {
  const knowledgeBindings = draft.knowledgeBindings?.length
    ? draft.knowledgeBindings.map(binding => ({
        ...binding,
        filterExpression: JSON.stringify(binding.filterExpression ?? {}, null, 2),
      }))
    : draft.knowledgeBaseIds.map(knowledgeBaseId => ({
        knowledgeBaseId,
        enabled: true,
        weight: 1,
        priority: 0,
        filterExpression: '{}',
      }))
  const capabilityTools = props.capabilities.tools?.length
    ? props.capabilities.tools
    : props.capabilities.toolIds.map((toolId, toolOrder) => ({
        toolId,
        confirmationPolicy: 'INHERIT' as const,
        toolOrder,
      }))
  return {
    name: draft.name,
    description: draft.description ?? '',
    modelConfigId: draft.modelConfigId,
    systemPrompt: draft.systemPrompt,
    knowledgeBaseIds: [...draft.knowledgeBaseIds],
    openingMessage: draft.openingMessage ?? '',
    suggestedQuestions: [...draft.suggestedQuestions],
    retrievalMode: draft.retrievalMode || 'HYBRID',
    minimumRelevance: draft.minimumRelevance ?? null,
    citationTokenBudget: draft.citationTokenBudget || 3000,
    rerankModelConfigId: draft.rerankModelConfigId ?? null,
    queryOptimization: draft.queryOptimization,
    avatarStorageType: draft.avatarStorageType ?? '',
    avatarBucket: draft.avatarBucket ?? '',
    avatarObjectKey: draft.avatarObjectKey ?? '',
    temperature: draft.temperature ?? 0.3,
    contextMessageCount: draft.contextMessageCount ?? 8,
    topK: draft.topK ?? null,
    sortStrategy: draft.sortStrategy || 'SCORE',
    knowledgeBindings,
    intentRoutingEnabled: draft.intentRoutingEnabled ?? false,
    intentModelConfigId: draft.intentModelConfigId ?? null,
    fallbackPolicy: draft.fallbackPolicy || 'KNOWLEDGE_FIRST',
    fallbackMessage: draft.fallbackMessage ?? '',
    toolBindings: capabilityTools.map(binding => ({ ...binding })),
    skillIds: [...(props.capabilities.skillIds ?? [])],
  }
}

/**
 * 读取当前表单快照。
 *
 * @return 当前可编辑快照
 */
function currentSnapshot(): ConversationFormSnapshot {
  return {
    name: form.name,
    description: form.description,
    modelConfigId: form.modelConfigId,
    systemPrompt: form.systemPrompt,
    knowledgeBaseIds: [...form.knowledgeBaseIds],
    openingMessage: form.openingMessage,
    suggestedQuestions: [...form.suggestedQuestions],
    retrievalMode: form.retrievalMode,
    minimumRelevance: form.minimumRelevance,
    citationTokenBudget: form.citationTokenBudget,
    rerankModelConfigId: form.rerankModelConfigId,
    queryOptimization: form.queryOptimization,
    avatarStorageType: form.avatarStorageType,
    avatarBucket: form.avatarBucket,
    avatarObjectKey: form.avatarObjectKey,
    temperature: form.temperature,
    contextMessageCount: form.contextMessageCount,
    topK: form.topK,
    sortStrategy: form.sortStrategy,
    knowledgeBindings: form.knowledgeBindings.map(binding => ({ ...binding })),
    intentRoutingEnabled: form.intentRoutingEnabled,
    intentModelConfigId: form.intentModelConfigId,
    fallbackPolicy: form.fallbackPolicy,
    fallbackMessage: form.fallbackMessage,
    toolBindings: form.toolBindings.map(binding => ({ ...binding })),
    skillIds: [...form.skillIds],
  }
}

/**
 * 生成稳定的表单比较值。
 *
 * @param snapshot 表单快照
 * @return 稳定比较值
 */
function selectionKey(snapshot: ConversationFormSnapshot): string {
  return JSON.stringify({
    ...snapshot,
    knowledgeBaseIds: [...snapshot.knowledgeBaseIds].sort((left, right) => left - right),
    knowledgeBindings: [...snapshot.knowledgeBindings]
      .sort((left, right) => left.knowledgeBaseId - right.knowledgeBaseId),
    toolBindings: [...snapshot.toolBindings]
      .sort((left, right) => left.toolId - right.toolId),
    skillIds: [...snapshot.skillIds].sort((left, right) => left - right),
  })
}

/**
 * 使用草稿重置本地表单和保存基线。
 *
 * @param draft 服务端对话草稿
 */
function resetForm(draft: ConversationAgentDraft): void {
  const snapshot = snapshotFromDraft(draft)
  Object.assign(form, snapshot)
  baseline.value = selectionKey(snapshot)
  errorMessage.value = ''
}

/**
 * 将表单快照规范化为保存请求。
 *
 * @param snapshot 表单快照
 * @return 保存请求
 */
function requestBody(snapshot: ConversationFormSnapshot): Record<string, unknown> {
  return {
    name: snapshot.name.trim(),
    description: snapshot.description.trim(),
    modelConfigId: snapshot.modelConfigId,
    systemPrompt: snapshot.systemPrompt.trim(),
    knowledgeBaseIds: [...snapshot.knowledgeBaseIds],
    openingMessage: snapshot.openingMessage.trim(),
    suggestedQuestions: snapshot.suggestedQuestions.map(question => question.trim()),
    retrievalMode: snapshot.retrievalMode,
    minimumRelevance: snapshot.minimumRelevance,
    citationTokenBudget: snapshot.citationTokenBudget,
    rerankModelConfigId: snapshot.rerankModelConfigId,
    queryOptimization: snapshot.queryOptimization,
    avatarStorageType: snapshot.avatarStorageType.trim() || null,
    avatarBucket: snapshot.avatarBucket.trim() || null,
    avatarObjectKey: snapshot.avatarObjectKey.trim() || null,
    temperature: snapshot.temperature,
    contextMessageCount: snapshot.contextMessageCount,
    topK: snapshot.topK,
    sortStrategy: snapshot.sortStrategy,
    knowledgeBindings: snapshot.knowledgeBindings.map(binding => ({
      knowledgeBaseId: binding.knowledgeBaseId,
      enabled: binding.enabled,
      weight: binding.weight,
      priority: binding.priority,
      filterExpression: parseJsonObject(binding.filterExpression, '知识库过滤条件'),
    })),
    intentRoutingEnabled: snapshot.intentRoutingEnabled,
    intentModelConfigId: snapshot.intentRoutingEnabled
      ? snapshot.intentModelConfigId
      : null,
    fallbackPolicy: snapshot.fallbackPolicy,
    fallbackMessage: snapshot.fallbackMessage.trim() || null,
  }
}

/**
 * 解析必须为对象的 JSON 文本。
 *
 * @param value JSON 文本
 * @param fieldName 字段名称
 * @return JSON 对象
 */
function parseJsonObject(value: string, fieldName: string): Record<string, unknown> {
  try {
    const parsed = JSON.parse(value || '{}') as unknown
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
      throw new Error()
    }
    return parsed as Record<string, unknown>
  } catch {
    throw new Error(`${fieldName}必须是 JSON 对象`)
  }
}

/**
 * 保存当前表单快照；并发调用复用同一个保存请求。
 *
 * @return 保存后的草稿，失败时返回空
 */
async function save(): Promise<ConversationAgentDraft | undefined> {
  if (activeSave) {
    return activeSave
  }
  const editingKeyAtSubmit = selectionKey(currentSnapshot())
  let submitted: Record<string, unknown>
  try {
    submitted = requestBody(currentSnapshot())
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '配置格式无效'
    return undefined
  }
  const submittedCapabilities = {
    toolIds: form.toolBindings.map(binding => binding.toolId),
    tools: form.toolBindings.map(binding => ({ ...binding })),
    skillIds: [...form.skillIds],
  }
  const request = (async (): Promise<ConversationAgentDraft | undefined> => {
    isSaving.value = true
    emit('saving', true)
    errorMessage.value = ''
    successMessage.value = ''
    try {
      const savedDraft = await apiRequest<ConversationAgentDraft>(
        `/api/admin/v1/agents/${props.draft.id}/conversation-draft`,
        {
          method: 'PUT',
          body: JSON.stringify(submitted),
        },
      )
      await apiRequest<AgentCapabilityView>(
        `/api/admin/v1/agents/${props.draft.id}/capabilities`,
        {
          method: 'PUT',
          body: JSON.stringify(submittedCapabilities),
        },
      )
      const savedSnapshot = snapshotFromDraft(savedDraft)
      savedSnapshot.toolBindings = submittedCapabilities.tools
      savedSnapshot.skillIds = submittedCapabilities.skillIds
      baseline.value = selectionKey(savedSnapshot)
      if (selectionKey(currentSnapshot()) === editingKeyAtSubmit) {
        Object.assign(form, savedSnapshot)
      }
      successMessage.value = `已保存草稿 v${savedDraft.draftVersion}`
      emit('saved', savedDraft)
      return savedDraft
    } catch (error) {
      errorMessage.value = apiErrorMessage(error, '保存对话 Agent 失败')
      return undefined
    } finally {
      isSaving.value = false
      emit('saving', false)
      activeSave = undefined
    }
  })()
  activeSave = request
  return request
}

/**
 * 读取指定知识库的高级绑定。
 *
 * @param knowledgeBaseId 知识库主键
 * @return 绑定表单
 */
function knowledgeBinding(knowledgeBaseId: number): KnowledgeBindingForm | undefined {
  return form.knowledgeBindings.find(binding => binding.knowledgeBaseId === knowledgeBaseId)
}

/**
 * 根据勾选状态增删知识库绑定。
 *
 * @param knowledgeBaseId 知识库主键
 * @param event 勾选事件
 */
function toggleKnowledgeBase(knowledgeBaseId: number, event: Event): void {
  const checked = (event.target as HTMLInputElement).checked
  if (checked) {
    if (!form.knowledgeBaseIds.includes(knowledgeBaseId)) {
      form.knowledgeBaseIds.push(knowledgeBaseId)
    }
    if (!knowledgeBinding(knowledgeBaseId)) {
      form.knowledgeBindings.push({
        knowledgeBaseId,
        enabled: true,
        weight: 1,
        priority: 0,
        filterExpression: '{}',
      })
    }
    return
  }
  form.knowledgeBaseIds = form.knowledgeBaseIds.filter(id => id !== knowledgeBaseId)
  form.knowledgeBindings = form.knowledgeBindings
    .filter(binding => binding.knowledgeBaseId !== knowledgeBaseId)
}

/**
 * 判断工具是否已绑定。
 *
 * @param toolId 工具主键
 * @return 是否已绑定
 */
function toolSelected(toolId: number): boolean {
  return form.toolBindings.some(binding => binding.toolId === toolId)
}

/**
 * 根据勾选状态增删工具绑定。
 *
 * @param toolId 工具主键
 * @param event 勾选事件
 */
function toggleTool(toolId: number, event: Event): void {
  const checked = (event.target as HTMLInputElement).checked
  if (checked) {
    if (!toolSelected(toolId)) {
      form.toolBindings.push({
        toolId,
        confirmationPolicy: 'INHERIT',
        toolOrder: form.toolBindings.length,
      })
    }
    return
  }
  form.toolBindings = form.toolBindings
    .filter(binding => binding.toolId !== toolId)
    .map((binding, toolOrder) => ({ ...binding, toolOrder }))
}

/**
 * 读取知识库名称。
 *
 * @param knowledgeBaseId 知识库主键
 * @return 知识库名称
 */
function knowledgeBaseName(knowledgeBaseId: number): string {
  return props.knowledgeBases.find(item => item.id === knowledgeBaseId)?.name
    ?? `知识库 #${knowledgeBaseId}`
}

/**
 * 读取工具名称。
 *
 * @param toolId 工具主键
 * @return 工具名称
 */
function toolName(toolId: number): string {
  return props.tools.find(item => item.id === toolId)?.name ?? `工具 #${toolId}`
}

/**
 * 增加一条空预设问题。
 */
function addSuggestedQuestion(): void {
  if (form.suggestedQuestions.length < 10) {
    form.suggestedQuestions.push('')
  }
}

/**
 * 删除指定预设问题。
 *
 * @param index 问题序号
 */
function removeSuggestedQuestion(index: number): void {
  form.suggestedQuestions.splice(index, 1)
}

/**
 * 更新可空的最低相关度。
 *
 * @param event 输入事件
 */
function updateMinimumRelevance(event: Event): void {
  const value = (event.target as HTMLInputElement).value
  form.minimumRelevance = value === '' ? null : Number(value)
}

/**
 * 更新可空的重排模型主键。
 *
 * @param event 下拉选择事件
 */
function updateRerankModel(event: Event): void {
  const value = (event.target as HTMLSelectElement).value
  form.rerankModelConfigId = value === '' ? null : Number(value)
}

watch(() => props.draft.id, () => resetForm(props.draft), { immediate: true })
watch(isDirty, value => emit('dirty', value), { immediate: true })

defineExpose({
  save,
  isDirty,
})
</script>

<template>
  <form
    class="conversation-configuration"
    data-testid="conversation-config-form"
    @submit.prevent="save"
  >
    <section>
      <header><Bot :size="16" /><strong>基本信息</strong></header>
      <div class="configuration-grid">
        <label>
          <span>Agent 名称</span>
          <input v-model="form.name" name="conversationName" maxlength="100" required />
        </label>
        <label class="wide">
          <span>说明</span>
          <textarea
            v-model="form.description"
            name="conversationDescription"
            rows="2"
            maxlength="500"
          />
        </label>
        <label>
          <span>头像存储类型</span>
          <input
            v-model="form.avatarStorageType"
            name="conversationAvatarStorageType"
            maxlength="16"
            placeholder="MINIO"
          />
        </label>
        <label>
          <span>头像 Bucket</span>
          <input
            v-model="form.avatarBucket"
            name="conversationAvatarBucket"
            maxlength="128"
            placeholder="haozgpt"
          />
        </label>
        <label class="wide">
          <span>头像对象 Key</span>
          <input
            v-model="form.avatarObjectKey"
            name="conversationAvatarObjectKey"
            maxlength="512"
            placeholder="avatars/agent.png"
          />
        </label>
      </div>
    </section>

    <section>
      <header><Sparkles :size="16" /><strong>AI 配置</strong></header>
      <div class="configuration-grid">
        <label>
          <span>对话模型</span>
          <select v-model="form.modelConfigId" name="conversationModelConfigId" required>
            <option v-for="model in models" :key="model.id" :value="model.id">
              {{ model.name }}
            </option>
          </select>
        </label>
        <label>
          <span>温度</span>
          <input
            v-model.number="form.temperature"
            name="conversationTemperature"
            type="number"
            min="0"
            max="2"
            step="0.1"
            required
          />
        </label>
        <label>
          <span>上下文消息数</span>
          <input
            v-model.number="form.contextMessageCount"
            name="conversationContextMessageCount"
            type="number"
            min="0"
            max="100"
            required
          />
        </label>
        <label class="wide">
          <span>系统提示词</span>
          <textarea
            v-model="form.systemPrompt"
            name="conversationSystemPrompt"
            rows="8"
            required
          />
        </label>
      </div>
    </section>

    <section>
      <header><Database :size="16" /><strong>知识库</strong></header>
      <div v-if="knowledgeBases.length" class="knowledge-options">
        <label v-for="knowledgeBase in knowledgeBases" :key="knowledgeBase.id">
          <input
            type="checkbox"
            name="conversationKnowledgeBaseIds"
            :value="knowledgeBase.id"
            :checked="form.knowledgeBaseIds.includes(knowledgeBase.id)"
            @change="toggleKnowledgeBase(knowledgeBase.id, $event)"
          />
          <span>{{ knowledgeBase.name }}</span>
        </label>
      </div>
      <p v-else class="configuration-hint">当前没有可用知识库。</p>

      <div
        v-if="hasKnowledgeBases"
        class="retrieval-settings"
        data-testid="conversation-retrieval-settings"
      >
        <label>
          <span>检索模式</span>
          <select v-model="form.retrievalMode" name="conversationRetrievalMode">
            <option value="HYBRID">混合检索</option>
            <option value="SEMANTIC">语义检索</option>
            <option value="KEYWORD">关键词检索</option>
          </select>
        </label>
        <label>
          <span>最低相关度</span>
          <input
            name="conversationMinimumRelevance"
            type="number"
            min="0"
            max="1"
            step="0.01"
            :value="form.minimumRelevance ?? ''"
            @input="updateMinimumRelevance"
          />
        </label>
        <label>
          <span>引用 Token 预算</span>
          <input
            v-model.number="form.citationTokenBudget"
            name="conversationCitationTokenBudget"
            type="number"
            min="1"
            max="3000"
            required
          />
        </label>
        <label>
          <span>TopK</span>
          <input
            v-model.number="form.topK"
            name="conversationTopK"
            type="number"
            min="1"
            max="100"
            placeholder="沿用默认值"
          />
        </label>
        <label>
          <span>多知识库排序</span>
          <select v-model="form.sortStrategy" name="conversationSortStrategy">
            <option value="SCORE">按相关度</option>
            <option value="PRIORITY_WEIGHTED">按优先级与权重</option>
          </select>
        </label>
        <label>
          <span>重排模型</span>
          <select
            name="conversationRerankModelConfigId"
            :value="form.rerankModelConfigId ?? ''"
            @change="updateRerankModel"
          >
            <option value="">不使用重排</option>
            <option v-for="model in rerankModels" :key="model.id" :value="model.id">
              {{ model.name }}
            </option>
          </select>
        </label>
        <label class="configuration-toggle">
          <input
            v-model="form.queryOptimization"
            name="conversationQueryOptimization"
            type="checkbox"
          />
          <span>优化用户检索问题</span>
        </label>
      </div>
      <div v-if="hasKnowledgeBases" class="binding-list">
        <article
          v-for="binding in form.knowledgeBindings"
          :key="binding.knowledgeBaseId"
          class="binding-row"
        >
          <header>
            <strong>{{ knowledgeBaseName(binding.knowledgeBaseId) }}</strong>
            <label class="configuration-toggle">
              <input v-model="binding.enabled" type="checkbox" />
              <span>参与检索</span>
            </label>
          </header>
          <div class="configuration-grid">
            <label>
              <span>权重</span>
              <input
                v-model.number="binding.weight"
                :name="`knowledgeWeight-${binding.knowledgeBaseId}`"
                type="number"
                min="0.0001"
                max="100"
                step="0.0001"
                required
              />
            </label>
            <label>
              <span>优先级</span>
              <input
                v-model.number="binding.priority"
                :name="`knowledgePriority-${binding.knowledgeBaseId}`"
                type="number"
                required
              />
            </label>
            <label class="wide">
              <span>过滤条件 JSON</span>
              <textarea
                v-model="binding.filterExpression"
                :name="`knowledgeFilter-${binding.knowledgeBaseId}`"
                rows="3"
              />
            </label>
          </div>
        </article>
      </div>
      <p v-else class="configuration-hint">未绑定知识库时按纯模型对话运行。</p>
    </section>

    <section>
      <header><GitBranch :size="16" /><strong>意图与兜底</strong></header>
      <div class="configuration-grid">
        <label class="configuration-toggle">
          <input
            v-model="form.intentRoutingEnabled"
            name="conversationIntentRoutingEnabled"
            type="checkbox"
          />
          <span>启用意图识别与问答路由</span>
        </label>
        <label v-if="form.intentRoutingEnabled">
          <span>意图识别模型</span>
          <select
            v-model="form.intentModelConfigId"
            name="conversationIntentModelConfigId"
          >
            <option :value="null">使用对话模型</option>
            <option v-for="model in models" :key="model.id" :value="model.id">
              {{ model.name }}
            </option>
          </select>
        </label>
        <label>
          <span>知识未命中策略</span>
          <select v-model="form.fallbackPolicy" name="conversationFallbackPolicy">
            <option value="STRICT_KNOWLEDGE">严格知识库拒答</option>
            <option value="KNOWLEDGE_FIRST">知识优先，模型辅助</option>
            <option value="MODEL_FALLBACK">无命中时模型兜底</option>
          </select>
        </label>
        <label class="wide">
          <span>兜底话术</span>
          <textarea
            v-model="form.fallbackMessage"
            name="conversationFallbackMessage"
            rows="3"
            maxlength="2000"
          />
        </label>
      </div>
      <IntentRouteConfiguration
        v-if="form.intentRoutingEnabled"
        :agent-id="draft.id"
      />
    </section>

    <section>
      <header><Wrench :size="16" /><strong>工具调用</strong></header>
      <div v-if="tools.length" class="knowledge-options">
        <label v-for="tool in tools" :key="tool.id">
          <input
            type="checkbox"
            :checked="toolSelected(tool.id)"
            :disabled="tool.status === 'DISABLED' && !toolSelected(tool.id)"
            @change="toggleTool(tool.id, $event)"
          />
          <span>
            {{ tool.name }}
            <small v-if="tool.riskLevel">{{ tool.riskLevel }}</small>
          </span>
        </label>
      </div>
      <p v-else class="configuration-hint">当前没有可绑定工具。</p>
      <div v-if="form.toolBindings.length" class="binding-list">
        <article
          v-for="binding in form.toolBindings"
          :key="binding.toolId"
          class="binding-row binding-row--tool"
        >
          <strong>{{ toolName(binding.toolId) }}</strong>
          <label>
            <span>人工确认策略</span>
            <select
              v-model="binding.confirmationPolicy"
              :name="`toolConfirmationPolicy-${binding.toolId}`"
            >
              <option value="INHERIT">继承工具默认策略</option>
              <option value="NONE">无需确认</option>
              <option value="EACH_CALL">每次调用确认</option>
            </select>
          </label>
        </article>
      </div>
      <p class="configuration-hint">
        高风险工具建议保留“每次调用确认”，调试时会显示同意或拒绝操作。
      </p>
    </section>

    <section>
      <header><MessageSquareText :size="16" /><strong>对话体验</strong></header>
      <div class="configuration-grid">
        <label class="wide">
          <span>开场白</span>
          <textarea
            v-model="form.openingMessage"
            name="conversationOpeningMessage"
            rows="4"
            maxlength="2000"
          />
        </label>
      </div>
      <div class="suggested-heading">
        <span>预设问题</span>
        <button
          type="button"
          title="增加预设问题"
          aria-label="增加预设问题"
          :disabled="form.suggestedQuestions.length >= 10"
          @click="addSuggestedQuestion"
        >
          <Plus :size="15" />
        </button>
      </div>
      <div v-if="form.suggestedQuestions.length" class="suggested-list">
        <label v-for="(_, index) in form.suggestedQuestions" :key="index">
          <input
            v-model="form.suggestedQuestions[index]"
            :name="`suggestedQuestion-${index}`"
            maxlength="200"
            required
          />
          <button
            type="button"
            title="删除预设问题"
            aria-label="删除预设问题"
            @click="removeSuggestedQuestion(index)"
          >
            <Trash2 :size="14" />
          </button>
        </label>
      </div>
      <p v-else class="configuration-hint">可以增加常用问题，帮助用户快速开始。</p>
    </section>

    <p v-if="errorMessage" class="configuration-error" role="alert">{{ errorMessage }}</p>
    <p v-else-if="successMessage" class="configuration-success" role="status">
      {{ successMessage }}
    </p>

    <footer>
      <button type="submit" :disabled="isSaving || !models.length">
        <LoaderCircle v-if="isSaving" class="spin" :size="15" />
        <Save v-else :size="15" />
        {{ isSaving ? '保存中' : '保存配置' }}
      </button>
    </footer>
  </form>
</template>

<style scoped>
.conversation-configuration {
  min-width: 0;
}

.conversation-configuration > section {
  padding: 20px 22px;
  border-bottom: 1px solid var(--color-line-soft);
}

.conversation-configuration section > header {
  display: flex;
  align-items: center;
  gap: 7px;
  margin-bottom: 14px;
  color: #344054;
}

.conversation-configuration section > header strong {
  font-size: 11px;
}

.configuration-grid,
.retrieval-settings {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.binding-list {
  display: grid;
  gap: 8px;
  margin-top: 12px;
}

.binding-row {
  padding: 10px;
  background: #f7f9fc;
  border: 1px solid #e2e7ee;
  border-radius: 6px;
}

.binding-row > header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 9px;
}

.binding-row > header strong,
.binding-row--tool > strong {
  color: #3f4b5d;
  font-size: 9px;
}

.binding-row--tool {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(150px, 0.8fr);
  align-items: center;
  gap: 10px;
}

.binding-row--tool label {
  display: grid;
  gap: 5px;
}

.knowledge-options small {
  margin-left: 4px;
  color: #9a641f;
  font-size: 7px;
}

.configuration-grid label,
.retrieval-settings label {
  min-width: 0;
  display: grid;
  gap: 6px;
}

.configuration-grid .wide {
  grid-column: 1 / -1;
}

.conversation-configuration label > span,
.suggested-heading > span {
  color: #667085;
  font-size: 9px;
  font-weight: 700;
}

.conversation-configuration input,
.conversation-configuration select,
.conversation-configuration textarea {
  width: 100%;
  min-width: 0;
  padding: 8px 9px;
  color: #273142;
  background: #ffffff;
  border: 1px solid #d8dfe9;
  border-radius: 5px;
  font-size: 10px;
}

.conversation-configuration textarea {
  resize: vertical;
  line-height: 1.55;
}

.knowledge-options {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 7px;
}

.knowledge-options label {
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 8px 9px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 5px;
  font-size: 9px;
}

.knowledge-options input,
.configuration-toggle input {
  width: auto;
}

.retrieval-settings {
  margin-top: 13px;
  padding-top: 13px;
  border-top: 1px dashed #dce2ea;
}

.retrieval-settings .configuration-toggle {
  display: flex;
  align-items: center;
  align-self: end;
  min-height: 34px;
  gap: 7px;
}

.suggested-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 13px;
}

.suggested-heading button,
.suggested-list button {
  width: 28px;
  height: 28px;
  display: grid;
  place-items: center;
  color: #596679;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 5px;
}

.suggested-list {
  display: grid;
  gap: 7px;
  margin-top: 8px;
}

.suggested-list label {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 28px;
  gap: 6px;
}

.suggested-list button {
  color: #98463f;
}

.configuration-hint,
.configuration-error,
.configuration-success {
  margin: 9px 0 0;
  color: var(--color-muted);
  font-size: 9px;
  line-height: 1.6;
}

.configuration-error,
.configuration-success {
  margin: 12px 22px 0;
  padding: 9px 10px;
  border-radius: 5px;
}

.configuration-error {
  color: #963b35;
  background: #fff4f2;
  border: 1px solid #efcfcb;
}

.configuration-success {
  color: #17685f;
  background: #edf8f5;
  border: 1px solid #cee9e3;
}

.conversation-configuration > footer {
  display: flex;
  justify-content: flex-end;
  padding: 14px 22px 22px;
}

.conversation-configuration > footer button {
  min-height: 34px;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 0 12px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
  border-radius: 5px;
  font-size: 9px;
  font-weight: 700;
}

@media (max-width: 560px) {
  .configuration-grid,
  .retrieval-settings,
  .knowledge-options {
    grid-template-columns: 1fr;
  }

  .configuration-grid .wide {
    grid-column: auto;
  }

  .binding-row--tool {
    grid-template-columns: 1fr;
  }
}
</style>
