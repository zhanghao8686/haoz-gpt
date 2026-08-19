<script setup lang="ts">
import { computed, onActivated, reactive, ref, watch } from 'vue'
import {
  Bot,
  Braces,
  CheckCircle2,
  Database,
  LoaderCircle,
  Save,
  Wrench,
} from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../../api'

export interface AgentConfiguration {
  id: number
  name: string
  description?: string
  status: 'DRAFT'
  modelConfigId: number
  systemPrompt: string
  draftVersion: number
  knowledgeBaseIds: number[]
}

interface SelectionOption {
  id: number
  name: string
  status?: 'ENABLED' | 'DISABLED' | 'ACTIVE' | 'ARCHIVED'
}

interface AgentCapabilityView {
  toolIds: number[]
  skillIds: number[]
}

const props = defineProps<{
  agent?: AgentConfiguration
  models: SelectionOption[]
  knowledgeBases: SelectionOption[]
}>()

const emit = defineEmits<{
  updated: [agent: AgentConfiguration]
  dirty: [value: boolean]
}>()

const tools = ref<SelectionOption[]>([])
const skills = ref<SelectionOption[]>([])
const selectedToolIds = ref<number[]>([])
const selectedSkillIds = ref<number[]>([])
const isLoading = ref(false)
const isSaving = ref(false)
const errorMessage = ref('')
const successMessage = ref('')
let loadSequence = 0
const hasLoadedCapabilities = ref(false)
const capabilitySelectionBaseline = ref('')
const configurationBaseline = ref('')

const form = reactive({
  name: '',
  description: '',
  modelConfigId: 0,
  systemPrompt: '',
  knowledgeBaseIds: [] as number[],
})

const bindableTools = computed(() => tools.value.filter(({ id, status }) =>
  status !== 'DISABLED' || selectedToolIds.value.includes(id),
))
const bindableSkills = computed(() => skills.value.filter(({ id, status }) =>
  status !== 'DISABLED' || selectedSkillIds.value.includes(id),
))
const isDirty = computed(() => hasLoadedCapabilities.value && (
  configurationSelectionKey() !== configurationBaseline.value
  || capabilitySelectionKey(
    selectedToolIds.value,
    selectedSkillIds.value,
  ) !== capabilitySelectionBaseline.value
))

/**
 * 生成能力选择的稳定比较值。
 *
 * @param toolIds 工具主键
 * @param skillIds 技能主键
 * @return 稳定比较值
 */
function capabilitySelectionKey(toolIds: number[], skillIds: number[]): string {
  return JSON.stringify({
    toolIds: [...toolIds].sort((left, right) => left - right),
    skillIds: [...skillIds].sort((left, right) => left - right),
  })
}

/**
 * 生成基础配置表单的稳定比较值。
 *
 * @return 稳定比较值
 */
function configurationSelectionKey(): string {
  return JSON.stringify({
    name: form.name,
    description: form.description,
    modelConfigId: form.modelConfigId,
    systemPrompt: form.systemPrompt,
    knowledgeBaseIds: [...form.knowledgeBaseIds].sort((left, right) => left - right),
  })
}

/**
 * 将未知错误转为界面可读信息。
 *
 * @param error 捕获到的错误
 * @return 错误说明
 */
function errorDetail(error: unknown): string {
  return apiErrorMessage(error, '请求失败，请稍后重试')
}

/**
 * 使用当前 Agent 初始化基础配置表单。
 */
function resetForm(): void {
  const agent = props.agent
  form.name = agent?.name ?? ''
  form.description = agent?.description ?? ''
  form.modelConfigId = agent?.modelConfigId ?? props.models[0]?.id ?? 0
  form.systemPrompt = agent?.systemPrompt ?? ''
  form.knowledgeBaseIds = [...(agent?.knowledgeBaseIds ?? [])]
  errorMessage.value = ''
  successMessage.value = ''
}

/**
 * 加载当前 Agent 可绑定的工具、技能和已选能力。
 */
async function loadCapabilities(): Promise<void> {
  const agent = props.agent
  hasLoadedCapabilities.value = false
  resetForm()
  tools.value = []
  skills.value = []
  selectedToolIds.value = []
  selectedSkillIds.value = []
  if (!agent) {
    configurationBaseline.value = configurationSelectionKey()
    capabilitySelectionBaseline.value = capabilitySelectionKey([], [])
    hasLoadedCapabilities.value = true
    return
  }

  const requestSequence = ++loadSequence
  isLoading.value = true
  try {
    const [toolResponse, skillResponse, capabilityResponse] = await Promise.all([
      apiRequest<SelectionOption[]>('/api/admin/v1/tools'),
      apiRequest<SelectionOption[]>('/api/admin/v1/skills'),
      apiRequest<AgentCapabilityView>(`/api/admin/v1/agents/${agent.id}/capabilities`),
    ])
    if (requestSequence !== loadSequence) {
      return
    }
    tools.value = toolResponse
    skills.value = skillResponse
    selectedToolIds.value = [...(capabilityResponse.toolIds ?? [])]
    selectedSkillIds.value = [...(capabilityResponse.skillIds ?? [])]
    capabilitySelectionBaseline.value = capabilitySelectionKey(
      selectedToolIds.value,
      selectedSkillIds.value,
    )
    configurationBaseline.value = configurationSelectionKey()
  } catch (error) {
    if (requestSequence === loadSequence) {
      errorMessage.value = errorDetail(error)
      capabilitySelectionBaseline.value = capabilitySelectionKey(
        selectedToolIds.value,
        selectedSkillIds.value,
      )
      configurationBaseline.value = configurationSelectionKey()
    }
  } finally {
    if (requestSequence === loadSequence) {
      isLoading.value = false
      hasLoadedCapabilities.value = true
    }
  }
}

/**
 * 返回缓存工作台时刷新工具和技能目录，不覆盖未保存表单及能力选择。
 */
async function refreshCapabilityOptions(): Promise<void> {
  if (!props.agent) {
    return
  }

  const requestSequence = ++loadSequence
  isLoading.value = true
  try {
    const selectionBaselineAtRequest = capabilitySelectionBaseline.value
    const [toolResponse, skillResponse, capabilityResponse] = await Promise.all([
      apiRequest<SelectionOption[]>('/api/admin/v1/tools'),
      apiRequest<SelectionOption[]>('/api/admin/v1/skills'),
      apiRequest<AgentCapabilityView>(`/api/admin/v1/agents/${props.agent.id}/capabilities`),
    ])
    if (requestSequence !== loadSequence) {
      return
    }
    tools.value = toolResponse
    skills.value = skillResponse
    const currentSelection = capabilitySelectionKey(
      selectedToolIds.value,
      selectedSkillIds.value,
    )
    if (currentSelection === selectionBaselineAtRequest) {
      selectedToolIds.value = [...(capabilityResponse.toolIds ?? [])]
      selectedSkillIds.value = [...(capabilityResponse.skillIds ?? [])]
      capabilitySelectionBaseline.value = capabilitySelectionKey(
        selectedToolIds.value,
        selectedSkillIds.value,
      )
    }
  } catch (error) {
    if (requestSequence === loadSequence) {
      errorMessage.value = errorDetail(error)
    }
  } finally {
    if (requestSequence === loadSequence) {
      isLoading.value = false
    }
  }
}

/**
 * 保存 Agent 基础配置和工具技能绑定。
 */
async function saveConfiguration(): Promise<void> {
  const agent = props.agent
  if (!agent) {
    return
  }

  errorMessage.value = ''
  successMessage.value = ''
  isSaving.value = true
  try {
    const updatedAgent = await apiRequest<AgentConfiguration>(
      `/api/admin/v1/agents/${agent.id}`,
      {
        method: 'PUT',
        body: JSON.stringify({
          name: form.name.trim(),
          description: form.description.trim(),
          modelConfigId: form.modelConfigId,
          systemPrompt: form.systemPrompt.trim(),
          knowledgeBaseIds: [...form.knowledgeBaseIds],
        }),
      },
    )
    configurationBaseline.value = configurationSelectionKey()
    emit('updated', updatedAgent)
    try {
      await apiRequest<AgentCapabilityView>(
        `/api/admin/v1/agents/${agent.id}/capabilities`,
        {
          method: 'PUT',
          body: JSON.stringify({
            toolIds: [...selectedToolIds.value],
            skillIds: [...selectedSkillIds.value],
          }),
        },
      )
      capabilitySelectionBaseline.value = capabilitySelectionKey(
        selectedToolIds.value,
        selectedSkillIds.value,
      )
      successMessage.value = 'Agent 配置已保存'
    } catch (error) {
      errorMessage.value = `基础配置已保存，能力绑定失败：${errorDetail(error)}`
    }
  } catch (error) {
    errorMessage.value = errorDetail(error)
  } finally {
    isSaving.value = false
  }
}

watch(() => props.agent?.id, loadCapabilities, { immediate: true })
watch(isDirty, value => emit('dirty', value), { immediate: true })
watch(
  () => props.models.map(({ id }) => id),
  () => {
    if (!props.models.some(({ id }) => id === form.modelConfigId)) {
      form.modelConfigId = props.models[0]?.id ?? 0
    }
  },
)
onActivated(() => {
  if (hasLoadedCapabilities.value) {
    void refreshCapabilityOptions()
  }
})
</script>

<template>
  <section class="agent-configuration">
    <header class="configuration-heading">
      <div class="configuration-heading__icon"><Bot :size="19" /></div>
      <div>
        <strong>{{ agent?.name ?? 'Agent 配置' }}</strong>
        <span>模型、提示词和可用能力</span>
      </div>
      <CheckCircle2 v-if="successMessage" :size="18" />
    </header>

    <div v-if="!agent" class="configuration-empty">
      <Bot :size="20" />
      <strong>还没有可配置的 Agent</strong>
      <span>先创建一个 Agent 草稿。</span>
    </div>

    <form
      v-else
      class="configuration-form"
      data-testid="agent-config-form"
      @submit.prevent="saveConfiguration"
    >
      <section class="configuration-section">
        <div class="section-heading"><Bot :size="16" /><strong>基本信息</strong></div>
        <div class="form-grid">
          <label>
            <span>Agent 名称</span>
            <input v-model="form.name" name="configAgentName" maxlength="100" required />
          </label>
          <label>
            <span>AI 模型</span>
            <select v-model="form.modelConfigId" name="configModelId" required>
              <option v-for="model in models" :key="model.id" :value="model.id">
                {{ model.name }}
              </option>
            </select>
          </label>
          <label class="form-grid__wide">
            <span>说明</span>
            <input v-model="form.description" name="configAgentDescription" maxlength="500" />
          </label>
          <label class="form-grid__wide">
            <span>系统提示词</span>
            <textarea
              v-model="form.systemPrompt"
              name="configSystemPrompt"
              rows="6"
              required
            />
          </label>
        </div>
        <p
          v-if="!models.length"
          class="section-empty section-empty--warning"
          data-testid="agent-config-model-hint"
          role="status"
        >
          请先在模型页配置并启用聊天模型
        </p>
      </section>

      <section class="configuration-section">
        <div class="section-heading"><Database :size="16" /><strong>知识库</strong></div>
        <div v-if="knowledgeBases.length" class="option-grid">
          <label v-for="knowledgeBase in knowledgeBases" :key="knowledgeBase.id">
            <input
              v-model="form.knowledgeBaseIds"
              type="checkbox"
              name="configKnowledgeBaseIds"
              :value="knowledgeBase.id"
            />
            <span>{{ knowledgeBase.name }}</span>
          </label>
        </div>
        <p v-else class="section-empty">没有可用知识库</p>
      </section>

      <section class="configuration-section">
        <div class="section-heading"><Wrench :size="16" /><strong>工具</strong></div>
        <div v-if="isLoading" class="loading-state">
          <LoaderCircle class="spin" :size="16" />
          <span>正在加载能力</span>
        </div>
        <div v-else-if="bindableTools.length" class="option-grid">
          <label v-for="tool in bindableTools" :key="tool.id">
            <input
              v-model="selectedToolIds"
              type="checkbox"
              name="configToolIds"
              :value="tool.id"
            />
            <span>{{ tool.name }}</span>
          </label>
        </div>
        <p v-else class="section-empty">没有可用工具</p>
      </section>

      <section class="configuration-section">
        <div class="section-heading"><Braces :size="16" /><strong>技能</strong></div>
        <div v-if="!isLoading && bindableSkills.length" class="option-grid">
          <label v-for="skill in bindableSkills" :key="skill.id">
            <input
              v-model="selectedSkillIds"
              type="checkbox"
              name="configSkillIds"
              :value="skill.id"
            />
            <span>{{ skill.name }}</span>
          </label>
        </div>
        <p v-else-if="!isLoading" class="section-empty">没有可用技能</p>
      </section>

      <p v-if="errorMessage" class="form-message form-message--error" role="alert">
        {{ errorMessage }}
      </p>
      <p v-else-if="successMessage" class="form-message form-message--success" role="status">
        {{ successMessage }}
      </p>

      <div class="form-actions">
        <button class="save-button" type="submit" :disabled="isSaving || isLoading || !models.length">
          <LoaderCircle v-if="isSaving" class="spin" :size="15" />
          <Save v-else :size="15" />
          <span>{{ isSaving ? '保存中' : '保存配置' }}</span>
        </button>
      </div>
    </form>
  </section>
</template>

<style scoped>
.agent-configuration {
  height: 100%;
  min-height: 0;
  overflow: auto;
  background: #f7f9fc;
  border-right: 1px solid var(--color-line);
}

.configuration-heading {
  position: sticky;
  top: 0;
  z-index: 3;
  min-height: 58px;
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto;
  align-items: center;
  gap: 10px;
  padding: 10px 22px;
  background: rgba(255, 255, 255, 0.97);
  border-bottom: 1px solid var(--color-line);
}

.configuration-heading__icon {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  color: #ffffff;
  background: var(--color-accent);
  border-radius: 7px;
}

.configuration-heading strong,
.configuration-heading span {
  display: block;
}

.configuration-heading strong {
  color: var(--color-ink);
  font-size: 14px;
}

.configuration-heading span {
  margin-top: 3px;
  color: var(--color-muted);
  font-size: 10px;
}

.configuration-heading > svg {
  color: #19936a;
}

.configuration-form {
  display: grid;
  gap: 13px;
  padding: 18px 22px 32px;
}

.configuration-section {
  padding: 16px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

.section-heading {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 13px;
  color: var(--color-accent-strong);
  font-size: 12px;
}

.form-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 13px;
}

.form-grid label,
.option-grid label {
  min-width: 0;
}

.form-grid label {
  display: grid;
  gap: 7px;
  color: #475467;
  font-size: 11px;
  font-weight: 650;
}

.form-grid__wide {
  grid-column: 1 / -1;
}

.form-grid input,
.form-grid select,
.form-grid textarea {
  width: 100%;
  min-width: 0;
  color: #344054;
  background: #ffffff;
  border: 1px solid #d8e0e8;
  border-radius: 6px;
  font-size: 12px;
}

.form-grid input,
.form-grid select {
  height: 36px;
  padding: 0 10px;
}

.form-grid textarea {
  min-height: 116px;
  padding: 10px;
  resize: vertical;
  line-height: 1.55;
}

.option-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.option-grid label {
  min-height: 36px;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  color: #475467;
  background: #f9fafb;
  border: 1px solid #e3e8ef;
  border-radius: 6px;
  font-size: 11px;
}

.option-grid input {
  accent-color: var(--color-accent-strong);
}

.loading-state,
.configuration-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--color-muted);
  font-size: 11px;
}

.configuration-empty {
  height: calc(100% - 58px);
  flex-direction: column;
}

.configuration-empty strong {
  color: var(--color-ink);
}

.section-empty {
  margin: 0;
  color: #98a2b3;
  font-size: 11px;
}

.section-empty--warning {
  margin-top: 10px;
  color: #9a681c;
}

.form-message {
  margin: 0;
  padding: 9px 11px;
  border-radius: 6px;
  font-size: 11px;
}

.form-message--error {
  color: #9c352e;
  background: #fff2f0;
  border: 1px solid #efc4bf;
}

.form-message--success {
  color: #176e52;
  background: #edf9f4;
  border: 1px solid #bfe7d6;
}

.form-actions {
  display: flex;
  justify-content: flex-end;
}

.save-button {
  height: 36px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  padding: 0 14px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
  border-radius: 6px;
  font-size: 12px;
  font-weight: 700;
}

.save-button:disabled {
  color: #7a8784;
  background: #eef1f5;
  border-color: #dce3ed;
}

@media (max-width: 900px) {
  .form-grid,
  .option-grid {
    grid-template-columns: 1fr;
  }
}
</style>
