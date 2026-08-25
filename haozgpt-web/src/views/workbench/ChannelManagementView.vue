<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import {
  Activity,
  CheckCircle2,
  ChevronLeft,
  ChevronRight,
  CircleAlert,
  Clipboard,
  ExternalLink,
  LoaderCircle,
  Pencil,
  Plus,
  Power,
  PowerOff,
  RadioTower,
  Search,
  Trash2,
  X,
} from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../api'

type ChannelStatus = 'ENABLED' | 'DISABLED'
type SelfCheckStatus = 'UNTESTED' | 'SUCCEEDED' | 'FAILED'

interface KnowledgeBaseSummary {
  id: number
  name: string
  status: string
}

interface ChannelView {
  id: number
  channelKey: string
  name: string
  channelType: string
  agentId: number
  publicationMode: 'CURRENT' | 'PINNED'
  publicationId?: number
  publicationVersion?: number
  status: ChannelStatus
  accessPolicy: string
  welcomeMessage?: string
  fallbackMessage?: string
  rateLimitPerMinute?: number
  dailyQuota?: number
  ipAllowlist: string[]
  domainAllowlist: string[]
  configSchemaVersion: number
  config: Record<string, unknown>
  secretConfigured: boolean
  selfCheckStatus: SelfCheckStatus
  lastSelfCheckedAt?: string
  errorSummary?: string
  knowledgeBaseIds: number[]
  createdAt?: string
  updatedAt?: string
}

interface ChannelPage {
  page: number
  size: number
  total: number
  totalPages: number
  items: ChannelView[]
}

interface SelfCheckView {
  channelId: number
  status: 'SUCCEEDED' | 'FAILED'
  checkedAt: string
  errorSummary?: string
}

interface ChannelForm {
  id?: number
  name: string
  channelType: string
  publicationMode: 'CURRENT' | 'PINNED'
  publicationId: string
  enabled: boolean
  accessPolicy: string
  welcomeMessage: string
  fallbackMessage: string
  rateLimitPerMinute: string
  dailyQuota: string
  ipAllowlist: string
  domainAllowlist: string
  configSchemaVersion: number
  configJson: string
  secret: string
  secretConfigured: boolean
  knowledgeBaseIds: number[]
}

const props = defineProps<{
  agentId: number
}>()

const channels = ref<ChannelView[]>([])
const knowledgeBases = ref<KnowledgeBaseSummary[]>([])
const keyword = ref('')
const statusFilter = ref('')
const channelTypeFilter = ref('')
const currentPage = ref(1)
const pageSize = 20
const total = ref(0)
const totalPages = ref(0)
const isLoading = ref(true)
const isSaving = ref(false)
const activeActionId = ref<number>()
const pageError = ref('')
const formError = ref('')
const formOpen = ref(false)
const copiedChannelId = ref<number>()
const form = reactive<ChannelForm>(emptyForm())

const isOfficialChannel = computed(() => [
  'WE_COM',
  'DINGTALK',
  'WECHAT_OFFICIAL',
  'WECHAT_MINI_PROGRAM',
].includes(form.channelType))

/**
 * 创建空渠道表单。
 *
 * @return 默认表单
 */
function emptyForm(): ChannelForm {
  return {
    name: '',
    channelType: 'WEB',
    publicationMode: 'CURRENT',
    publicationId: '',
    enabled: true,
    accessPolicy: 'ANONYMOUS',
    welcomeMessage: '',
    fallbackMessage: '',
    rateLimitPerMinute: '',
    dailyQuota: '',
    ipAllowlist: '',
    domainAllowlist: '',
    configSchemaVersion: 1,
    configJson: '{}',
    secret: '',
    secretConfigured: false,
    knowledgeBaseIds: [],
  }
}

/**
 * 用新值覆盖当前响应式表单。
 *
 * @param value 新表单值
 */
function replaceForm(value: ChannelForm): void {
  Object.assign(form, value)
}

/**
 * 查询当前 Agent 的渠道列表。
 */
async function loadChannels(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    const query = new URLSearchParams({
      page: String(currentPage.value),
      size: String(pageSize),
      agentId: String(props.agentId),
    })
    if (keyword.value.trim()) {
      query.set('keyword', keyword.value.trim())
    }
    if (statusFilter.value) {
      query.set('status', statusFilter.value)
    }
    if (channelTypeFilter.value) {
      query.set('channelType', channelTypeFilter.value)
    }
    const page = await apiRequest<ChannelPage>(`/api/admin/v1/channels?${query}`)
    channels.value = page.items
    currentPage.value = page.page
    total.value = page.total
    totalPages.value = page.totalPages
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载渠道')
  } finally {
    isLoading.value = false
  }
}

/**
 * 查询可绑定的知识库。
 */
async function loadKnowledgeBases(): Promise<void> {
  try {
    knowledgeBases.value = await apiRequest<KnowledgeBaseSummary[]>(
      '/api/admin/v1/knowledge-bases',
    )
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载知识库')
  }
}

/**
 * 从第一页应用筛选。
 */
async function applyFilters(): Promise<void> {
  currentPage.value = 1
  await loadChannels()
}

/**
 * 打开新建渠道表单。
 */
function openCreateForm(): void {
  replaceForm(emptyForm())
  formError.value = ''
  formOpen.value = true
}

/**
 * 打开编辑渠道表单。
 *
 * @param channel 渠道详情
 */
function openEditForm(channel: ChannelView): void {
  replaceForm({
    id: channel.id,
    name: channel.name,
    channelType: channel.channelType,
    publicationMode: channel.publicationMode,
    publicationId: channel.publicationId ? String(channel.publicationId) : '',
    enabled: channel.status === 'ENABLED',
    accessPolicy: channel.accessPolicy,
    welcomeMessage: channel.welcomeMessage ?? '',
    fallbackMessage: channel.fallbackMessage ?? '',
    rateLimitPerMinute: channel.rateLimitPerMinute
      ? String(channel.rateLimitPerMinute)
      : '',
    dailyQuota: channel.dailyQuota ? String(channel.dailyQuota) : '',
    ipAllowlist: channel.ipAllowlist.join('\n'),
    domainAllowlist: channel.domainAllowlist.join('\n'),
    configSchemaVersion: channel.configSchemaVersion,
    configJson: JSON.stringify(channel.config, null, 2),
    secret: '',
    secretConfigured: channel.secretConfigured,
    knowledgeBaseIds: [...channel.knowledgeBaseIds],
  })
  formError.value = ''
  formOpen.value = true
}

/**
 * 关闭渠道表单并清除敏感字段。
 */
function closeForm(): void {
  form.secret = ''
  formOpen.value = false
  formError.value = ''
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
 * 把可选正整数文本转换为接口值。
 *
 * @param value 表单文本
 * @return 正整数或空值
 */
function optionalPositiveNumber(value: string): number | null {
  const normalized = value.trim()
  return normalized ? Number(normalized) : null
}

/**
 * 构造渠道保存请求。
 *
 * @param source 表单或现有渠道
 * @return 接口请求体
 */
function channelPayload(source: ChannelForm | ChannelView): Record<string, unknown> {
  if ('configJson' in source) {
    return {
      name: source.name.trim(),
      channelType: source.channelType,
      agentId: props.agentId,
      publicationMode: source.publicationMode,
      publicationId: source.publicationMode === 'PINNED'
        ? optionalPositiveNumber(source.publicationId)
        : null,
      enabled: source.enabled,
      accessPolicy: source.accessPolicy,
      welcomeMessage: source.welcomeMessage.trim() || null,
      fallbackMessage: source.fallbackMessage.trim() || null,
      rateLimitPerMinute: optionalPositiveNumber(source.rateLimitPerMinute),
      dailyQuota: optionalPositiveNumber(source.dailyQuota),
      ipAllowlist: parseTextList(source.ipAllowlist),
      domainAllowlist: parseTextList(source.domainAllowlist),
      configSchemaVersion: source.configSchemaVersion,
      config: JSON.parse(source.configJson) as Record<string, unknown>,
      secret: source.secret.trim() || null,
      knowledgeBaseIds: source.knowledgeBaseIds,
    }
  }
  return {
    name: source.name,
    channelType: source.channelType,
    agentId: source.agentId,
    publicationMode: source.publicationMode,
    publicationId: source.publicationId ?? null,
    enabled: source.status === 'ENABLED',
    accessPolicy: source.accessPolicy,
    welcomeMessage: source.welcomeMessage ?? null,
    fallbackMessage: source.fallbackMessage ?? null,
    rateLimitPerMinute: source.rateLimitPerMinute ?? null,
    dailyQuota: source.dailyQuota ?? null,
    ipAllowlist: source.ipAllowlist,
    domainAllowlist: source.domainAllowlist,
    configSchemaVersion: source.configSchemaVersion,
    config: source.config,
    secret: null,
    knowledgeBaseIds: source.knowledgeBaseIds,
  }
}

/**
 * 创建或更新渠道。
 */
async function saveChannel(): Promise<void> {
  if (isSaving.value) {
    return
  }
  isSaving.value = true
  formError.value = ''
  try {
    const path = form.id
      ? `/api/admin/v1/channels/${form.id}`
      : '/api/admin/v1/channels'
    await apiRequest<ChannelView>(path, {
      method: form.id ? 'PUT' : 'POST',
      body: JSON.stringify(channelPayload(form)),
    })
    closeForm()
    await loadChannels()
  } catch (error) {
    formError.value = error instanceof SyntaxError
      ? '渠道配置必须是合法 JSON 对象'
      : apiErrorMessage(error, '保存渠道失败')
  } finally {
    isSaving.value = false
  }
}

/**
 * 启用或停用渠道。
 *
 * @param channel 当前渠道
 */
async function toggleChannel(channel: ChannelView): Promise<void> {
  const disabling = channel.status === 'ENABLED'
  if (
    activeActionId.value !== undefined
    || (disabling && !confirm(`停用渠道“${channel.name}”？新的访问请求将被拒绝。`))
  ) {
    return
  }
  activeActionId.value = channel.id
  pageError.value = ''
  try {
    await apiRequest<ChannelView>(`/api/admin/v1/channels/${channel.id}`, {
      method: 'PUT',
      body: JSON.stringify({
        ...channelPayload(channel),
        enabled: !disabling,
      }),
    })
    channel.status = disabling ? 'DISABLED' : 'ENABLED'
  } catch (error) {
    pageError.value = apiErrorMessage(error, disabling ? '停用渠道失败' : '启用渠道失败')
  } finally {
    activeActionId.value = undefined
  }
}

/**
 * 执行渠道自检。
 *
 * @param channel 当前渠道
 */
async function selfCheck(channel: ChannelView): Promise<void> {
  if (activeActionId.value !== undefined) {
    return
  }
  activeActionId.value = channel.id
  pageError.value = ''
  try {
    const result = await apiRequest<SelfCheckView>(
      `/api/admin/v1/channels/${channel.id}/self-check`,
      { method: 'POST' },
    )
    channel.selfCheckStatus = result.status
    channel.lastSelfCheckedAt = result.checkedAt
    channel.errorSummary = result.errorSummary
  } catch (error) {
    pageError.value = apiErrorMessage(error, '渠道自检失败')
  } finally {
    activeActionId.value = undefined
  }
}

/**
 * 删除未被使用的渠道。
 *
 * @param channel 当前渠道
 */
async function deleteChannel(channel: ChannelView): Promise<void> {
  if (
    activeActionId.value !== undefined
    || !confirm(`删除渠道“${channel.name}”？已有会话的渠道无法删除。`)
  ) {
    return
  }
  activeActionId.value = channel.id
  pageError.value = ''
  try {
    await apiRequest<void>(`/api/admin/v1/channels/${channel.id}`, {
      method: 'DELETE',
    })
    await loadChannels()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '删除渠道失败')
  } finally {
    activeActionId.value = undefined
  }
}

/**
 * 返回渠道可访问地址。
 *
 * @param channel 当前渠道
 * @return 公开或嵌入地址
 */
function channelUrl(channel: ChannelView): string {
  const route = channel.channelType === 'EMBED' ? 'embed' : 'c'
  return `${window.location.origin}/${route}/${channel.channelKey}`
}

/**
 * 复制渠道访问地址。
 *
 * @param channel 当前渠道
 */
async function copyChannelUrl(channel: ChannelView): Promise<void> {
  await navigator.clipboard.writeText(channelUrl(channel))
  copiedChannelId.value = channel.id
  window.setTimeout(() => {
    if (copiedChannelId.value === channel.id) {
      copiedChannelId.value = undefined
    }
  }, 1500)
}

/**
 * 切换渠道分页。
 *
 * @param page 目标页码
 */
async function changePage(page: number): Promise<void> {
  if (page < 1 || page > totalPages.value || page === currentPage.value) {
    return
  }
  currentPage.value = page
  await loadChannels()
}

/**
 * 返回渠道类型中文名称。
 *
 * @param value 渠道类型
 * @return 中文名称
 */
function channelTypeLabel(value: string): string {
  return {
    WEB: '公开网页',
    H5: 'H5',
    EMBED: '嵌入组件',
    OPEN_API: '开放 API',
    WE_COM: '企业微信',
    DINGTALK: '钉钉',
    WECHAT_OFFICIAL: '微信公众号',
    WECHAT_MINI_PROGRAM: '微信小程序',
  }[value] ?? value
}

/**
 * 返回渠道知识库名称。
 *
 * @param ids 知识库主键
 * @return 展示文本
 */
function knowledgeScopeLabel(ids: number[]): string {
  if (!ids.length) {
    return '使用发布版本的全部知识库'
  }
  const names = ids.map(id =>
    knowledgeBases.value.find(item => item.id === id)?.name ?? `#${id}`)
  return names.join('、')
}

onMounted(async () => {
  await Promise.all([loadChannels(), loadKnowledgeBases()])
})

watch(() => form.channelType, channelType => {
  const official = [
    'WE_COM',
    'DINGTALK',
    'WECHAT_OFFICIAL',
    'WECHAT_MINI_PROGRAM',
  ].includes(channelType)
  if (official) {
    form.accessPolicy = 'SIGNED_CALLBACK'
  } else if (form.accessPolicy === 'SIGNED_CALLBACK') {
    form.accessPolicy = 'ANONYMOUS'
  }
})
</script>

<template>
  <section class="channel-page">
    <header class="channel-page__header">
      <div>
        <span>CHANNELS</span>
        <h1>渠道管理</h1>
        <p>配置公开页面、嵌入组件和官方消息入口。</p>
      </div>
      <button type="button" data-testid="create-channel" @click="openCreateForm">
        <Plus :size="15" />
        新建渠道
      </button>
    </header>

    <div class="channel-toolbar">
      <form @submit.prevent="applyFilters">
        <label>
          <Search :size="15" />
          <input v-model="keyword" type="search" aria-label="搜索渠道" placeholder="搜索渠道" />
        </label>
      </form>
      <select v-model="channelTypeFilter" aria-label="渠道类型筛选" @change="applyFilters">
        <option value="">全部类型</option>
        <option value="WEB">公开网页</option>
        <option value="EMBED">嵌入组件</option>
        <option value="WE_COM">企业微信</option>
        <option value="DINGTALK">钉钉</option>
        <option value="WECHAT_OFFICIAL">微信公众号</option>
        <option value="WECHAT_MINI_PROGRAM">微信小程序</option>
      </select>
      <select v-model="statusFilter" aria-label="渠道状态筛选" @change="applyFilters">
        <option value="">全部状态</option>
        <option value="ENABLED">已启用</option>
        <option value="DISABLED">已停用</option>
      </select>
      <span>{{ total }} 个渠道</span>
    </div>

    <p v-if="pageError" class="channel-page__error" role="alert">
      <CircleAlert :size="15" />
      {{ pageError }}
    </p>

    <div v-if="isLoading" class="channel-page__state" aria-live="polite">
      <LoaderCircle class="spin" :size="20" />
      正在加载渠道
    </div>

    <div v-else-if="!channels.length" class="channel-page__state">
      <RadioTower :size="24" />
      <strong>还没有渠道</strong>
      <span>创建渠道后即可开放公开咨询或官方消息入口。</span>
    </div>

    <div v-else class="channel-list" aria-label="渠道列表">
      <article v-for="channel in channels" :key="channel.id">
        <span class="channel-list__icon"><RadioTower :size="18" /></span>
        <div class="channel-list__body">
          <div>
            <h2>{{ channel.name }}</h2>
            <span>{{ channelTypeLabel(channel.channelType) }}</span>
            <span :class="{ disabled: channel.status === 'DISABLED' }">
              {{ channel.status === 'ENABLED' ? '已启用' : '已停用' }}
            </span>
            <span
              :class="{
                success: channel.selfCheckStatus === 'SUCCEEDED',
                failed: channel.selfCheckStatus === 'FAILED',
              }"
            >
              {{
                channel.selfCheckStatus === 'SUCCEEDED'
                  ? '自检通过'
                  : channel.selfCheckStatus === 'FAILED'
                    ? '自检失败'
                    : '未自检'
              }}
            </span>
          </div>
          <p>{{ knowledgeScopeLabel(channel.knowledgeBaseIds) }}</p>
          <small>
            {{ channel.publicationMode === 'CURRENT' ? '跟随当前发布' : '固定发布' }}
            <template v-if="channel.publicationVersion"> · v{{ channel.publicationVersion }}</template>
            · {{ channel.channelKey }}
          </small>
          <p v-if="channel.errorSummary" class="channel-list__error">
            {{ channel.errorSummary }}
          </p>
        </div>
        <div class="channel-list__actions">
          <a
            v-if="['WEB', 'H5', 'EMBED'].includes(channel.channelType)"
            :href="channelUrl(channel)"
            target="_blank"
            rel="noreferrer"
            title="打开渠道"
            aria-label="打开渠道"
          >
            <ExternalLink :size="15" />
          </a>
          <button
            v-if="['WEB', 'H5', 'EMBED'].includes(channel.channelType)"
            type="button"
            title="复制渠道地址"
            :aria-label="copiedChannelId === channel.id ? '已复制渠道地址' : '复制渠道地址'"
            @click="copyChannelUrl(channel)"
          >
            <CheckCircle2 v-if="copiedChannelId === channel.id" :size="15" />
            <Clipboard v-else :size="15" />
          </button>
          <button
            type="button"
            :data-testid="`self-check-channel-${channel.id}`"
            title="执行自检"
            :aria-label="`自检 ${channel.name}`"
            :disabled="activeActionId !== undefined"
            @click="selfCheck(channel)"
          >
            <LoaderCircle v-if="activeActionId === channel.id" class="spin" :size="15" />
            <Activity v-else :size="15" />
          </button>
          <button
            type="button"
            title="编辑渠道"
            :aria-label="`编辑 ${channel.name}`"
            @click="openEditForm(channel)"
          >
            <Pencil :size="15" />
          </button>
          <button
            type="button"
            :data-testid="`toggle-channel-${channel.id}`"
            :title="channel.status === 'ENABLED' ? '停用渠道' : '启用渠道'"
            :aria-label="channel.status === 'ENABLED' ? `停用 ${channel.name}` : `启用 ${channel.name}`"
            :disabled="activeActionId !== undefined"
            @click="toggleChannel(channel)"
          >
            <PowerOff v-if="channel.status === 'ENABLED'" :size="15" />
            <Power v-else :size="15" />
          </button>
          <button
            type="button"
            title="删除渠道"
            :aria-label="`删除 ${channel.name}`"
            :disabled="activeActionId !== undefined"
            @click="deleteChannel(channel)"
          >
            <Trash2 :size="15" />
          </button>
        </div>
      </article>
    </div>

    <footer v-if="totalPages > 1" class="channel-pagination">
      <span>第 {{ currentPage }} / {{ totalPages }} 页</span>
      <button
        type="button"
        title="上一页"
        aria-label="上一页"
        :disabled="currentPage <= 1"
        @click="changePage(currentPage - 1)"
      >
        <ChevronLeft :size="15" />
      </button>
      <button
        type="button"
        title="下一页"
        aria-label="下一页"
        :disabled="currentPage >= totalPages"
        @click="changePage(currentPage + 1)"
      >
        <ChevronRight :size="15" />
      </button>
    </footer>

    <div v-if="formOpen" class="channel-modal" role="dialog" aria-modal="true">
      <form data-testid="channel-form" @submit.prevent="saveChannel">
        <header>
          <div>
            <strong>{{ form.id ? '编辑渠道' : '新建渠道' }}</strong>
            <span>密钥只会加密保存，不会在列表中返回。</span>
          </div>
          <button type="button" title="关闭" aria-label="关闭" @click="closeForm">
            <X :size="17" />
          </button>
        </header>

        <div class="channel-form-grid">
          <label>
            <span>渠道名称</span>
            <input v-model="form.name" name="channelName" maxlength="100" required />
          </label>
          <label>
            <span>渠道类型</span>
            <select v-model="form.channelType" name="channelType">
              <option value="WEB">公开网页</option>
              <option value="H5">H5</option>
              <option value="EMBED">嵌入组件</option>
              <option value="OPEN_API">开放 API</option>
              <option value="WE_COM">企业微信</option>
              <option value="DINGTALK">钉钉</option>
              <option value="WECHAT_OFFICIAL">微信公众号</option>
              <option value="WECHAT_MINI_PROGRAM">微信小程序</option>
            </select>
          </label>
          <label>
            <span>发布版本</span>
            <select v-model="form.publicationMode" name="channelPublicationMode">
              <option value="CURRENT">跟随当前发布</option>
              <option value="PINNED">固定发布版本</option>
            </select>
          </label>
          <label v-if="form.publicationMode === 'PINNED'">
            <span>发布记录 ID</span>
            <input
              v-model="form.publicationId"
              name="channelPublicationId"
              type="number"
              min="1"
              required
            />
          </label>
          <label>
            <span>访问策略</span>
            <select
              v-model="form.accessPolicy"
              name="channelAccessPolicy"
              :disabled="isOfficialChannel"
            >
              <option value="ANONYMOUS">匿名访问</option>
              <option value="LIGHT_IDENTITY">轻量身份</option>
              <option value="API_KEY">API Key</option>
              <option value="SIGNED_CALLBACK">签名回调</option>
            </select>
          </label>
          <label>
            <span>每分钟限流</span>
            <input
              v-model="form.rateLimitPerMinute"
              name="channelRateLimit"
              type="number"
              min="1"
              placeholder="不限制"
            />
          </label>
          <label>
            <span>每日额度</span>
            <input
              v-model="form.dailyQuota"
              name="channelDailyQuota"
              type="number"
              min="1"
              placeholder="不限制"
            />
          </label>
          <label class="channel-form-grid__toggle">
            <input v-model="form.enabled" name="channelEnabled" type="checkbox" />
            <span>创建后立即启用</span>
          </label>
          <label class="channel-form-grid__wide">
            <span>欢迎语</span>
            <textarea v-model="form.welcomeMessage" name="channelWelcomeMessage" rows="2" />
          </label>
          <label class="channel-form-grid__wide">
            <span>兜底话术</span>
            <textarea v-model="form.fallbackMessage" name="channelFallbackMessage" rows="2" />
          </label>
          <label>
            <span>IP / CIDR 白名单</span>
            <textarea
              v-model="form.ipAllowlist"
              name="channelIpAllowlist"
              rows="4"
              placeholder="每行一项"
            />
          </label>
          <label>
            <span>域名白名单</span>
            <textarea
              v-model="form.domainAllowlist"
              name="channelDomainAllowlist"
              rows="4"
              :required="form.channelType === 'EMBED'"
              placeholder="每行一项"
            />
          </label>
          <fieldset class="channel-form-grid__wide">
            <legend>知识库范围</legend>
            <label v-for="knowledgeBase in knowledgeBases" :key="knowledgeBase.id">
              <input
                v-model="form.knowledgeBaseIds"
                :name="`channelKnowledge-${knowledgeBase.id}`"
                type="checkbox"
                :value="knowledgeBase.id"
              />
              <span>{{ knowledgeBase.name }}</span>
            </label>
            <small v-if="!knowledgeBases.length">当前没有可选知识库。</small>
          </fieldset>
          <label class="channel-form-grid__wide">
            <span>协议配置 JSON</span>
            <textarea
              v-model="form.configJson"
              name="channelConfigJson"
              rows="6"
              spellcheck="false"
              required
            />
          </label>
          <label class="channel-form-grid__wide">
            <span>{{ form.secretConfigured ? '替换渠道密钥' : '渠道密钥' }}</span>
            <input
              v-model="form.secret"
              name="channelSecret"
              type="password"
              autocomplete="new-password"
              :placeholder="form.id ? '留空则保留原密钥' : '官方回调或 API Key 策略按需填写'"
            />
          </label>
        </div>

        <p v-if="formError" class="channel-modal__error" role="alert">
          {{ formError }}
        </p>
        <footer>
          <button type="button" @click="closeForm">取消</button>
          <button type="submit" class="primary" :disabled="isSaving">
            <LoaderCircle v-if="isSaving" class="spin" :size="15" />
            {{ isSaving ? '保存中' : '保存渠道' }}
          </button>
        </footer>
      </form>
    </div>
  </section>
</template>

<style scoped>
.channel-page {
  height: 100%;
  overflow: auto;
  padding: 24px 28px 40px;
  color: var(--color-ink);
}

.channel-page__header {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 18px;
  padding-bottom: 18px;
  border-bottom: 1px solid var(--color-line);
}

.channel-page__header span {
  color: #748096;
  font-size: 9px;
  font-weight: 800;
}

.channel-page__header h1 {
  margin: 5px 0 0;
  font-size: 20px;
}

.channel-page__header p {
  margin: 6px 0 0;
  color: var(--color-muted);
  font-size: 10px;
}

.channel-page__header button,
.channel-modal footer button {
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

.channel-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 16px 0 12px;
}

.channel-toolbar form {
  flex: 1;
}

.channel-toolbar label {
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

.channel-toolbar input {
  min-width: 0;
  flex: 1;
  border: 0;
  font-size: 10px;
}

.channel-toolbar select {
  min-height: 35px;
  padding: 0 9px;
  color: #5e6a7b;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
  font-size: 9px;
}

.channel-toolbar > span {
  color: var(--color-subtle);
  font-size: 9px;
}

.channel-page__error,
.channel-modal__error {
  display: flex;
  align-items: center;
  gap: 6px;
  color: var(--color-danger);
  font-size: 10px;
}

.channel-page__state {
  min-height: 280px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--color-muted);
  font-size: 10px;
}

.channel-page__state strong {
  color: var(--color-ink);
  font-size: 13px;
}

.channel-list {
  display: grid;
  gap: 8px;
}

.channel-list article {
  min-width: 0;
  display: grid;
  grid-template-columns: 40px minmax(0, 1fr) auto;
  align-items: center;
  gap: 12px;
  padding: 13px 14px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

.channel-list__icon {
  width: 40px;
  height: 40px;
  display: grid;
  place-items: center;
  color: #17685f;
  background: #e3f4f0;
  border: 1px solid #c9e8e1;
  border-radius: 6px;
}

.channel-list__body > div {
  display: flex;
  align-items: center;
  gap: 7px;
}

.channel-list h2 {
  margin: 0;
  font-size: 12px;
}

.channel-list__body span {
  padding: 2px 5px;
  color: #4f6380;
  background: #edf2f8;
  border-radius: 4px;
  font-size: 8px;
  font-weight: 750;
}

.channel-list__body span.success {
  color: #17685f;
  background: #e2f3ef;
}

.channel-list__body span.disabled,
.channel-list__body span.failed {
  color: #9a4a43;
  background: #fff0ee;
}

.channel-list p {
  margin: 5px 0 0;
  color: var(--color-muted);
  font-size: 9px;
}

.channel-list small {
  display: block;
  margin-top: 4px;
  color: var(--color-subtle);
  font-size: 8px;
}

.channel-list p.channel-list__error {
  color: var(--color-danger);
}

.channel-list__actions {
  display: flex;
  gap: 5px;
}

.channel-list__actions a,
.channel-list__actions button,
.channel-pagination button,
.channel-modal header button {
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

.channel-list__actions button:last-child {
  color: #9a4a43;
}

.channel-list__actions button:disabled {
  opacity: 0.45;
}

.channel-pagination {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 7px;
  padding-top: 14px;
  color: var(--color-muted);
  font-size: 9px;
}

.channel-modal {
  position: fixed;
  inset: 0;
  z-index: 80;
  display: grid;
  place-items: center;
  padding: 24px;
  background: rgb(31 41 55 / 32%);
}

.channel-modal > form {
  width: min(760px, 100%);
  max-height: min(820px, calc(100vh - 48px));
  overflow: auto;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 8px;
  box-shadow: 0 18px 48px rgb(15 23 42 / 18%);
}

.channel-modal header,
.channel-modal footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 14px 16px;
  border-bottom: 1px solid var(--color-line);
}

.channel-modal header strong,
.channel-modal header span {
  display: block;
}

.channel-modal header strong {
  font-size: 13px;
}

.channel-modal header span {
  margin-top: 4px;
  color: var(--color-muted);
  font-size: 9px;
}

.channel-modal header button {
  flex: 0 0 auto;
}

.channel-form-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  padding: 16px;
}

.channel-form-grid > label {
  min-width: 0;
  display: grid;
  gap: 6px;
  color: #4f5b6d;
  font-size: 9px;
  font-weight: 700;
}

.channel-form-grid input,
.channel-form-grid select,
.channel-form-grid textarea {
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

.channel-form-grid__wide {
  grid-column: 1 / -1;
}

.channel-form-grid label.channel-form-grid__toggle {
  display: flex;
  align-items: center;
  align-self: end;
  gap: 7px;
  min-height: 34px;
}

.channel-form-grid__toggle input,
.channel-form-grid fieldset input {
  width: 15px;
  min-height: 15px;
}

.channel-form-grid fieldset {
  display: flex;
  flex-wrap: wrap;
  gap: 9px 14px;
  margin: 0;
  padding: 11px;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.channel-form-grid legend {
  padding: 0 5px;
  color: #4f5b6d;
  font-size: 9px;
  font-weight: 700;
}

.channel-form-grid fieldset label {
  display: flex;
  align-items: center;
  gap: 5px;
  color: var(--color-muted);
  font-size: 9px;
}

.channel-modal__error {
  margin: 0;
  padding: 0 16px 12px;
}

.channel-modal footer {
  justify-content: flex-end;
  border-top: 1px solid var(--color-line);
  border-bottom: 0;
}

.channel-modal footer button {
  color: #4f5b6d;
  background: #ffffff;
  border-color: var(--color-line);
}

.channel-modal footer button.primary {
  color: #ffffff;
  background: var(--color-accent-strong);
  border-color: var(--color-accent-strong);
}

@media (max-width: 760px) {
  .channel-page {
    padding: 20px 14px 32px;
  }

  .channel-page__header,
  .channel-toolbar {
    align-items: stretch;
    flex-direction: column;
  }

  .channel-list article {
    grid-template-columns: 38px minmax(0, 1fr);
  }

  .channel-list__actions {
    grid-column: 1 / -1;
    flex-wrap: wrap;
    justify-content: flex-end;
  }

  .channel-form-grid {
    grid-template-columns: 1fr;
  }

  .channel-form-grid__wide {
    grid-column: 1;
  }
}
</style>
