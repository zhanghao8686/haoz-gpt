<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import {
  Bot,
  CheckCircle2,
  ChevronRight,
  CircleAlert,
  FlaskConical,
  KeyRound,
  LoaderCircle,
  Plus,
  ServerCog,
} from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../api'

type ProviderType = 'OPENAI_COMPATIBLE' | 'BAILIAN'
type ModelCapability = 'CHAT' | 'EMBEDDING' | 'RERANK'
type ConfigStatus = 'ENABLED' | 'DISABLED'

interface ModelSummary {
  id: string | number
  name: string
  capability: ModelCapability
  modelName: string
  embeddingDimension?: number
  endpointOverride?: string
  status: ConfigStatus
}

interface ProviderSummary {
  id: string | number
  name: string
  providerType: ProviderType
  baseUrl: string
  apiKeyConfigured: boolean
  status: ConfigStatus
  models: ModelSummary[]
}

interface ConnectionTestResult {
  success: true
  detail: string
  actualEmbeddingDimension?: number
}

const providers = ref<ProviderSummary[]>([])
const selectedProviderId = ref<string | number>()
const editingProviderId = ref<string | number>()
const editingModelId = ref<string | number>()
const isLoading = ref(true)
const isSavingProvider = ref(false)
const isSavingModel = ref(false)
const pageError = ref('')
const providerError = ref('')
const modelError = ref('')
const testStates = reactive<Record<string, { state: 'testing' | 'success' | 'error'; detail: string }>>({})
const testRequestVersions = reactive<Record<string, number>>({})

const providerForm = reactive({
  name: '',
  providerType: 'OPENAI_COMPATIBLE' as ProviderType,
  baseUrl: '',
  apiKey: '',
})

const modelForm = reactive({
  name: '',
  capability: 'CHAT' as ModelCapability,
  modelName: '',
  embeddingDimension: 1024,
  endpointOverride: '',
  status: 'ENABLED' as ConfigStatus,
})

const selectedProvider = computed(() =>
  providers.value.find(({ id }) => id === selectedProviderId.value),
)

const providerSubmitLabel = computed(() =>
  editingProviderId.value ? '保存供应商' : '创建供应商',
)

const modelSubmitLabel = computed(() =>
  editingModelId.value ? '保存模型' : '创建模型',
)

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
 * 查询全部模型供应商。
 */
async function loadProviders(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    const response = await apiRequest<ProviderSummary[]>('/api/admin/v1/model-providers')
    providers.value = response.map((provider) => ({
      id: provider.id,
      name: provider.name,
      providerType: provider.providerType,
      baseUrl: provider.baseUrl,
      apiKeyConfigured: provider.apiKeyConfigured,
      status: provider.status,
      models: provider.models.map((model) => ({ ...model })),
    }))
    selectedProviderId.value ??= providers.value[0]?.id
  } catch (error) {
    pageError.value = errorDetail(error)
  } finally {
    isLoading.value = false
  }
}

/**
 * 清空供应商表单。
 */
function resetProviderForm(): void {
  editingProviderId.value = undefined
  providerForm.name = ''
  providerForm.providerType = 'OPENAI_COMPATIBLE'
  providerForm.baseUrl = ''
  providerForm.apiKey = ''
  providerError.value = ''
}

/**
 * 将供应商数据放入编辑表单，密钥保持为空。
 *
 * @param provider 供应商摘要
 */
function editProvider(provider: ProviderSummary): void {
  if (selectedProviderId.value !== provider.id) {
    resetModelForm()
  }
  selectedProviderId.value = provider.id
  editingProviderId.value = provider.id
  providerForm.name = provider.name
  providerForm.providerType = provider.providerType
  providerForm.baseUrl = provider.baseUrl
  providerForm.apiKey = ''
  providerError.value = ''
}

/**
 * 创建或更新供应商。
 */
async function saveProvider(): Promise<void> {
  providerError.value = ''
  isSavingProvider.value = true
  const payload = {
    name: providerForm.name.trim(),
    providerType: providerForm.providerType,
    baseUrl: providerForm.baseUrl.trim(),
    apiKey: providerForm.apiKey,
  }

  try {
    const providerId = editingProviderId.value
    const existingProvider = providers.value.find(({ id }) => id === providerId)
    const provider = await apiRequest<ProviderSummary>(
      providerId !== undefined
        ? `/api/admin/v1/model-providers/${providerId}`
        : '/api/admin/v1/model-providers',
      {
        method: providerId !== undefined ? 'PUT' : 'POST',
        body: JSON.stringify(payload),
      },
    )
    const index = providers.value.findIndex(({ id }) => id === provider.id)
    if (index >= 0) {
      providers.value[index] = {
        ...provider,
        models: provider.models.map((model) => ({ ...model })),
      }
    } else {
      providers.value.push({ ...provider, models: provider.models.map((model) => ({ ...model })) })
    }
    if (existingProvider) {
      existingProvider.models.forEach((model) => invalidateModelTest(model.id))
    }
    selectedProviderId.value = provider.id
    resetProviderForm()
  } catch (error) {
    providerError.value = errorDetail(error)
    providerForm.apiKey = ''
  } finally {
    isSavingProvider.value = false
  }
}

/**
 * 清空模型表单。
 */
function resetModelForm(): void {
  editingModelId.value = undefined
  modelForm.name = ''
  modelForm.capability = 'CHAT'
  modelForm.modelName = ''
  modelForm.embeddingDimension = 1024
  modelForm.endpointOverride = ''
  modelForm.status = 'ENABLED'
  modelError.value = ''
}

/**
 * 将模型数据放入编辑表单。
 *
 * @param model 模型摘要
 */
function editModel(model: ModelSummary): void {
  editingModelId.value = model.id
  modelForm.name = model.name
  modelForm.capability = model.capability
  modelForm.modelName = model.modelName
  modelForm.embeddingDimension = model.embeddingDimension ?? 1024
  modelForm.endpointOverride = model.endpointOverride ?? ''
  modelForm.status = model.status
  modelError.value = ''
}

/**
 * 从数值输入框读取正整数。
 *
 * @param event 输入事件
 */
function updateEmbeddingDimension(event: Event): void {
  modelForm.embeddingDimension = Number((event.target as HTMLInputElement).value)
}

/**
 * 创建或更新当前供应商下的模型。
 */
async function saveModel(): Promise<void> {
  const targetProvider = selectedProvider.value
  if (!targetProvider) {
    modelError.value = '请先创建或选择供应商'
    return
  }

  if (
    modelForm.capability === 'EMBEDDING'
    && (!Number.isInteger(modelForm.embeddingDimension) || modelForm.embeddingDimension <= 0)
  ) {
    modelError.value = 'Embedding 维度必须是正整数'
    return
  }

  modelError.value = ''
  isSavingModel.value = true
  const payload = {
    name: modelForm.name.trim(),
    capability: modelForm.capability,
    modelName: modelForm.modelName.trim(),
    ...(modelForm.capability === 'EMBEDDING'
      ? { embeddingDimension: modelForm.embeddingDimension }
      : {}),
    ...(modelForm.endpointOverride.trim()
      ? { endpointOverride: modelForm.endpointOverride.trim() }
      : {}),
    status: modelForm.status,
  }

  try {
    const modelId = editingModelId.value
    const model = await apiRequest<ModelSummary>(
      modelId !== undefined
        ? `/api/admin/v1/model-configs/${modelId}`
        : `/api/admin/v1/model-providers/${targetProvider.id}/models`,
      {
        method: modelId !== undefined ? 'PUT' : 'POST',
        body: JSON.stringify(payload),
      },
    )
    const index = targetProvider.models.findIndex(({ id }) => id === model.id)
    if (index >= 0) {
      targetProvider.models[index] = model
    } else {
      targetProvider.models.push(model)
    }
    invalidateModelTest(model.id)
    resetModelForm()
  } catch (error) {
    modelError.value = errorDetail(error)
  } finally {
    isSavingModel.value = false
  }
}

/**
 * 测试指定模型连接并记录本地状态。
 *
 * @param model 模型摘要
 */
async function testModel(model: ModelSummary): Promise<void> {
  const key = String(model.id)
  const requestVersion = (testRequestVersions[key] ?? 0) + 1
  testRequestVersions[key] = requestVersion
  testStates[key] = { state: 'testing', detail: '测试中' }

  try {
    const result = await apiRequest<ConnectionTestResult>(
      `/api/admin/v1/model-configs/${model.id}/test`,
      { method: 'POST' },
    )
    if (testRequestVersions[key] !== requestVersion) {
      return
    }
    testStates[key] = {
      state: 'success',
      detail: result.actualEmbeddingDimension
        ? `${result.detail} · 实际维度 ${result.actualEmbeddingDimension}`
        : result.detail,
    }
  } catch (error) {
    if (testRequestVersions[key] !== requestVersion) {
      return
    }
    testStates[key] = { state: 'error', detail: errorDetail(error) }
  }
}

/**
 * 清除模型测试状态，并使尚未返回的旧请求失效。
 *
 * @param modelId 模型主键
 */
function invalidateModelTest(modelId: string | number): void {
  const key = String(modelId)
  testRequestVersions[key] = (testRequestVersions[key] ?? 0) + 1
  delete testStates[key]
}

onMounted(loadProviders)
</script>

<template>
  <main class="model-workspace">
    <header class="workspace-header">
      <div class="workspace-heading">
        <span class="workspace-heading__icon"><ServerCog :size="18" /></span>
        <div>
          <h1>模型配置</h1>
          <p>供应商、模型能力与连接状态</p>
        </div>
      </div>

    </header>

    <div class="workspace-layout">
      <aside class="provider-sidebar" aria-label="模型供应商">
        <div class="section-heading">
          <div>
            <strong>供应商</strong>
            <span>{{ providers.length }} 项</span>
          </div>
          <button class="icon-button" type="button" title="新建供应商" @click="resetProviderForm">
            <Plus :size="16" />
          </button>
        </div>

        <div v-if="isLoading" class="empty-state">
          <LoaderCircle class="spin" :size="18" />
          <span>正在加载供应商</span>
        </div>
        <p v-else-if="pageError" class="form-error" role="alert">{{ pageError }}</p>
        <div v-else-if="providers.length" class="provider-list">
          <button
            v-for="provider in providers"
            :key="provider.id"
            class="provider-item"
            :class="{ 'provider-item--active': selectedProviderId === provider.id }"
            type="button"
            @click="editProvider(provider)"
          >
            <span class="provider-item__icon"><ServerCog :size="16" /></span>
            <span class="provider-item__copy">
              <strong>{{ provider.name }}</strong>
              <small>
                {{ provider.providerType === 'BAILIAN' ? '阿里云百炼' : 'OpenAI Compatible' }}
                · {{ provider.apiKeyConfigured ? 'API Key 已配置' : 'API Key 未配置' }}
              </small>
            </span>
            <ChevronRight :size="15" />
          </button>
        </div>
        <div v-else class="empty-state">
          <ServerCog :size="20" />
          <strong>还没有供应商</strong>
          <span>在右侧填写连接信息。</span>
        </div>
      </aside>

      <section class="configuration-content">
        <section class="configuration-section" aria-labelledby="provider-heading">
          <div class="content-heading">
            <div>
              <span class="eyebrow">Provider</span>
              <h2 id="provider-heading">{{ editingProviderId ? '编辑供应商' : '添加供应商' }}</h2>
            </div>
            <span
              v-if="editingProviderId !== undefined && selectedProvider?.apiKeyConfigured"
              class="key-status"
            >
              <KeyRound :size="13" />
              API Key 已配置
            </span>
          </div>

          <form class="configuration-form" data-testid="provider-form" @submit.prevent="saveProvider">
            <label class="form-field">
              <span>名称 <small>必填</small></span>
              <input v-model="providerForm.name" name="providerName" required />
            </label>
            <label class="form-field">
              <span>供应商类型 <small>必填</small></span>
              <select v-model="providerForm.providerType" name="providerType" required>
                <option value="OPENAI_COMPATIBLE">OpenAI Compatible</option>
                <option value="BAILIAN">阿里云百炼</option>
              </select>
            </label>
            <label class="form-field form-field--wide">
              <span>Base URL <small>必填</small></span>
              <input v-model="providerForm.baseUrl" name="baseUrl" type="url" required />
            </label>
            <label class="form-field form-field--wide">
              <span>API Key <small>{{ editingProviderId ? '留空保留已保存密钥' : '必填' }}</small></span>
              <input
                v-model="providerForm.apiKey"
                name="apiKey"
                type="password"
                autocomplete="new-password"
                :required="!editingProviderId"
              />
            </label>
            <p v-if="providerError" class="form-error form-field--wide" role="alert">
              {{ providerError }}
            </p>
            <div class="form-actions form-field--wide">
              <button v-if="editingProviderId" class="secondary-button" type="button" @click="resetProviderForm">
                取消编辑
              </button>
              <button class="primary-button" type="submit" :disabled="isSavingProvider">
                <LoaderCircle v-if="isSavingProvider" class="spin" :size="15" />
                <Plus v-else :size="15" />
                <span>{{ isSavingProvider ? '保存中' : providerSubmitLabel }}</span>
              </button>
            </div>
          </form>
        </section>

        <section class="configuration-section" aria-labelledby="model-heading">
          <div class="content-heading">
            <div>
              <span class="eyebrow">Models</span>
              <h2 id="model-heading">模型能力</h2>
            </div>
            <span class="selected-provider">{{ selectedProvider?.name ?? '未选择供应商' }}</span>
          </div>

          <div v-if="selectedProvider?.models.length" class="model-table-wrap">
            <table class="model-table">
              <thead>
                <tr>
                  <th>名称</th>
                  <th>能力</th>
                  <th>模型名</th>
                  <th>状态</th>
                  <th>连接测试</th>
                  <th aria-label="操作" />
                </tr>
              </thead>
              <tbody>
                <tr v-for="model in selectedProvider.models" :key="model.id">
                  <td>
                    <strong>{{ model.name }}</strong>
                    <small v-if="model.embeddingDimension">维度 {{ model.embeddingDimension }}</small>
                  </td>
                  <td><span class="capability-badge">{{ model.capability }}</span></td>
                  <td class="model-name">{{ model.modelName }}</td>
                  <td>{{ model.status === 'ENABLED' ? '启用' : '停用' }}</td>
                  <td>
                    <span
                      v-if="testStates[String(model.id)]"
                      class="test-state"
                      :class="`test-state--${testStates[String(model.id)]?.state}`"
                      role="status"
                      aria-live="polite"
                    >
                      <LoaderCircle
                        v-if="testStates[String(model.id)]?.state === 'testing'"
                        class="spin"
                        :size="14"
                      />
                      <CheckCircle2
                        v-else-if="testStates[String(model.id)]?.state === 'success'"
                        :size="14"
                      />
                      <CircleAlert v-else :size="14" />
                      {{ testStates[String(model.id)]?.detail }}
                    </span>
                    <span v-else class="test-state">尚未测试</span>
                  </td>
                  <td class="row-actions">
                    <button type="button" @click="editModel(model)">编辑</button>
                    <button
                      type="button"
                      :data-testid="`test-model-${model.id}`"
                      :disabled="testStates[String(model.id)]?.state === 'testing'"
                      @click="testModel(model)"
                    >
                      <FlaskConical :size="14" />
                      测试
                    </button>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <div v-else class="model-empty">
            <Bot :size="20" />
            <span>{{ selectedProvider ? '当前供应商还没有模型' : '先创建或选择供应商' }}</span>
          </div>

          <form class="configuration-form model-form" data-testid="model-form" @submit.prevent="saveModel">
            <label class="form-field">
              <span>配置名称 <small>必填</small></span>
              <input v-model="modelForm.name" name="modelName" required />
            </label>
            <label class="form-field">
              <span>能力 <small>必填</small></span>
              <select v-model="modelForm.capability" name="capability" required>
                <option value="CHAT">Chat</option>
                <option value="EMBEDDING">Embedding</option>
                <option value="RERANK">Rerank</option>
              </select>
            </label>
            <label class="form-field">
              <span>供应商模型名 <small>必填</small></span>
              <input v-model="modelForm.modelName" name="remoteModelName" required />
            </label>
            <label v-if="modelForm.capability === 'EMBEDDING'" class="form-field">
              <span>Embedding 维度 <small>正整数</small></span>
              <input
                :value="modelForm.embeddingDimension"
                name="embeddingDimension"
                type="number"
                min="1"
                step="1"
                required
                @input="updateEmbeddingDimension"
              />
            </label>
            <label class="form-field">
              <span>专用端点 <small>可选</small></span>
              <input v-model="modelForm.endpointOverride" name="endpointOverride" type="url" />
            </label>
            <label class="form-field">
              <span>状态</span>
              <select v-model="modelForm.status" name="modelStatus">
                <option value="ENABLED">启用</option>
                <option value="DISABLED">停用</option>
              </select>
            </label>
            <p v-if="modelError" class="form-error form-field--wide" role="alert">{{ modelError }}</p>
            <div class="form-actions form-field--wide">
              <button v-if="editingModelId" class="secondary-button" type="button" @click="resetModelForm">
                取消编辑
              </button>
              <button
                class="primary-button"
                type="submit"
                :disabled="isSavingModel || !selectedProvider"
              >
                <LoaderCircle v-if="isSavingModel" class="spin" :size="15" />
                <Plus v-else :size="15" />
                <span>{{ isSavingModel ? '保存中' : modelSubmitLabel }}</span>
              </button>
            </div>
          </form>
        </section>
      </section>
    </div>
  </main>
</template>

<style scoped>
.model-workspace {
  width: 100%;
  height: 100%;
  min-height: 0;
  display: grid;
  grid-template-rows: 58px minmax(0, 1fr);
  color: var(--color-ink);
  background: var(--color-canvas);
}

.workspace-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 18px;
  padding: 0 18px;
  background: var(--color-panel);
  border-bottom: 1px solid var(--color-line);
}

.workspace-heading {
  display: flex;
  align-items: center;
}

.workspace-heading {
  min-width: 0;
  gap: 10px;
}

.workspace-heading__icon {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  color: #ffffff;
  background: var(--color-rail);
  border-radius: 6px;
}

.workspace-heading h1,
.workspace-heading p {
  margin: 0;
}

.workspace-heading h1 {
  font-size: 15px;
  line-height: 1.2;
}

.workspace-heading p {
  margin-top: 3px;
  color: var(--color-muted);
  font-size: 10px;
}

.icon-button,
.primary-button,
.secondary-button,
.row-actions button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 6px;
}

.icon-button {
  width: 34px;
  height: 34px;
  color: #526078;
  background: #ffffff;
  border: 1px solid var(--color-line);
}

.primary-button,
.secondary-button {
  height: 34px;
  gap: 7px;
  padding: 0 12px;
  font-size: 12px;
  font-weight: 700;
}

.primary-button {
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
}

.secondary-button {
  color: #344054;
  background: #ffffff;
  border: 1px solid var(--color-line);
}

.primary-button:disabled,
.secondary-button:disabled,
.icon-button:disabled,
.row-actions button:disabled {
  opacity: 0.55;
}

.workspace-layout {
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-columns: 270px minmax(0, 1fr);
}

.provider-sidebar {
  min-height: 0;
  padding: 18px 12px;
  overflow: auto;
  background: #f3f6fb;
  border-right: 1px solid var(--color-line);
}

.section-heading,
.section-heading > div,
.content-heading,
.form-actions,
.key-status,
.test-state,
.row-actions {
  display: flex;
  align-items: center;
}

.section-heading {
  justify-content: space-between;
  padding: 0 4px 12px;
}

.section-heading > div {
  gap: 7px;
}

.section-heading strong {
  font-size: 12px;
}

.section-heading span {
  color: var(--color-muted);
  font-size: 10px;
}

.provider-list {
  display: grid;
  gap: 5px;
}

.provider-item {
  width: 100%;
  min-width: 0;
  display: grid;
  grid-template-columns: 32px minmax(0, 1fr) auto;
  align-items: center;
  gap: 9px;
  padding: 9px;
  color: #46536a;
  background: transparent;
  border: 1px solid transparent;
  border-radius: 6px;
  text-align: left;
}

.provider-item:hover,
.provider-item--active {
  background: #ffffff;
  border-color: #dbe3ee;
}

.provider-item--active {
  color: var(--color-accent-strong);
  box-shadow: 0 2px 8px rgba(31, 52, 48, 0.05);
}

.provider-item__icon {
  width: 32px;
  height: 32px;
  display: grid;
  place-items: center;
  color: var(--color-accent-strong);
  background: var(--color-accent-soft);
  border-radius: 6px;
}

.provider-item__copy {
  min-width: 0;
}

.provider-item__copy strong,
.provider-item__copy small {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.provider-item__copy strong {
  font-size: 12px;
}

.provider-item__copy small {
  margin-top: 4px;
  color: var(--color-muted);
  font-size: 9px;
}

.empty-state,
.model-empty {
  display: grid;
  justify-items: center;
  gap: 7px;
  color: var(--color-muted);
  font-size: 11px;
  text-align: center;
}

.empty-state {
  padding: 34px 12px;
}

.configuration-content {
  min-width: 0;
  min-height: 0;
  padding: 22px 26px 36px;
  overflow: auto;
}

.configuration-section {
  width: min(100%, 1120px);
  min-width: 0;
  margin: 0 auto;
  padding: 0 0 27px;
}

.configuration-section + .configuration-section {
  padding-top: 25px;
  border-top: 1px solid var(--color-line);
}

.content-heading {
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 17px;
}

.eyebrow {
  color: var(--color-accent-strong);
  font-size: 9px;
  font-weight: 800;
  text-transform: uppercase;
}

.content-heading h2 {
  margin: 4px 0 0;
  font-size: 17px;
}

.key-status,
.selected-provider,
.capability-badge {
  border-radius: 5px;
  font-size: 10px;
  font-weight: 700;
}

.key-status {
  gap: 6px;
  padding: 6px 8px;
  color: #176e52;
  background: #eaf7f3;
  border: 1px solid #c7e7df;
}

.selected-provider,
.capability-badge {
  padding: 5px 7px;
  color: var(--color-accent-strong);
  background: var(--color-accent-soft);
  border: 1px solid #cfdbff;
}

.configuration-form {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px 16px;
}

.model-form {
  margin-top: 20px;
  padding-top: 20px;
  border-top: 1px solid var(--color-line-soft);
}

.form-field {
  min-width: 0;
  display: grid;
  gap: 7px;
  color: #4d5a58;
  font-size: 11px;
  font-weight: 700;
}

.form-field > span {
  display: flex;
  justify-content: space-between;
  gap: 10px;
}

.form-field small {
  color: var(--color-subtle);
  font-size: 9px;
  font-weight: 500;
}

.form-field input,
.form-field select {
  width: 100%;
  min-width: 0;
  height: 38px;
  padding: 0 10px;
  color: var(--color-ink);
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.form-field--wide {
  grid-column: 1 / -1;
}

.form-actions {
  justify-content: flex-end;
  gap: 8px;
}

.form-error {
  margin: 0;
  padding: 9px 10px;
  color: #9f342d;
  background: #fff1ef;
  border: 1px solid #f0cbc7;
  border-radius: 6px;
  font-size: 11px;
}

.model-table-wrap {
  width: 100%;
  min-width: 0;
  max-width: 100%;
  overflow-x: auto;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

.model-table {
  width: 100%;
  min-width: 820px;
  border-collapse: collapse;
  background: #ffffff;
  font-size: 11px;
}

.model-table th,
.model-table td {
  padding: 11px 12px;
  border-bottom: 1px solid var(--color-line-soft);
  text-align: left;
  vertical-align: middle;
}

.model-table tr:last-child td {
  border-bottom: 0;
}

.model-table th {
  color: var(--color-muted);
  background: #f8fafc;
  font-size: 9px;
  font-weight: 800;
  text-transform: uppercase;
}

.model-table td strong,
.model-table td small {
  display: block;
}

.model-table td small {
  margin-top: 4px;
  color: var(--color-muted);
  font-size: 9px;
}

.model-name {
  max-width: 220px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.test-state {
  gap: 5px;
  color: var(--color-muted);
  white-space: nowrap;
}

.test-state--success {
  color: #247655;
}

.test-state--error {
  color: var(--color-danger);
}

.row-actions {
  justify-content: flex-end;
  gap: 5px;
}

.row-actions button {
  min-height: 28px;
  gap: 5px;
  padding: 0 8px;
  color: #475552;
  background: #ffffff;
  border: 1px solid var(--color-line);
  font-size: 10px;
}

.model-empty {
  padding: 22px;
  background: #f7f9fc;
  border: 1px dashed #ccd6e4;
  border-radius: 7px;
}

.spin {
  animation: spin 800ms linear infinite;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

@media (max-width: 860px) {
  .model-workspace {
    max-width: 100vw;
    height: 100%;
    overflow: auto;
    overflow-x: hidden;
  }

  .workspace-header {
    position: sticky;
    top: 0;
    z-index: 10;
    width: 100%;
    min-width: 0;
  }

  .workspace-layout {
    width: 100%;
    max-width: 100%;
    display: block;
  }

  .provider-sidebar {
    min-height: auto;
    border-right: 0;
    border-bottom: 1px solid var(--color-line);
  }

  .provider-list {
    grid-template-columns: repeat(auto-fit, minmax(210px, 1fr));
  }

  .configuration-content {
    width: 100%;
    max-width: 100%;
    overflow: visible;
    padding: 20px 16px 32px;
  }

  .configuration-section {
    width: 100%;
    max-width: 100%;
  }
}

@media (max-width: 620px) {
  .workspace-header {
    padding: 0 10px;
  }

  .workspace-heading p,
  .session-user {
    display: none;
  }

  .configuration-form {
    grid-template-columns: 1fr;
  }

  .form-field--wide {
    grid-column: auto;
  }

  .content-heading {
    align-items: flex-start;
  }
}

@media (prefers-reduced-motion: reduce) {
  .spin {
    animation: none;
  }
}
</style>
