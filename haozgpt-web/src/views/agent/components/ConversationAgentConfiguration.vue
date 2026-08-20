<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import {
  Bot,
  Database,
  LoaderCircle,
  MessageSquareText,
  Plus,
  Save,
  Sparkles,
  Trash2,
} from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../../api'

interface SelectionOption {
  id: number
  name: string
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
}

const props = defineProps<{
  draft: ConversationAgentDraft
  models: SelectionOption[]
  rerankModels: SelectionOption[]
  knowledgeBases: SelectionOption[]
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
function requestBody(snapshot: ConversationFormSnapshot): ConversationFormSnapshot {
  return {
    ...snapshot,
    name: snapshot.name.trim(),
    description: snapshot.description.trim(),
    systemPrompt: snapshot.systemPrompt.trim(),
    openingMessage: snapshot.openingMessage.trim(),
    suggestedQuestions: snapshot.suggestedQuestions.map(question => question.trim()),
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
  const submitted = requestBody(currentSnapshot())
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
      const savedSnapshot = snapshotFromDraft(savedDraft)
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
            v-model="form.knowledgeBaseIds"
            type="checkbox"
            name="conversationKnowledgeBaseIds"
            :value="knowledgeBase.id"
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
      <p v-else class="configuration-hint">未绑定知识库时按纯模型对话运行。</p>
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
}
</style>
