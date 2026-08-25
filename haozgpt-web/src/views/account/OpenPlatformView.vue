<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import {
  Activity,
  BookOpen,
  CheckCircle2,
  ChevronLeft,
  ChevronRight,
  CircleAlert,
  Clipboard,
  Download,
  KeyRound,
  LoaderCircle,
  Pencil,
  Play,
  Plus,
  RefreshCw,
  RotateCcw,
  Search,
  Send,
  Trash2,
  Webhook,
  X,
} from '@lucide/vue'
import DOMPurify from 'dompurify'
import { marked } from 'marked'
import { useRoute } from 'vue-router'
import { apiErrorMessage, apiRequest } from '../../api'
import openApiMarkdown from '../../../../docs/open-api.md?raw'
import openApiClientUrl from '../../../../docs/examples/open-api-client.mjs?url'
import openApiSseUrl from '../../../../docs/examples/open-api-sse.mjs?url'
import webhookReceiverUrl from '../../../../docs/examples/webhook-receiver.mjs?url'

type OpenPlatformTab = 'keys' | 'webhooks' | 'logs' | 'docs'

interface ApiKeyView {
  id: number
  name: string
  prefix: string
  scopes: string[]
  agentIds: number[]
  knowledgeBaseIds: number[]
  rateLimitPerMinute?: number
  dailyQuota?: number
  ipAllowlist: string[]
  status: string
  expiresAt?: string
  lastUsedAt?: string
  legacy: boolean
  createdAt: string
  updatedAt?: string
  revokedAt?: string
}

interface CreatedApiKeyView extends ApiKeyView {
  apiKey: string
}

interface ApiKeyPage {
  page: number
  size: number
  total: number
  totalPages: number
  items: ApiKeyView[]
}

interface WebhookView {
  id: number
  apiKeyId: number
  name: string
  callbackUrl: string
  eventTypes: string[]
  allowedHosts: string[]
  status: string
  createdAt: string
  updatedAt?: string
}

interface CreatedWebhookView extends WebhookView {
  signingSecret: string
}

interface WebhookPage {
  page: number
  size: number
  total: number
  totalPages: number
  items: WebhookView[]
}

interface WebhookDeliveryView {
  id: number
  subscriptionId: number
  eventId: string
  eventType: string
  status: string
  attemptCount: number
  availableAt: string
  httpStatus?: number
  errorSummary?: string
  deliveredAt?: string
  createdAt: string
  updatedAt?: string
}

interface WebhookDeliveryPage {
  page: number
  size: number
  total: number
  totalPages: number
  items: WebhookDeliveryView[]
}

interface AccessLogView {
  id: number
  accessType: string
  apiKeyId?: number
  requestId: string
  traceId: string
  httpMethod?: string
  pathTemplate?: string
  responseStatus?: number
  riskLevel: string
  durationMs?: number
  errorType?: string
  errorSummary?: string
  createdAt: string
}

interface AccessLogPage {
  page: number
  size: number
  total: number
  totalPages: number
  items: AccessLogView[]
}

interface ApiKeyForm {
  id?: number
  name: string
  scopes: string[]
  agentIds: string
  knowledgeBaseIds: string
  rateLimitPerMinute: string
  dailyQuota: string
  ipAllowlist: string
  expiresAt: string
  status: string
}

interface WebhookForm {
  id?: number
  apiKeyId: string
  name: string
  callbackUrl: string
  eventTypes: string
  allowedHosts: string
  status: string
}

interface OneTimeSecret {
  title: string
  label: string
  value: string
}

const availableScopes = [
  ['KNOWLEDGE_READ', '读取知识库'],
  ['KNOWLEDGE_WRITE', '写入知识库'],
  ['KNOWLEDGE_SEARCH', '检索知识库'],
  ['KNOWLEDGE_CHAT', '知识库问答'],
  ['AGENT_CHAT', 'Agent 问答'],
  ['CONVERSATION_READ', '读取会话'],
  ['TOOL_CONFIRM', '确认工具调用'],
  ['FEEDBACK_WRITE', '写入反馈'],
  ['WEBHOOK_READ', '读取 Webhook'],
] as const

const route = useRoute()
const apiKeys = ref<ApiKeyView[]>([])
const keyPage = ref(1)
const keyTotal = ref(0)
const keyTotalPages = ref(0)
const keyKeyword = ref('')
const keyStatus = ref('')
const webhooks = ref<WebhookView[]>([])
const webhookDeliveries = ref<WebhookDeliveryView[]>([])
const accessLogs = ref<AccessLogView[]>([])
const webhookPage = ref(1)
const webhookTotalPages = ref(0)
const deliveryPage = ref(1)
const deliveryTotalPages = ref(0)
const logPage = ref(1)
const logTotalPages = ref(0)
const isLoading = ref(false)
const isSaving = ref(false)
const activeAction = ref('')
const pageError = ref('')
const formError = ref('')
const apiKeyFormOpen = ref(false)
const webhookFormOpen = ref(false)
const oneTimeSecret = ref<OneTimeSecret>()
const copiedSecret = ref(false)
const apiKeyForm = reactive<ApiKeyForm>(emptyApiKeyForm())
const webhookForm = reactive<WebhookForm>(emptyWebhookForm())
const logFilters = reactive({
  requestId: '',
  traceId: '',
  apiKeyId: '',
  pathTemplate: '',
  responseStatus: '',
})

const activeTab = computed<OpenPlatformTab>(() => {
  const value = typeof route.query.tab === 'string' ? route.query.tab : 'keys'
  return ['keys', 'webhooks', 'logs', 'docs'].includes(value)
    ? value as OpenPlatformTab
    : 'keys'
})
const renderedDocumentation = computed(() =>
  DOMPurify.sanitize(marked.parse(openApiMarkdown) as string))

/**
 * 创建空 API Key 表单。
 *
 * @return 默认表单
 */
function emptyApiKeyForm(): ApiKeyForm {
  return {
    name: '',
    scopes: [],
    agentIds: '',
    knowledgeBaseIds: '',
    rateLimitPerMinute: '',
    dailyQuota: '',
    ipAllowlist: '',
    expiresAt: '',
    status: 'ACTIVE',
  }
}

/**
 * 创建空 Webhook 表单。
 *
 * @return 默认表单
 */
function emptyWebhookForm(): WebhookForm {
  return {
    apiKeyId: '',
    name: '',
    callbackUrl: '',
    eventTypes: 'agent.run.completed',
    allowedHosts: '',
    status: 'ENABLED',
  }
}

/**
 * 覆盖 API Key 表单。
 *
 * @param value 新表单
 */
function replaceApiKeyForm(value: ApiKeyForm): void {
  Object.assign(apiKeyForm, value)
}

/**
 * 覆盖 Webhook 表单。
 *
 * @param value 新表单
 */
function replaceWebhookForm(value: WebhookForm): void {
  Object.assign(webhookForm, value)
}

/**
 * 把多行文本转换为去重列表。
 *
 * @param value 多行或逗号分隔文本
 * @return 非空列表
 */
function parseTextList(value: string): string[] {
  return [...new Set(value.split(/[\n,]/).map(item => item.trim()).filter(Boolean))]
}

/**
 * 把主键文本转换为正整数列表。
 *
 * @param value 逗号或换行分隔主键
 * @return 主键列表
 */
function parseIdList(value: string): number[] {
  return parseTextList(value)
    .map(Number)
    .filter(id => Number.isSafeInteger(id) && id > 0)
}

/**
 * 把可选数字文本转换为接口值。
 *
 * @param value 表单文本
 * @return 数字或空值
 */
function optionalNumber(value: string): number | null {
  return value.trim() ? Number(value) : null
}

/**
 * 判断值是否为 API Key 表单。
 *
 * @param source 待判断值
 * @return 是否为表单
 */
function isApiKeyForm(source: ApiKeyForm | ApiKeyView): source is ApiKeyForm {
  return typeof source.agentIds === 'string'
}

/**
 * 判断值是否为 Webhook 表单。
 *
 * @param source 待判断值
 * @return 是否为表单
 */
function isWebhookForm(source: WebhookForm | WebhookView): source is WebhookForm {
  return typeof source.apiKeyId === 'string'
}

/**
 * 查询 API Key 分页。
 */
async function loadApiKeys(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    const query = new URLSearchParams({
      page: String(keyPage.value),
      size: '20',
    })
    if (keyKeyword.value.trim()) {
      query.set('keyword', keyKeyword.value.trim())
    }
    if (keyStatus.value) {
      query.set('status', keyStatus.value)
    }
    const page = await apiRequest<ApiKeyPage>(
      `/api/admin/v1/open-platform/api-keys?${query}`,
    )
    apiKeys.value = page.items
    keyPage.value = page.page
    keyTotal.value = page.total
    keyTotalPages.value = page.totalPages
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载 API Key')
  } finally {
    isLoading.value = false
  }
}

/**
 * 查询 Webhook 订阅分页。
 */
async function loadWebhookSubscriptions(): Promise<void> {
  const subscriptions = await apiRequest<WebhookPage>(
    `/api/admin/v1/open-platform/webhooks?page=${webhookPage.value}&size=20`,
  )
  webhooks.value = subscriptions.items
  webhookPage.value = subscriptions.page
  webhookTotalPages.value = subscriptions.totalPages
}

/**
 * 查询 Webhook 投递分页。
 */
async function loadWebhookDeliveries(): Promise<void> {
  const deliveries = await apiRequest<WebhookDeliveryPage>(
    `/api/admin/v1/open-platform/webhooks/deliveries?page=${deliveryPage.value}&size=20`,
  )
  webhookDeliveries.value = deliveries.items
  deliveryPage.value = deliveries.page
  deliveryTotalPages.value = deliveries.totalPages
}

/**
 * 查询 Webhook 订阅和投递。
 */
async function loadWebhooks(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    await Promise.all([
      loadWebhookSubscriptions(),
      loadWebhookDeliveries(),
    ])
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载 Webhook')
  } finally {
    isLoading.value = false
  }
}

/**
 * 按当前条件查询开放访问日志。
 */
async function loadAccessLogs(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    const query = new URLSearchParams({
      page: String(logPage.value),
      size: '20',
    })
    Object.entries(logFilters).forEach(([name, value]) => {
      if (value.trim()) {
        query.set(name, value.trim())
      }
    })
    const page = await apiRequest<AccessLogPage>(
      `/api/admin/v1/open-platform/access-logs?${query}`,
    )
    accessLogs.value = page.items
    logPage.value = page.page
    logTotalPages.value = page.totalPages
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载调用日志')
  } finally {
    isLoading.value = false
  }
}

/**
 * 加载当前路由分区的数据。
 *
 * @param tab 当前分区
 */
async function loadTab(tab: OpenPlatformTab): Promise<void> {
  if (tab === 'keys') {
    await loadApiKeys()
  } else if (tab === 'webhooks') {
    await loadWebhooks()
  } else if (tab === 'logs') {
    await loadAccessLogs()
  }
}

/**
 * 打开 API Key 创建表单。
 */
function openApiKeyCreate(): void {
  replaceApiKeyForm(emptyApiKeyForm())
  formError.value = ''
  apiKeyFormOpen.value = true
}

/**
 * 打开 API Key 编辑表单。
 *
 * @param apiKey API Key
 */
function openApiKeyEdit(apiKey: ApiKeyView): void {
  replaceApiKeyForm({
    id: apiKey.id,
    name: apiKey.name,
    scopes: [...apiKey.scopes],
    agentIds: apiKey.agentIds.join(', '),
    knowledgeBaseIds: apiKey.knowledgeBaseIds.join(', '),
    rateLimitPerMinute: apiKey.rateLimitPerMinute
      ? String(apiKey.rateLimitPerMinute)
      : '',
    dailyQuota: apiKey.dailyQuota ? String(apiKey.dailyQuota) : '',
    ipAllowlist: apiKey.ipAllowlist.join('\n'),
    expiresAt: apiKey.expiresAt ? apiKey.expiresAt.slice(0, 16) : '',
    status: apiKey.status,
  })
  formError.value = ''
  apiKeyFormOpen.value = true
}

/**
 * 关闭 API Key 表单。
 */
function closeApiKeyForm(): void {
  apiKeyFormOpen.value = false
  formError.value = ''
}

/**
 * 构造 API Key 保存请求。
 *
 * @param source 表单或现有 Key
 * @return 接口请求体
 */
function apiKeyPayload(source: ApiKeyForm | ApiKeyView): Record<string, unknown> {
  if (isApiKeyForm(source)) {
    return {
      name: source.name.trim(),
      scopes: source.scopes,
      agentIds: parseIdList(source.agentIds),
      knowledgeBaseIds: parseIdList(source.knowledgeBaseIds),
      rateLimitPerMinute: optionalNumber(source.rateLimitPerMinute),
      dailyQuota: optionalNumber(source.dailyQuota),
      ipAllowlist: parseTextList(source.ipAllowlist),
      expiresAt: source.expiresAt
        ? new Date(source.expiresAt).toISOString()
        : null,
      status: source.status,
    }
  }
  return {
    name: source.name,
    scopes: source.scopes,
    agentIds: source.agentIds,
    knowledgeBaseIds: source.knowledgeBaseIds,
    rateLimitPerMinute: source.rateLimitPerMinute ?? null,
    dailyQuota: source.dailyQuota ?? null,
    ipAllowlist: source.ipAllowlist,
    expiresAt: source.expiresAt ?? null,
    status: source.status,
  }
}

/**
 * 创建或更新 API Key。
 */
async function saveApiKey(): Promise<void> {
  if (isSaving.value) {
    return
  }
  isSaving.value = true
  formError.value = ''
  try {
    const created = await apiRequest<ApiKeyView | CreatedApiKeyView>(
      apiKeyForm.id
        ? `/api/admin/v1/open-platform/api-keys/${apiKeyForm.id}`
        : '/api/admin/v1/open-platform/api-keys',
      {
        method: apiKeyForm.id ? 'PUT' : 'POST',
        body: JSON.stringify(apiKeyPayload(apiKeyForm)),
      },
    )
    closeApiKeyForm()
    if ('apiKey' in created) {
      showSecret('API Key 已创建', '完整 API Key', created.apiKey)
    }
    await loadApiKeys()
  } catch (error) {
    formError.value = apiErrorMessage(error, '保存 API Key 失败')
  } finally {
    isSaving.value = false
  }
}

/**
 * 启用或停用 API Key。
 *
 * @param apiKey 当前 Key
 */
async function toggleApiKey(apiKey: ApiKeyView): Promise<void> {
  const disabling = apiKey.status === 'ACTIVE'
  if (
    activeAction.value
    || (disabling && !confirm(`停用 API Key“${apiKey.name}”？新的调用将被拒绝。`))
  ) {
    return
  }
  activeAction.value = `key-${apiKey.id}`
  pageError.value = ''
  try {
    const updated = await apiRequest<ApiKeyView>(
      `/api/admin/v1/open-platform/api-keys/${apiKey.id}`,
      {
        method: 'PUT',
        body: JSON.stringify({
          ...apiKeyPayload(apiKey),
          status: disabling ? 'DISABLED' : 'ACTIVE',
        }),
      },
    )
    Object.assign(apiKey, updated)
  } catch (error) {
    pageError.value = apiErrorMessage(error, disabling ? '停用 API Key 失败' : '启用 API Key 失败')
  } finally {
    activeAction.value = ''
  }
}

/**
 * 重置 API Key 并展示一次性明文。
 *
 * @param apiKey 当前 Key
 */
async function resetApiKey(apiKey: ApiKeyView): Promise<void> {
  if (activeAction.value || !confirm(`重置 API Key“${apiKey.name}”？旧 Key 将立即失效。`)) {
    return
  }
  activeAction.value = `key-${apiKey.id}`
  pageError.value = ''
  try {
    const result = await apiRequest<CreatedApiKeyView>(
      `/api/admin/v1/open-platform/api-keys/${apiKey.id}/reset`,
      { method: 'POST' },
    )
    showSecret('API Key 已重置', '新 API Key', result.apiKey)
    await loadApiKeys()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '重置 API Key 失败')
  } finally {
    activeAction.value = ''
  }
}

/**
 * 撤销 API Key。
 *
 * @param apiKey 当前 Key
 */
async function revokeApiKey(apiKey: ApiKeyView): Promise<void> {
  if (activeAction.value || !confirm(`撤销 API Key“${apiKey.name}”？此操作不可恢复。`)) {
    return
  }
  activeAction.value = `key-${apiKey.id}`
  pageError.value = ''
  try {
    await apiRequest<void>(`/api/admin/v1/open-platform/api-keys/${apiKey.id}`, {
      method: 'DELETE',
    })
    await loadApiKeys()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '撤销 API Key 失败')
  } finally {
    activeAction.value = ''
  }
}

/**
 * 打开 Webhook 创建表单。
 */
function openWebhookCreate(): void {
  replaceWebhookForm(emptyWebhookForm())
  if (apiKeys.value.length === 1) {
    webhookForm.apiKeyId = String(apiKeys.value[0]?.id ?? '')
  }
  formError.value = ''
  webhookFormOpen.value = true
}

/**
 * 打开 Webhook 编辑表单。
 *
 * @param webhook 当前订阅
 */
function openWebhookEdit(webhook: WebhookView): void {
  replaceWebhookForm({
    id: webhook.id,
    apiKeyId: String(webhook.apiKeyId),
    name: webhook.name,
    callbackUrl: webhook.callbackUrl,
    eventTypes: webhook.eventTypes.join('\n'),
    allowedHosts: webhook.allowedHosts.join('\n'),
    status: webhook.status,
  })
  formError.value = ''
  webhookFormOpen.value = true
}

/**
 * 关闭 Webhook 表单。
 */
function closeWebhookForm(): void {
  webhookFormOpen.value = false
  formError.value = ''
}

/**
 * 构造 Webhook 请求。
 *
 * @param source Webhook 表单或详情
 * @return 接口请求体
 */
function webhookPayload(source: WebhookForm | WebhookView): Record<string, unknown> {
  if (isWebhookForm(source)) {
    return {
      apiKeyId: Number(source.apiKeyId),
      name: source.name.trim(),
      callbackUrl: source.callbackUrl.trim(),
      eventTypes: parseTextList(source.eventTypes),
      allowedHosts: parseTextList(source.allowedHosts),
      status: source.status,
    }
  }
  return {
    apiKeyId: source.apiKeyId,
    name: source.name,
    callbackUrl: source.callbackUrl,
    eventTypes: source.eventTypes,
    allowedHosts: source.allowedHosts,
    status: source.status,
  }
}

/**
 * 创建或更新 Webhook。
 */
async function saveWebhook(): Promise<void> {
  if (isSaving.value) {
    return
  }
  isSaving.value = true
  formError.value = ''
  try {
    const result = await apiRequest<WebhookView | CreatedWebhookView>(
      webhookForm.id
        ? `/api/admin/v1/open-platform/webhooks/${webhookForm.id}`
        : '/api/admin/v1/open-platform/webhooks',
      {
        method: webhookForm.id ? 'PUT' : 'POST',
        body: JSON.stringify(webhookPayload(webhookForm)),
      },
    )
    closeWebhookForm()
    if ('signingSecret' in result) {
      showSecret('Webhook 已创建', '签名密钥', result.signingSecret)
    }
    await loadWebhooks()
  } catch (error) {
    formError.value = apiErrorMessage(error, '保存 Webhook 失败')
  } finally {
    isSaving.value = false
  }
}

/**
 * 启用或停用 Webhook。
 *
 * @param webhook 当前订阅
 */
async function toggleWebhook(webhook: WebhookView): Promise<void> {
  const disabling = webhook.status === 'ENABLED'
  if (
    activeAction.value
    || (disabling && !confirm(`停用 Webhook“${webhook.name}”？新的事件将不再投递。`))
  ) {
    return
  }
  activeAction.value = `webhook-${webhook.id}`
  pageError.value = ''
  try {
    const updated = await apiRequest<WebhookView>(
      `/api/admin/v1/open-platform/webhooks/${webhook.id}`,
      {
        method: 'PUT',
        body: JSON.stringify({
          ...webhookPayload(webhook),
          status: disabling ? 'DISABLED' : 'ENABLED',
        }),
      },
    )
    Object.assign(webhook, updated)
  } catch (error) {
    pageError.value = apiErrorMessage(error, disabling ? '停用 Webhook 失败' : '启用 Webhook 失败')
  } finally {
    activeAction.value = ''
  }
}

/**
 * 删除没有投递历史的 Webhook。
 *
 * @param webhook 当前订阅
 */
async function deleteWebhook(webhook: WebhookView): Promise<void> {
  if (activeAction.value || !confirm(`删除 Webhook“${webhook.name}”？`)) {
    return
  }
  activeAction.value = `webhook-${webhook.id}`
  pageError.value = ''
  try {
    await apiRequest<void>(`/api/admin/v1/open-platform/webhooks/${webhook.id}`, {
      method: 'DELETE',
    })
    await loadWebhooks()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '删除 Webhook 失败')
  } finally {
    activeAction.value = ''
  }
}

/**
 * 发送 Webhook 测试事件。
 *
 * @param webhook 当前订阅
 */
async function testWebhook(webhook: WebhookView): Promise<void> {
  if (activeAction.value) {
    return
  }
  activeAction.value = `webhook-${webhook.id}`
  pageError.value = ''
  try {
    await apiRequest<WebhookDeliveryView>(
      `/api/admin/v1/open-platform/webhooks/${webhook.id}/test`,
      { method: 'POST' },
    )
    await loadWebhooks()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '发送 Webhook 测试失败')
  } finally {
    activeAction.value = ''
  }
}

/**
 * 重试失败的 Webhook 投递。
 *
 * @param delivery 失败投递
 */
async function retryDelivery(delivery: WebhookDeliveryView): Promise<void> {
  if (activeAction.value) {
    return
  }
  activeAction.value = `delivery-${delivery.id}`
  pageError.value = ''
  try {
    await apiRequest<WebhookDeliveryView>(
      `/api/admin/v1/open-platform/webhooks/deliveries/${delivery.id}/retry`,
      { method: 'POST' },
    )
    await loadWebhooks()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '重试 Webhook 投递失败')
  } finally {
    activeAction.value = ''
  }
}

/**
 * 展示一次性密钥。
 *
 * @param title 弹窗标题
 * @param label 密钥名称
 * @param value 密钥明文
 */
function showSecret(title: string, label: string, value: string): void {
  copiedSecret.value = false
  oneTimeSecret.value = { title, label, value }
}

/**
 * 关闭并清除一次性密钥。
 */
function closeSecret(): void {
  copiedSecret.value = false
  oneTimeSecret.value = undefined
}

/**
 * 复制一次性密钥。
 */
async function copySecret(): Promise<void> {
  if (!oneTimeSecret.value) {
    return
  }
  await navigator.clipboard.writeText(oneTimeSecret.value.value)
  copiedSecret.value = true
}

/**
 * 切换 API Key 分页。
 *
 * @param page 目标页码
 */
async function changeKeyPage(page: number): Promise<void> {
  if (page < 1 || page > keyTotalPages.value) {
    return
  }
  keyPage.value = page
  await loadApiKeys()
}

/**
 * 切换 Webhook 订阅分页。
 *
 * @param page 目标页码
 */
async function changeWebhookPage(page: number): Promise<void> {
  if (page < 1 || page > webhookTotalPages.value) {
    return
  }
  webhookPage.value = page
  isLoading.value = true
  pageError.value = ''
  try {
    await loadWebhookSubscriptions()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载 Webhook 订阅')
  } finally {
    isLoading.value = false
  }
}

/**
 * 切换 Webhook 投递分页。
 *
 * @param page 目标页码
 */
async function changeDeliveryPage(page: number): Promise<void> {
  if (page < 1 || page > deliveryTotalPages.value) {
    return
  }
  deliveryPage.value = page
  isLoading.value = true
  pageError.value = ''
  try {
    await loadWebhookDeliveries()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载 Webhook 投递')
  } finally {
    isLoading.value = false
  }
}

/**
 * 切换调用日志分页。
 *
 * @param page 目标页码
 */
async function changeLogPage(page: number): Promise<void> {
  if (page < 1 || page > logTotalPages.value) {
    return
  }
  logPage.value = page
  await loadAccessLogs()
}

/**
 * 按新条件查询调用日志。
 */
async function applyLogFilters(): Promise<void> {
  logPage.value = 1
  await loadAccessLogs()
}

/**
 * 格式化时间。
 *
 * @param value ISO 时间
 * @return 本地时间
 */
function formatDateTime(value?: string): string {
  if (!value) {
    return '-'
  }
  return new Intl.DateTimeFormat('zh-CN', {
    dateStyle: 'short',
    timeStyle: 'medium',
  }).format(new Date(value))
}

/**
 * 格式化耗时。
 *
 * @param value 毫秒数
 * @return 耗时文本
 */
function formatDuration(value?: number): string {
  if (value === undefined || value === null) {
    return '-'
  }
  return value < 1000 ? `${value} ms` : `${(value / 1000).toFixed(2)} s`
}

/**
 * 返回 API Key 状态中文名称。
 *
 * @param status Key 状态
 * @return 中文名称
 */
function keyStatusLabel(status: string): string {
  return {
    ACTIVE: '已启用',
    DISABLED: '已停用',
    REVOKED: '已撤销',
  }[status] ?? status
}

/**
 * 返回投递状态中文名称。
 *
 * @param status 投递状态
 * @return 中文名称
 */
function deliveryStatusLabel(status: string): string {
  return {
    PENDING: '待投递',
    PROCESSING: '投递中',
    SUCCEEDED: '已送达',
    FAILED: '失败',
  }[status] ?? status
}

watch(activeTab, tab => {
  void loadTab(tab)
}, { immediate: true })
</script>

<template>
  <section class="open-platform">
    <header class="open-platform__header">
      <div>
        <span>OPEN PLATFORM</span>
        <h1>开放平台</h1>
        <p>管理接入凭证、事件通知、调用日志和版本化接入资料。</p>
      </div>
      <button
        v-if="activeTab === 'keys'"
        type="button"
        data-testid="create-api-key"
        @click="openApiKeyCreate"
      >
        <Plus :size="15" />
        创建 API Key
      </button>
      <button
        v-else-if="activeTab === 'webhooks'"
        type="button"
        data-testid="create-webhook"
        @click="openWebhookCreate"
      >
        <Plus :size="15" />
        创建 Webhook
      </button>
    </header>

    <nav class="open-platform__tabs" aria-label="开放平台分区">
      <RouterLink
        :to="{ query: { tab: 'keys' } }"
        :class="{ active: activeTab === 'keys' }"
        data-testid="open-platform-tab-keys"
      >
        <KeyRound :size="15" />
        API Key
      </RouterLink>
      <RouterLink
        :to="{ query: { tab: 'webhooks' } }"
        :class="{ active: activeTab === 'webhooks' }"
        data-testid="open-platform-tab-webhooks"
      >
        <Webhook :size="15" />
        Webhook
      </RouterLink>
      <RouterLink
        :to="{ query: { tab: 'logs' } }"
        :class="{ active: activeTab === 'logs' }"
        data-testid="open-platform-tab-logs"
      >
        <Activity :size="15" />
        调用日志
      </RouterLink>
      <RouterLink
        :to="{ query: { tab: 'docs' } }"
        :class="{ active: activeTab === 'docs' }"
        data-testid="open-platform-tab-docs"
      >
        <BookOpen :size="15" />
        接入文档
      </RouterLink>
    </nav>

    <p v-if="pageError" class="open-platform__error" role="alert">
      <CircleAlert :size="15" />
      {{ pageError }}
    </p>

    <section v-if="activeTab === 'keys'" class="open-platform__section">
      <div class="open-platform__toolbar">
        <form @submit.prevent="loadApiKeys">
          <label>
            <Search :size="15" />
            <input v-model="keyKeyword" type="search" aria-label="搜索 API Key" placeholder="搜索 API Key" />
          </label>
        </form>
        <select v-model="keyStatus" aria-label="API Key 状态筛选" @change="loadApiKeys">
          <option value="">全部状态</option>
          <option value="ACTIVE">已启用</option>
          <option value="DISABLED">已停用</option>
          <option value="REVOKED">已撤销</option>
        </select>
        <span>{{ keyTotal }} 个 Key</span>
      </div>

      <div v-if="isLoading" class="open-platform__state">
        <LoaderCircle class="spin" :size="20" />
        正在加载 API Key
      </div>
      <div v-else-if="!apiKeys.length" class="open-platform__state">
        <KeyRound :size="23" />
        <strong>还没有 API Key</strong>
        <span>创建后只会展示一次完整 Key。</span>
      </div>
      <div v-else class="key-list" aria-label="API Key 列表">
        <article v-for="apiKey in apiKeys" :key="apiKey.id">
          <div class="key-list__main">
            <div>
              <h2>{{ apiKey.name }}</h2>
              <span :class="{ disabled: apiKey.status !== 'ACTIVE' }">
                {{ keyStatusLabel(apiKey.status) }}
              </span>
              <span v-if="apiKey.legacy">兼容 Key</span>
            </div>
            <code>{{ apiKey.prefix }}</code>
            <p>{{ apiKey.scopes.join(' · ') }}</p>
            <small>
              每分钟 {{ apiKey.rateLimitPerMinute ?? '不限' }}
              · 每日 {{ apiKey.dailyQuota ?? '不限' }}
              · 最近使用 {{ formatDateTime(apiKey.lastUsedAt) }}
            </small>
          </div>
          <div class="row-actions">
            <button type="button" title="编辑" :aria-label="`编辑 ${apiKey.name}`" @click="openApiKeyEdit(apiKey)">
              <Pencil :size="15" />
            </button>
            <button
              type="button"
              title="重置 Key"
              :aria-label="`重置 ${apiKey.name}`"
              :disabled="Boolean(activeAction) || apiKey.status === 'REVOKED'"
              @click="resetApiKey(apiKey)"
            >
              <RotateCcw :size="15" />
            </button>
            <button
              type="button"
              :title="apiKey.status === 'ACTIVE' ? '停用 Key' : '启用 Key'"
              :aria-label="apiKey.status === 'ACTIVE' ? `停用 ${apiKey.name}` : `启用 ${apiKey.name}`"
              :disabled="Boolean(activeAction) || apiKey.status === 'REVOKED'"
              @click="toggleApiKey(apiKey)"
            >
              <RefreshCw :size="15" />
            </button>
            <button
              type="button"
              title="撤销 Key"
              :aria-label="`撤销 ${apiKey.name}`"
              :disabled="Boolean(activeAction) || apiKey.status === 'REVOKED'"
              @click="revokeApiKey(apiKey)"
            >
              <Trash2 :size="15" />
            </button>
          </div>
        </article>
      </div>
      <footer v-if="keyTotalPages > 1" class="open-platform__pagination">
        <span>第 {{ keyPage }} / {{ keyTotalPages }} 页</span>
        <button type="button" title="上一页" aria-label="上一页" :disabled="keyPage <= 1" @click="changeKeyPage(keyPage - 1)">
          <ChevronLeft :size="15" />
        </button>
        <button type="button" title="下一页" aria-label="下一页" :disabled="keyPage >= keyTotalPages" @click="changeKeyPage(keyPage + 1)">
          <ChevronRight :size="15" />
        </button>
      </footer>
    </section>

    <section v-else-if="activeTab === 'webhooks'" class="open-platform__section">
      <div v-if="isLoading" class="open-platform__state">
        <LoaderCircle class="spin" :size="20" />
        正在加载 Webhook
      </div>
      <template v-else>
        <div class="section-title">
          <div>
            <h2>事件订阅</h2>
            <p>签名密钥仅创建时返回，目标地址会经过公网与主机白名单校验。</p>
          </div>
        </div>
        <div v-if="!webhooks.length" class="open-platform__state open-platform__state--small">
          <Webhook :size="22" />
          <strong>还没有 Webhook</strong>
        </div>
        <div v-else class="webhook-list" aria-label="Webhook 列表">
          <article v-for="item in webhooks" :key="item.id">
            <div>
              <h3>{{ item.name }}</h3>
              <code>{{ item.callbackUrl }}</code>
              <p>{{ item.eventTypes.join(' · ') }}</p>
              <small>API Key #{{ item.apiKeyId }} · {{ item.status === 'ENABLED' ? '已启用' : '已停用' }}</small>
            </div>
            <div class="row-actions">
              <button type="button" title="发送测试" :aria-label="`测试 ${item.name}`" :disabled="Boolean(activeAction)" @click="testWebhook(item)">
                <Send :size="15" />
              </button>
              <button type="button" title="编辑" :aria-label="`编辑 ${item.name}`" @click="openWebhookEdit(item)">
                <Pencil :size="15" />
              </button>
              <button type="button" title="切换启停" :aria-label="`切换 ${item.name} 启停状态`" :disabled="Boolean(activeAction)" @click="toggleWebhook(item)">
                <RefreshCw :size="15" />
              </button>
              <button type="button" title="删除" :aria-label="`删除 ${item.name}`" :disabled="Boolean(activeAction)" @click="deleteWebhook(item)">
                <Trash2 :size="15" />
              </button>
            </div>
          </article>
        </div>
        <footer
          v-if="webhookTotalPages > 1"
          class="open-platform__pagination"
        >
          <span>第 {{ webhookPage }} / {{ webhookTotalPages }} 页</span>
          <button
            type="button"
            title="上一页订阅"
            aria-label="上一页订阅"
            :disabled="webhookPage <= 1"
            @click="changeWebhookPage(webhookPage - 1)"
          >
            <ChevronLeft :size="15" />
          </button>
          <button
            type="button"
            data-testid="webhook-subscriptions-next"
            title="下一页订阅"
            aria-label="下一页订阅"
            :disabled="webhookPage >= webhookTotalPages"
            @click="changeWebhookPage(webhookPage + 1)"
          >
            <ChevronRight :size="15" />
          </button>
        </footer>

        <div class="section-title section-title--deliveries">
          <div>
            <h2>最近投递</h2>
            <p>失败记录保留尝试次数、HTTP 状态、下次可用时间和脱敏错误。</p>
          </div>
        </div>
        <div v-if="!webhookDeliveries.length" class="open-platform__state open-platform__state--small">
          <CheckCircle2 :size="22" />
          <strong>还没有投递记录</strong>
        </div>
        <div v-else class="delivery-table-wrap">
          <table>
            <thead>
              <tr>
                <th>事件</th>
                <th>状态</th>
                <th>尝试</th>
                <th>HTTP</th>
                <th>下次可用</th>
                <th>错误</th>
                <th aria-label="操作" />
              </tr>
            </thead>
            <tbody>
              <tr v-for="delivery in webhookDeliveries" :key="delivery.id">
                <td>
                  <strong>{{ delivery.eventType }}</strong>
                  <code>{{ delivery.eventId }}</code>
                </td>
                <td>{{ deliveryStatusLabel(delivery.status) }}</td>
                <td>已尝试 {{ delivery.attemptCount }} 次</td>
                <td>{{ delivery.httpStatus ? `HTTP ${delivery.httpStatus}` : '-' }}</td>
                <td>{{ formatDateTime(delivery.availableAt) }}</td>
                <td>{{ delivery.errorSummary || '-' }}</td>
                <td>
                  <button
                    v-if="delivery.status === 'FAILED'"
                    type="button"
                    title="重试投递"
                    :aria-label="`重试投递 ${delivery.id}`"
                    :disabled="Boolean(activeAction)"
                    @click="retryDelivery(delivery)"
                  >
                    <Play :size="14" />
                  </button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <footer
          v-if="deliveryTotalPages > 1"
          class="open-platform__pagination"
        >
          <span>第 {{ deliveryPage }} / {{ deliveryTotalPages }} 页</span>
          <button
            type="button"
            title="上一页投递"
            aria-label="上一页投递"
            :disabled="deliveryPage <= 1"
            @click="changeDeliveryPage(deliveryPage - 1)"
          >
            <ChevronLeft :size="15" />
          </button>
          <button
            type="button"
            data-testid="webhook-deliveries-next"
            title="下一页投递"
            aria-label="下一页投递"
            :disabled="deliveryPage >= deliveryTotalPages"
            @click="changeDeliveryPage(deliveryPage + 1)"
          >
            <ChevronRight :size="15" />
          </button>
        </footer>
      </template>
    </section>

    <section v-else-if="activeTab === 'logs'" class="open-platform__section">
      <form
        class="log-filters"
        data-testid="access-log-filter"
        @submit.prevent="applyLogFilters"
      >
        <input v-model="logFilters.requestId" name="accessLogRequestId" placeholder="Request ID" aria-label="Request ID" />
        <input v-model="logFilters.traceId" name="accessLogTraceId" placeholder="Trace ID" aria-label="Trace ID" />
        <input v-model="logFilters.pathTemplate" name="accessLogPath" placeholder="接口路径" aria-label="接口路径" />
        <input v-model="logFilters.responseStatus" name="accessLogStatus" type="number" min="100" max="599" placeholder="状态码" aria-label="响应状态码" />
        <button type="submit">
          <Search :size="15" />
          查询
        </button>
      </form>
      <div v-if="isLoading" class="open-platform__state">
        <LoaderCircle class="spin" :size="20" />
        正在加载调用日志
      </div>
      <div v-else-if="!accessLogs.length" class="open-platform__state">
        <Activity :size="23" />
        <strong>没有匹配的调用日志</strong>
      </div>
      <div v-else class="log-table-wrap">
        <table>
          <thead>
            <tr>
              <th>请求</th>
              <th>接口</th>
              <th>状态</th>
              <th>风险</th>
              <th>耗时</th>
              <th>失败原因</th>
              <th>时间</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="log in accessLogs" :key="log.id">
              <td>
                <code>{{ log.requestId }}</code>
                <small>{{ log.traceId }}</small>
              </td>
              <td>{{ log.httpMethod }} {{ log.pathTemplate }}</td>
              <td>{{ log.responseStatus ?? '-' }}</td>
              <td>
                <span class="risk" :class="`risk--${log.riskLevel.toLowerCase()}`">
                  {{ log.riskLevel }}
                </span>
              </td>
              <td>{{ formatDuration(log.durationMs) }}</td>
              <td>{{ log.errorSummary || '-' }}</td>
              <td>{{ formatDateTime(log.createdAt) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <footer v-if="logTotalPages > 1" class="open-platform__pagination">
        <span>第 {{ logPage }} / {{ logTotalPages }} 页</span>
        <button type="button" title="上一页" aria-label="上一页" :disabled="logPage <= 1" @click="changeLogPage(logPage - 1)">
          <ChevronLeft :size="15" />
        </button>
        <button type="button" title="下一页" aria-label="下一页" :disabled="logPage >= logTotalPages" @click="changeLogPage(logPage + 1)">
          <ChevronRight :size="15" />
        </button>
      </footer>
    </section>

    <section v-else class="open-platform__section open-platform__docs">
      <div class="download-list" aria-label="接入示例下载">
        <a :href="openApiClientUrl" download>
          <Download :size="15" />
          REST 客户端
        </a>
        <a :href="openApiSseUrl" download>
          <Download :size="15" />
          SSE 客户端
        </a>
        <a :href="webhookReceiverUrl" download>
          <Download :size="15" />
          Webhook 接收器
        </a>
      </div>
      <article class="markdown-body" v-html="renderedDocumentation" />
    </section>

    <div v-if="apiKeyFormOpen" class="open-platform-modal" role="dialog" aria-modal="true">
      <form data-testid="api-key-form" @submit.prevent="saveApiKey">
        <header>
          <div>
            <strong>{{ apiKeyForm.id ? '编辑 API Key' : '创建 API Key' }}</strong>
            <span>使用最小 Scope 和明确资源范围。</span>
          </div>
          <button type="button" title="关闭" aria-label="关闭" @click="closeApiKeyForm">
            <X :size="17" />
          </button>
        </header>
        <div class="modal-form-grid">
          <label class="wide">
            <span>名称</span>
            <input v-model="apiKeyForm.name" name="apiKeyName" maxlength="100" required />
          </label>
          <fieldset class="wide">
            <legend>Scope</legend>
            <label v-for="[scope, label] in availableScopes" :key="scope">
              <input
                v-model="apiKeyForm.scopes"
                :name="`apiKeyScope-${scope}`"
                type="checkbox"
                :value="scope"
              />
              <span>{{ label }}</span>
            </label>
          </fieldset>
          <label>
            <span>Agent ID</span>
            <input v-model="apiKeyForm.agentIds" name="apiKeyAgentIds" placeholder="7, 9" />
          </label>
          <label>
            <span>知识库 ID</span>
            <input v-model="apiKeyForm.knowledgeBaseIds" name="apiKeyKnowledgeIds" placeholder="21, 22" />
          </label>
          <label>
            <span>每分钟限流</span>
            <input v-model="apiKeyForm.rateLimitPerMinute" name="apiKeyRateLimit" type="number" min="1" placeholder="不限制" />
          </label>
          <label>
            <span>每日额度</span>
            <input v-model="apiKeyForm.dailyQuota" name="apiKeyDailyQuota" type="number" min="1" placeholder="不限制" />
          </label>
          <label>
            <span>过期时间</span>
            <input v-model="apiKeyForm.expiresAt" name="apiKeyExpiresAt" type="datetime-local" />
          </label>
          <label>
            <span>状态</span>
            <select v-model="apiKeyForm.status" name="apiKeyStatus">
              <option value="ACTIVE">启用</option>
              <option value="DISABLED">停用</option>
            </select>
          </label>
          <label class="wide">
            <span>IP / CIDR 白名单</span>
            <textarea v-model="apiKeyForm.ipAllowlist" name="apiKeyIpAllowlist" rows="4" placeholder="每行一项" />
          </label>
        </div>
        <p v-if="formError" class="open-platform-modal__error" role="alert">{{ formError }}</p>
        <footer>
          <button type="button" @click="closeApiKeyForm">取消</button>
          <button type="submit" class="primary" :disabled="isSaving">
            <LoaderCircle v-if="isSaving" class="spin" :size="15" />
            {{ isSaving ? '保存中' : '保存 API Key' }}
          </button>
        </footer>
      </form>
    </div>

    <div v-if="webhookFormOpen" class="open-platform-modal" role="dialog" aria-modal="true">
      <form data-testid="webhook-form" @submit.prevent="saveWebhook">
        <header>
          <div>
            <strong>{{ webhookForm.id ? '编辑 Webhook' : '创建 Webhook' }}</strong>
            <span>回调地址必须使用允许主机中的公网 HTTPS 域名。</span>
          </div>
          <button type="button" title="关闭" aria-label="关闭" @click="closeWebhookForm">
            <X :size="17" />
          </button>
        </header>
        <div class="modal-form-grid">
          <label>
            <span>API Key ID</span>
            <input v-model="webhookForm.apiKeyId" name="webhookApiKeyId" type="number" min="1" required />
          </label>
          <label>
            <span>状态</span>
            <select v-model="webhookForm.status" name="webhookStatus">
              <option value="ENABLED">启用</option>
              <option value="DISABLED">停用</option>
            </select>
          </label>
          <label class="wide">
            <span>名称</span>
            <input v-model="webhookForm.name" name="webhookName" maxlength="100" required />
          </label>
          <label class="wide">
            <span>回调地址</span>
            <input v-model="webhookForm.callbackUrl" name="webhookCallbackUrl" type="url" maxlength="2000" required />
          </label>
          <label>
            <span>事件类型</span>
            <textarea v-model="webhookForm.eventTypes" name="webhookEventTypes" rows="5" required />
          </label>
          <label>
            <span>允许主机</span>
            <textarea v-model="webhookForm.allowedHosts" name="webhookAllowedHosts" rows="5" required />
          </label>
        </div>
        <p v-if="formError" class="open-platform-modal__error" role="alert">{{ formError }}</p>
        <footer>
          <button type="button" @click="closeWebhookForm">取消</button>
          <button type="submit" class="primary" :disabled="isSaving">
            <LoaderCircle v-if="isSaving" class="spin" :size="15" />
            {{ isSaving ? '保存中' : '保存 Webhook' }}
          </button>
        </footer>
      </form>
    </div>

    <div v-if="oneTimeSecret" class="open-platform-modal" role="dialog" aria-modal="true">
      <section class="secret-dialog">
        <header>
          <div>
            <strong>{{ oneTimeSecret.title }}</strong>
            <span>关闭后将无法再次查看，请立即保存到安全位置。</span>
          </div>
          <button
            type="button"
            title="关闭并清除"
            aria-label="关闭并清除"
            data-testid="close-secret"
            @click="closeSecret"
          >
            <X :size="17" />
          </button>
        </header>
        <div>
          <span>{{ oneTimeSecret.label }}</span>
          <code>{{ oneTimeSecret.value }}</code>
          <button type="button" @click="copySecret">
            <CheckCircle2 v-if="copiedSecret" :size="15" />
            <Clipboard v-else :size="15" />
            {{ copiedSecret ? '已复制' : '复制' }}
          </button>
        </div>
      </section>
    </div>
  </section>
</template>

<style scoped>
.open-platform {
  height: 100%;
  overflow: auto;
  padding: 24px 28px 40px;
  color: var(--color-ink);
}

.open-platform__header {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 18px;
}

.open-platform__header span {
  color: #748096;
  font-size: 9px;
  font-weight: 800;
}

.open-platform__header h1 {
  margin: 5px 0 0;
  font-size: 20px;
}

.open-platform__header p {
  margin: 6px 0 0;
  color: var(--color-muted);
  font-size: 10px;
}

.open-platform__header button,
.log-filters button,
.open-platform-modal footer button,
.secret-dialog > div button {
  min-height: 34px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 0 11px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
  border-radius: 6px;
  font-size: 10px;
  font-weight: 700;
}

.open-platform__tabs {
  display: flex;
  align-items: center;
  gap: 18px;
  margin-top: 20px;
  border-bottom: 1px solid var(--color-line);
}

.open-platform__tabs a {
  min-height: 39px;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 0 2px;
  color: #697587;
  border-bottom: 2px solid transparent;
  font-size: 10px;
  font-weight: 700;
  text-decoration: none;
}

.open-platform__tabs a.active {
  color: var(--color-accent-strong);
  border-bottom-color: var(--color-accent-strong);
}

.open-platform__error,
.open-platform-modal__error {
  display: flex;
  align-items: center;
  gap: 6px;
  color: var(--color-danger);
  font-size: 10px;
}

.open-platform__section {
  padding-top: 16px;
}

.open-platform__toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  padding-bottom: 12px;
}

.open-platform__toolbar form {
  flex: 1;
}

.open-platform__toolbar label {
  min-height: 35px;
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 0 10px;
  color: #758195;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.open-platform__toolbar input {
  min-width: 0;
  flex: 1;
  border: 0;
  font-size: 10px;
}

.open-platform__toolbar select {
  min-height: 35px;
  padding: 0 9px;
  color: #5e6a7b;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
  font-size: 9px;
}

.open-platform__toolbar > span {
  color: var(--color-subtle);
  font-size: 9px;
}

.open-platform__state {
  min-height: 260px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--color-muted);
  font-size: 10px;
}

.open-platform__state--small {
  min-height: 110px;
  border: 1px dashed var(--color-line);
}

.open-platform__state strong {
  color: var(--color-ink);
  font-size: 12px;
}

.key-list,
.webhook-list {
  display: grid;
  gap: 8px;
}

.key-list article,
.webhook-list article {
  min-width: 0;
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  align-items: center;
  gap: 12px;
  padding: 13px 14px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

.key-list__main > div {
  display: flex;
  align-items: center;
  gap: 7px;
}

.key-list h2,
.webhook-list h3 {
  margin: 0;
  font-size: 12px;
}

.key-list__main span {
  padding: 2px 5px;
  color: #17685f;
  background: #e2f3ef;
  border-radius: 4px;
  font-size: 8px;
  font-weight: 750;
}

.key-list__main span.disabled {
  color: #9a4a43;
  background: #fff0ee;
}

.key-list code,
.webhook-list code,
.delivery-table-wrap code,
.log-table-wrap code {
  display: block;
  margin-top: 5px;
  color: #40516c;
  font-size: 9px;
  overflow-wrap: anywhere;
}

.key-list p,
.webhook-list p {
  margin: 5px 0 0;
  color: var(--color-muted);
  font-size: 9px;
}

.key-list small,
.webhook-list small {
  display: block;
  margin-top: 4px;
  color: var(--color-subtle);
  font-size: 8px;
}

.row-actions {
  display: flex;
  gap: 5px;
}

.row-actions button,
.open-platform__pagination button,
.delivery-table-wrap button,
.open-platform-modal header button {
  width: 31px;
  height: 31px;
  display: grid;
  place-items: center;
  padding: 0;
  color: #657286;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 5px;
}

.row-actions button:last-child {
  color: #9a4a43;
}

.row-actions button:disabled {
  opacity: 0.45;
}

.open-platform__pagination {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 7px;
  padding-top: 14px;
  color: var(--color-muted);
  font-size: 9px;
}

.section-title {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;
}

.section-title--deliveries {
  margin-top: 24px;
}

.section-title h2 {
  margin: 0;
  font-size: 13px;
}

.section-title p {
  margin: 4px 0 0;
  color: var(--color-muted);
  font-size: 9px;
}

.delivery-table-wrap,
.log-table-wrap {
  overflow: auto;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

table {
  width: 100%;
  border-collapse: collapse;
  font-size: 9px;
}

th,
td {
  padding: 10px 11px;
  border-bottom: 1px solid var(--color-line-soft);
  text-align: left;
  vertical-align: top;
  white-space: nowrap;
}

th {
  color: #697587;
  background: #fafbfd;
  font-size: 8px;
  font-weight: 800;
}

td {
  color: #4f5b6d;
}

td strong,
td small {
  display: block;
}

td small {
  margin-top: 4px;
  color: var(--color-subtle);
}

.log-filters {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr)) auto;
  gap: 8px;
  padding-bottom: 12px;
}

.log-filters input {
  min-width: 0;
  min-height: 35px;
  padding: 0 9px;
  color: var(--color-ink);
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
  font-size: 9px;
}

.risk {
  padding: 2px 5px;
  color: #17685f;
  background: #e2f3ef;
  border-radius: 4px;
  font-size: 8px;
  font-weight: 800;
}

.risk--medium {
  color: #8a5b13;
  background: #fff5dc;
}

.risk--high {
  color: #9a4a43;
  background: #fff0ee;
}

.download-list {
  display: flex;
  flex-wrap: wrap;
  gap: 7px;
  padding-bottom: 14px;
  border-bottom: 1px solid var(--color-line);
}

.download-list a {
  min-height: 33px;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 0 10px;
  color: #4f5b6d;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
  font-size: 9px;
  font-weight: 700;
  text-decoration: none;
}

.markdown-body {
  max-width: 880px;
  padding: 10px 0 40px;
  color: #39465a;
  font-size: 10px;
  line-height: 1.75;
}

.markdown-body :deep(h1) {
  font-size: 19px;
}

.markdown-body :deep(h2) {
  margin-top: 25px;
  padding-bottom: 6px;
  border-bottom: 1px solid var(--color-line);
  font-size: 14px;
}

.markdown-body :deep(h3) {
  margin-top: 18px;
  font-size: 12px;
}

.markdown-body :deep(pre) {
  overflow: auto;
  padding: 12px;
  color: #dce7f7;
  background: #253247;
  border-radius: 6px;
}

.markdown-body :deep(code) {
  font-size: 9px;
}

.markdown-body :deep(table) {
  display: block;
  overflow: auto;
}

.open-platform-modal {
  position: fixed;
  inset: 0;
  z-index: 80;
  display: grid;
  place-items: center;
  padding: 24px;
  background: rgb(31 41 55 / 32%);
}

.open-platform-modal > form,
.secret-dialog {
  width: min(680px, 100%);
  max-height: min(780px, calc(100vh - 48px));
  overflow: auto;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 8px;
  box-shadow: 0 18px 48px rgb(15 23 42 / 18%);
}

.open-platform-modal header,
.open-platform-modal footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 14px 16px;
  border-bottom: 1px solid var(--color-line);
}

.open-platform-modal header strong,
.open-platform-modal header span {
  display: block;
}

.open-platform-modal header strong {
  font-size: 13px;
}

.open-platform-modal header span {
  margin-top: 4px;
  color: var(--color-muted);
  font-size: 9px;
}

.modal-form-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  padding: 16px;
}

.modal-form-grid > label {
  min-width: 0;
  display: grid;
  gap: 6px;
  color: #4f5b6d;
  font-size: 9px;
  font-weight: 700;
}

.modal-form-grid input,
.modal-form-grid select,
.modal-form-grid textarea {
  width: 100%;
  min-height: 34px;
  padding: 8px 9px;
  color: var(--color-ink);
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 5px;
  resize: vertical;
  font-size: 10px;
}

.modal-form-grid .wide {
  grid-column: 1 / -1;
}

.modal-form-grid fieldset {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 14px;
  margin: 0;
  padding: 11px;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.modal-form-grid legend {
  padding: 0 5px;
  color: #4f5b6d;
  font-size: 9px;
  font-weight: 700;
}

.modal-form-grid fieldset label {
  display: flex;
  align-items: center;
  gap: 5px;
  color: var(--color-muted);
  font-size: 9px;
}

.modal-form-grid fieldset input {
  width: 15px;
  min-height: 15px;
}

.open-platform-modal__error {
  margin: 0;
  padding: 0 16px 12px;
}

.open-platform-modal footer {
  justify-content: flex-end;
  border-top: 1px solid var(--color-line);
  border-bottom: 0;
}

.open-platform-modal footer button {
  color: #4f5b6d;
  background: #ffffff;
  border-color: var(--color-line);
}

.open-platform-modal footer button.primary {
  color: #ffffff;
  background: var(--color-accent-strong);
  border-color: var(--color-accent-strong);
}

.secret-dialog > div {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 8px;
  padding: 16px;
}

.secret-dialog > div > span {
  grid-column: 1 / -1;
  color: var(--color-muted);
  font-size: 9px;
}

.secret-dialog code {
  min-width: 0;
  overflow: auto;
  padding: 10px;
  color: #dce7f7;
  background: #253247;
  border-radius: 6px;
  font-size: 10px;
  white-space: nowrap;
}

@media (max-width: 760px) {
  .open-platform {
    padding: 20px 14px 32px;
  }

  .open-platform__header {
    align-items: stretch;
    flex-direction: column;
  }

  .open-platform__tabs {
    gap: 0;
    justify-content: space-between;
  }

  .open-platform__tabs a {
    min-width: 0;
    justify-content: center;
    padding-inline: 5px;
    font-size: 9px;
  }

  .key-list article,
  .webhook-list article {
    grid-template-columns: 1fr;
  }

  .row-actions {
    justify-content: flex-end;
  }

  .log-filters {
    grid-template-columns: 1fr 1fr;
  }

  .log-filters button {
    grid-column: 1 / -1;
  }

  .modal-form-grid {
    grid-template-columns: 1fr;
  }

  .modal-form-grid .wide {
    grid-column: 1;
  }
}

@media (max-width: 440px) {
  .open-platform__tabs a {
    font-size: 0;
  }

  .open-platform__tabs a svg {
    width: 17px;
    height: 17px;
  }

  .log-filters {
    grid-template-columns: 1fr;
  }
}
</style>
