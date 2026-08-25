<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import {
  CheckCircle2,
  CircleAlert,
  FlaskConical,
  LoaderCircle,
  Pencil,
  Plus,
  Power,
  X,
} from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../api'

type ServiceType = 'MINERU' | 'ASR' | 'TTS'

interface ExternalServiceConfiguration {
  id: number
  name: string
  serviceType: ServiceType
  providerCode: string
  baseUrl: string
  credentialMasked?: string
  configSchemaVersion: number
  config: Record<string, unknown>
  status: 'ENABLED' | 'DISABLED'
  testStatus: 'UNTESTED' | 'SUCCEEDED' | 'FAILED'
  lastTestedAt?: string
  errorSummary?: string
  createdAt: string
  updatedAt: string
}

interface UsageImpact {
  importBatchCount: number
  documentCount: number
  attachmentCount: number
}

interface StatusUpdate {
  configuration: ExternalServiceConfiguration
  impact: UsageImpact
}

interface TestResult {
  success: boolean
  capabilities: string[]
  providerVersion?: string
  errorSummary?: string
  testedAt: string
}

interface ExternalServiceForm {
  id?: number
  name: string
  serviceType: ServiceType
  baseUrl: string
  credential: string
  credentialMasked: string
  servicePath: string
  testPath: string
  requestTimeoutMs: number
  maxResponseBytes: number
  maxFileBytes: number
  maxTextCharacters: number
  allowedContentTypes: string
  status: 'ENABLED' | 'DISABLED'
}

const configurations = ref<ExternalServiceConfiguration[]>([])
const isLoading = ref(false)
const isSaving = ref(false)
const activeAction = ref('')
const pageError = ref('')
const formError = ref('')
const formOpen = ref(false)
const selectedType = ref<'ALL' | ServiceType>('ALL')
const testResults = reactive<Record<number, TestResult>>({})
const form = reactive<ExternalServiceForm>(emptyForm())

const filteredConfigurations = computed(() =>
  selectedType.value === 'ALL'
    ? configurations.value
    : configurations.value.filter(item => item.serviceType === selectedType.value))

/**
 * 创建外部服务默认表单。
 *
 * @param serviceType 服务类型
 * @return 默认表单
 */
function emptyForm(serviceType: ServiceType = 'MINERU'): ExternalServiceForm {
  return {
    name: '',
    serviceType,
    baseUrl: '',
    credential: '',
    credentialMasked: '',
    servicePath: serviceType === 'TTS' ? '/synthesize' : serviceType === 'ASR'
      ? '/recognize'
      : '/parse',
    testPath: '/health',
    requestTimeoutMs: 10000,
    maxResponseBytes: 1048576,
    maxFileBytes: 10485760,
    maxTextCharacters: 20000,
    allowedContentTypes: serviceType === 'MINERU'
      ? 'application/pdf,text/plain,text/markdown'
      : serviceType === 'ASR'
        ? 'audio/webm,audio/wav,audio/mpeg,audio/mp4,audio/ogg'
        : 'audio/mpeg,audio/wav,audio/ogg',
    status: 'DISABLED',
  }
}

/**
 * 把逗号或换行分隔文本转换为去重列表。
 *
 * @param value 输入文本
 * @return 非空字符串列表
 */
function textList(value: string): string[] {
  return [...new Set(value
    .split(/[\n,]/)
    .map(item => item.trim())
    .filter(Boolean))]
}

/**
 * 返回服务类型中文名称。
 *
 * @param serviceType 服务类型
 * @return 展示名称
 */
function serviceTypeLabel(serviceType: ServiceType): string {
  return {
    MINERU: 'MinerU',
    ASR: '语音识别',
    TTS: '语音合成',
  }[serviceType]
}

/**
 * 返回服务调用路径字段名称。
 *
 * @param serviceType 服务类型
 * @return 配置字段名
 */
function servicePathKey(serviceType: ServiceType): string {
  return {
    MINERU: 'parsePath',
    ASR: 'recognizePath',
    TTS: 'synthesizePath',
  }[serviceType]
}

/**
 * 查询全部外部服务脱敏配置。
 */
async function loadConfigurations(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    configurations.value = await apiRequest<ExternalServiceConfiguration[]>(
      '/api/admin/v1/operations/external-services',
    )
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载外部服务配置')
  } finally {
    isLoading.value = false
  }
}

/**
 * 打开新建配置表单。
 */
function openCreate(): void {
  Object.assign(form, emptyForm())
  formError.value = ''
  formOpen.value = true
}

/**
 * 打开编辑配置表单，凭证输入保持为空。
 *
 * @param configuration 当前配置
 */
function openEdit(configuration: ExternalServiceConfiguration): void {
  const config = configuration.config
  Object.assign(form, {
    ...emptyForm(configuration.serviceType),
    id: configuration.id,
    name: configuration.name,
    serviceType: configuration.serviceType,
    baseUrl: configuration.baseUrl,
    credential: '',
    credentialMasked: configuration.credentialMasked ?? '',
    servicePath: String(config[servicePathKey(configuration.serviceType)] ?? ''),
    testPath: String(config.testPath ?? '/health'),
    requestTimeoutMs: Number(config.requestTimeoutMs ?? 10000),
    maxResponseBytes: Number(config.maxResponseBytes ?? 1048576),
    maxFileBytes: Number(config.maxFileBytes ?? 10485760),
    maxTextCharacters: Number(config.maxTextCharacters ?? 20000),
    allowedContentTypes: (
      Array.isArray(config.allowedContentTypes)
        ? config.allowedContentTypes
        : Array.isArray(config.allowedResponseContentTypes)
          ? config.allowedResponseContentTypes
          : []
    ).join(','),
    status: configuration.status,
  })
  formError.value = ''
  formOpen.value = true
}

/**
 * 切换服务类型时恢复该类型的安全默认限制。
 */
function changeServiceType(): void {
  const defaults = emptyForm(form.serviceType)
  form.servicePath = defaults.servicePath
  form.allowedContentTypes = defaults.allowedContentTypes
  form.maxFileBytes = defaults.maxFileBytes
  form.maxTextCharacters = defaults.maxTextCharacters
}

/**
 * 将表单转换为后端版本化配置。
 *
 * @return 非敏感配置对象
 */
function buildConfig(): Record<string, unknown> {
  const config: Record<string, unknown> = {
    [servicePathKey(form.serviceType)]: form.servicePath.trim(),
    testPath: form.testPath.trim(),
    requestTimeoutMs: Number(form.requestTimeoutMs),
    maxResponseBytes: Number(form.maxResponseBytes),
  }
  if (form.serviceType === 'TTS') {
    config.maxTextCharacters = Number(form.maxTextCharacters)
    config.allowedResponseContentTypes = textList(form.allowedContentTypes)
  } else {
    config.maxFileBytes = Number(form.maxFileBytes)
    config.allowedContentTypes = textList(form.allowedContentTypes)
  }
  return config
}

/**
 * 保存新建或编辑的外部服务配置。
 */
async function saveConfiguration(): Promise<void> {
  if (isSaving.value) {
    return
  }
  if (!form.name.trim() || !form.baseUrl.trim() || !form.servicePath.trim()) {
    formError.value = '请填写配置名称、Base URL 和服务路径'
    return
  }
  if (!form.id && !form.credential.trim()) {
    formError.value = '新配置必须填写服务凭证'
    return
  }
  isSaving.value = true
  formError.value = ''
  try {
    const saved = await apiRequest<ExternalServiceConfiguration>(
      form.id
        ? `/api/admin/v1/operations/external-services/${form.id}`
        : '/api/admin/v1/operations/external-services',
      {
        method: form.id ? 'PUT' : 'POST',
        body: JSON.stringify({
          name: form.name.trim(),
          serviceType: form.serviceType,
          providerCode: 'GENERIC_HTTP',
          baseUrl: form.baseUrl.trim(),
          credential: form.credential.trim() || null,
          configSchemaVersion: 1,
          config: buildConfig(),
          status: form.id ? form.status : 'DISABLED',
        }),
      },
    )
    const index = configurations.value.findIndex(item => item.id === saved.id)
    if (index >= 0) {
      configurations.value.splice(index, 1, saved)
    } else {
      configurations.value.unshift(saved)
    }
    formOpen.value = false
  } catch (error) {
    formError.value = apiErrorMessage(error, '保存外部服务配置失败')
  } finally {
    isSaving.value = false
  }
}

/**
 * 执行一次脱敏连接自检。
 *
 * @param configuration 当前配置
 */
async function testConfiguration(
  configuration: ExternalServiceConfiguration,
): Promise<void> {
  activeAction.value = `test-${configuration.id}`
  pageError.value = ''
  try {
    const result = await apiRequest<TestResult>(
      `/api/admin/v1/operations/external-services/${configuration.id}/test`,
      { method: 'POST' },
    )
    testResults[configuration.id] = result
    configuration.testStatus = result.success ? 'SUCCEEDED' : 'FAILED'
    configuration.lastTestedAt = result.testedAt
    configuration.errorSummary = result.errorSummary
  } catch (error) {
    pageError.value = apiErrorMessage(error, '外部服务自检失败')
  } finally {
    activeAction.value = ''
  }
}

/**
 * 启用或在确认引用影响后停用配置。
 *
 * @param configuration 当前配置
 */
async function toggleConfiguration(
  configuration: ExternalServiceConfiguration,
): Promise<void> {
  const targetStatus = configuration.status === 'ENABLED' ? 'DISABLED' : 'ENABLED'
  activeAction.value = `status-${configuration.id}`
  pageError.value = ''
  try {
    if (targetStatus === 'DISABLED') {
      const impact = await apiRequest<UsageImpact>(
        `/api/admin/v1/operations/external-services/${configuration.id}/impact`,
      )
      const confirmed = confirm(
        `停用后会影响 ${impact.importBatchCount} 个导入批次、`
        + `${impact.documentCount} 份文档和 ${impact.attachmentCount} 个语音附件。确认停用？`,
      )
      if (!confirmed) {
        return
      }
    }
    const updated = await apiRequest<StatusUpdate>(
      `/api/admin/v1/operations/external-services/${configuration.id}/status`,
      {
        method: 'PUT',
        body: JSON.stringify({ status: targetStatus }),
      },
    )
    const index = configurations.value.findIndex(item => item.id === configuration.id)
    configurations.value.splice(index, 1, updated.configuration)
  } catch (error) {
    pageError.value = apiErrorMessage(error, '更新外部服务状态失败')
  } finally {
    activeAction.value = ''
  }
}

onMounted(loadConfigurations)
</script>

<template>
  <section class="external-services">
    <header class="external-services__header">
      <div>
        <h1>外部服务</h1>
        <p>管理 MinerU、语音识别和语音合成的通用 HTTP 配置。</p>
      </div>
      <button
        type="button"
        data-testid="create-external-service"
        @click="openCreate"
      >
        <Plus :size="15" />
        新建配置
      </button>
    </header>

    <nav class="external-services__filters" aria-label="外部服务类型">
      <button
        v-for="option in [
          ['ALL', '全部'],
          ['MINERU', 'MinerU'],
          ['ASR', '语音识别'],
          ['TTS', '语音合成'],
        ]"
        :key="option[0]"
        type="button"
        :class="{ active: selectedType === option[0] }"
        @click="selectedType = option[0] as typeof selectedType"
      >
        {{ option[1] }}
      </button>
    </nav>

    <p v-if="pageError" class="external-services__error" role="alert">
      <CircleAlert :size="14" />
      {{ pageError }}
    </p>

    <div v-if="isLoading" class="external-services__state">
      <LoaderCircle class="spin" :size="20" />
      正在加载外部服务
    </div>
    <div v-else-if="!filteredConfigurations.length" class="external-services__state">
      <FlaskConical :size="22" />
      当前没有外部服务配置
    </div>
    <div v-else class="external-services__table-wrap">
      <table>
        <thead>
          <tr>
            <th>配置</th>
            <th>地址与凭证</th>
            <th>自检</th>
            <th>状态</th>
            <th aria-label="操作" />
          </tr>
        </thead>
        <tbody>
          <tr v-for="item in filteredConfigurations" :key="item.id">
            <td>
              <strong>{{ item.name }}</strong>
              <small>{{ serviceTypeLabel(item.serviceType) }} · Schema {{ item.configSchemaVersion }}</small>
            </td>
            <td>
              <span>{{ item.baseUrl }}</span>
              <small>{{ item.credentialMasked || '未设置凭证' }}</small>
            </td>
            <td>
              <span :class="`status status--${item.testStatus.toLowerCase()}`">
                {{ item.testStatus === 'SUCCEEDED'
                  ? '通过'
                  : item.testStatus === 'FAILED' ? '失败' : '未测试' }}
              </span>
              <small v-if="testResults[item.id]?.capabilities.length">
                {{ testResults[item.id].capabilities.join('、') }}
                <template v-if="testResults[item.id].providerVersion">
                  · {{ testResults[item.id].providerVersion }}
                </template>
              </small>
              <small v-else-if="item.errorSummary">{{ item.errorSummary }}</small>
            </td>
            <td>
              <span :class="`status status--${item.status.toLowerCase()}`">
                {{ item.status === 'ENABLED' ? '已启用' : '已停用' }}
              </span>
            </td>
            <td class="external-services__actions">
              <button
                type="button"
                :data-testid="`test-external-service-${item.id}`"
                title="连接自检"
                aria-label="连接自检"
                :disabled="Boolean(activeAction)"
                @click="testConfiguration(item)"
              >
                <LoaderCircle
                  v-if="activeAction === `test-${item.id}`"
                  class="spin"
                  :size="14"
                />
                <FlaskConical v-else :size="14" />
              </button>
              <button
                type="button"
                :data-testid="`edit-external-service-${item.id}`"
                title="编辑配置"
                aria-label="编辑配置"
                :disabled="Boolean(activeAction)"
                @click="openEdit(item)"
              >
                <Pencil :size="14" />
              </button>
              <button
                type="button"
                :data-testid="`toggle-external-service-${item.id}`"
                :title="item.status === 'ENABLED' ? '停用配置' : '启用配置'"
                :aria-label="item.status === 'ENABLED' ? '停用配置' : '启用配置'"
                :disabled="Boolean(activeAction)"
                @click="toggleConfiguration(item)"
              >
                <LoaderCircle
                  v-if="activeAction === `status-${item.id}`"
                  class="spin"
                  :size="14"
                />
                <Power v-else :size="14" />
              </button>
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <div v-if="formOpen" class="external-services__overlay" @click.self="formOpen = false">
      <form
        class="external-services__form"
        data-testid="external-service-form"
        @submit.prevent="saveConfiguration"
      >
        <header>
          <div>
            <strong>{{ form.id ? '编辑外部服务' : '新建外部服务' }}</strong>
            <small>供应商适配器固定为 GENERIC_HTTP</small>
          </div>
          <button type="button" title="关闭" aria-label="关闭" @click="formOpen = false">
            <X :size="16" />
          </button>
        </header>

        <div class="external-services__fields">
          <label>
            配置名称
            <input
              v-model="form.name"
              name="externalServiceName"
              maxlength="100"
            />
          </label>
          <label>
            服务类型
            <select
              v-model="form.serviceType"
              name="externalServiceType"
              :disabled="Boolean(form.id)"
              @change="changeServiceType"
            >
              <option value="MINERU">MinerU</option>
              <option value="ASR">语音识别</option>
              <option value="TTS">语音合成</option>
            </select>
          </label>
          <label class="field-full">
            Base URL
            <input
              v-model="form.baseUrl"
              name="externalServiceBaseUrl"
              placeholder="https://service.example.com"
            />
          </label>
          <label class="field-full">
            服务凭证
            <input
              v-model="form.credential"
              name="externalServiceCredential"
              type="password"
              maxlength="8192"
              :placeholder="form.credentialMasked || '输入服务凭证'"
            />
            <small v-if="form.id">留空时保留原凭证。</small>
          </label>
          <label>
            服务路径
            <input
              v-model="form.servicePath"
              name="externalServicePath"
              placeholder="/parse"
            />
          </label>
          <label>
            自检路径
            <input v-model="form.testPath" placeholder="/health" />
          </label>
          <label>
            请求超时（毫秒）
            <input v-model.number="form.requestTimeoutMs" type="number" min="1" />
          </label>
          <label>
            最大响应（字节）
            <input v-model.number="form.maxResponseBytes" type="number" min="1" />
          </label>
          <label v-if="form.serviceType !== 'TTS'">
            最大文件（字节）
            <input v-model.number="form.maxFileBytes" type="number" min="1" />
          </label>
          <label v-else>
            最大文本字符数
            <input v-model.number="form.maxTextCharacters" type="number" min="1" />
          </label>
          <label class="field-full">
            允许的媒体类型
            <textarea v-model="form.allowedContentTypes" rows="2" />
          </label>
        </div>

        <p v-if="formError" class="external-services__error" role="alert">
          <CircleAlert :size="14" />
          {{ formError }}
        </p>
        <footer>
          <button type="button" @click="formOpen = false">取消</button>
          <button type="submit" class="primary" :disabled="isSaving">
            <LoaderCircle v-if="isSaving" class="spin" :size="14" />
            <CheckCircle2 v-else :size="14" />
            {{ isSaving ? '保存中' : '保存配置' }}
          </button>
        </footer>
      </form>
    </div>
  </section>
</template>

<style scoped>
.external-services {
  height: 100%;
  min-width: 0;
  overflow: auto;
  padding: 22px;
}

.external-services__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}

.external-services__header h1 {
  margin: 0;
  color: var(--color-ink);
  font-size: 20px;
}

.external-services__header p {
  margin: 6px 0 0;
  color: var(--color-muted);
  font-size: 10px;
}

.external-services__header button,
.external-services__form footer button {
  min-height: 34px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  padding: 0 12px;
  border-radius: 6px;
  font-size: 10px;
  font-weight: 700;
}

.external-services__header button,
.external-services__form footer .primary {
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
}

.external-services__filters {
  display: inline-flex;
  margin-top: 18px;
  padding: 3px;
  background: #edf1f6;
  border-radius: 7px;
}

.external-services__filters button {
  min-height: 30px;
  padding: 0 12px;
  color: #667085;
  background: transparent;
  border: 0;
  border-radius: 5px;
  font-size: 10px;
}

.external-services__filters button.active {
  color: #274d91;
  background: #ffffff;
  box-shadow: 0 1px 3px rgba(31, 48, 75, 0.1);
}

.external-services__table-wrap {
  margin-top: 14px;
  overflow: auto;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

table {
  width: 100%;
  border-collapse: collapse;
  table-layout: fixed;
}

th,
td {
  padding: 12px;
  text-align: left;
  border-bottom: 1px solid var(--color-line-soft);
  font-size: 10px;
  vertical-align: middle;
}

th {
  color: #778296;
  background: #f8fafc;
  font-size: 9px;
}

th:first-child {
  width: 21%;
}

th:nth-child(2) {
  width: 31%;
}

th:nth-child(3) {
  width: 21%;
}

th:nth-child(4) {
  width: 11%;
}

th:last-child {
  width: 112px;
}

td strong,
td small,
td span {
  display: block;
  overflow-wrap: anywhere;
}

td strong {
  color: var(--color-ink);
}

td small {
  margin-top: 4px;
  color: var(--color-subtle);
  line-height: 1.45;
}

.status {
  width: fit-content;
  padding: 3px 7px;
  border-radius: 999px;
  font-size: 9px;
}

.status--enabled,
.status--succeeded {
  color: #17685f;
  background: #e4f3ef;
}

.status--disabled,
.status--untested {
  color: #667085;
  background: #eef1f5;
}

.status--failed {
  color: #9b332c;
  background: #fff0ed;
}

.external-services__actions {
  display: flex;
  gap: 5px;
}

.external-services__actions button,
.external-services__form header button {
  width: 30px;
  height: 30px;
  display: grid;
  place-items: center;
  color: #596679;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 5px;
}

.external-services__state {
  min-height: 220px;
  display: grid;
  place-content: center;
  justify-items: center;
  gap: 9px;
  color: var(--color-muted);
  font-size: 10px;
}

.external-services__error {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin: 12px 0 0;
  padding: 9px 10px;
  color: #94352e;
  background: #fff3f1;
  border: 1px solid #f2d4cf;
  border-radius: 6px;
  font-size: 10px;
}

.external-services__overlay {
  position: fixed;
  inset: 0;
  display: grid;
  place-items: center;
  padding: 18px;
  background: rgba(26, 36, 52, 0.38);
  z-index: 100;
}

.external-services__form {
  width: min(680px, 100%);
  max-height: calc(100vh - 36px);
  overflow: auto;
  background: #ffffff;
  border: 1px solid #dce3ec;
  border-radius: 8px;
  box-shadow: 0 20px 48px rgba(31, 48, 75, 0.18);
}

.external-services__form header,
.external-services__form footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 14px 16px;
  border-bottom: 1px solid var(--color-line);
}

.external-services__form header strong,
.external-services__form header small {
  display: block;
}

.external-services__form header strong {
  color: var(--color-ink);
  font-size: 13px;
}

.external-services__form header small {
  margin-top: 3px;
  color: var(--color-subtle);
  font-size: 9px;
}

.external-services__form footer {
  justify-content: flex-end;
  border-top: 1px solid var(--color-line);
  border-bottom: 0;
}

.external-services__form footer button {
  color: #586578;
  background: #ffffff;
  border: 1px solid var(--color-line);
}

.external-services__fields {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  padding: 16px;
}

.external-services__fields label {
  min-width: 0;
  display: grid;
  gap: 6px;
  color: #536076;
  font-size: 10px;
  font-weight: 700;
}

.external-services__fields input,
.external-services__fields select,
.external-services__fields textarea {
  width: 100%;
  min-height: 36px;
  padding: 8px 9px;
  color: var(--color-ink);
  background: #ffffff;
  border: 1px solid #cfd8e5;
  border-radius: 5px;
  font: inherit;
  font-weight: 500;
}

.external-services__fields small {
  color: var(--color-subtle);
  font-size: 9px;
  font-weight: 500;
}

.field-full {
  grid-column: 1 / -1;
}

@media (max-width: 760px) {
  .external-services {
    padding: 16px 12px;
  }

  .external-services__header {
    align-items: center;
  }

  .external-services__header p {
    display: none;
  }

  .external-services__filters {
    width: 100%;
  }

  .external-services__filters button {
    flex: 1;
    padding: 0 5px;
  }

  .external-services__fields {
    grid-template-columns: 1fr;
  }

  .field-full {
    grid-column: 1;
  }
}
</style>
