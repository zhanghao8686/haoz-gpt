<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  Archive,
  Check,
  ChevronLeft,
  ChevronRight,
  CircleAlert,
  List,
  LoaderCircle,
  Play,
  Plus,
  Power,
  PowerOff,
  RefreshCw,
  RotateCcw,
  X,
} from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../../api'

type ArchiveTab = 'policies' | 'batches'

interface PageResponse<T> {
  page: number
  size: number
  total: number
  totalPages: number
  items: T[]
}

interface ArchivePolicy {
  id: number
  name: string
  resourceType: string
  retentionDays: number
  executionMode: 'MANUAL' | 'SCHEDULED'
  scheduleCron?: string | null
  selectionConfig: { limit?: number }
  storageType: string
  archiveBucket: string
  archivePrefix: string
  enabled: boolean
  createdAt: string
  updatedAt: string
}

interface ArchiveBatch {
  id: number
  policyId: number
  policyName?: string | null
  resourceType?: string | null
  status:
    | 'PREVIEWED'
    | 'APPROVED'
    | 'EXPORTING'
    | 'VERIFIED'
    | 'PURGING'
    | 'SUCCEEDED'
    | 'FAILED'
  rangeStart?: string | null
  rangeEnd?: string | null
  itemCount: number
  estimatedBytes?: number | null
  manifestBucket?: string | null
  manifestObjectKey?: string | null
  operationTaskId?: number | null
  verifiedAt?: string | null
  completedAt?: string | null
  errorSummary?: string | null
  createdAt: string
}

interface ArchiveItem {
  id: number
  batchId: number
  resourceType: string
  resourceId: string
  restoreOrder: number
  archiveObjectKey: string
  payloadSize: number
  restoreStatus:
    | 'NOT_REQUESTED'
    | 'PENDING'
    | 'RUNNING'
    | 'SUCCEEDED'
    | 'FAILED'
  restoredAt?: string | null
  restoreErrorSummary?: string | null
  createdAt: string
}

const activeTab = ref<ArchiveTab>('policies')
const resourceTypes = ref<string[]>([])
const policies = ref<PageResponse<ArchivePolicy>>()
const batches = ref<PageResponse<ArchiveBatch>>()
const items = ref<PageResponse<ArchiveItem>>()
const policyPage = ref(1)
const batchPage = ref(1)
const itemPage = ref(1)
const selectedBatch = ref<ArchiveBatch>()
const selectedResourceIds = ref<string[]>([])
const isLoading = ref(false)
const isSubmitting = ref(false)
const pageError = ref('')
const policyDialogOpen = ref(false)

const policyName = ref('')
const resourceType = ref('')
const retentionDays = ref(30)
const executionMode = ref<'MANUAL' | 'SCHEDULED'>('MANUAL')
const scheduleCron = ref('')
const archiveBucket = ref('')
const archivePrefix = ref('')
const archiveLimit = ref(1000)
const policyEnabled = ref(true)

const currentTotal = computed(() => activeTab.value === 'policies'
  ? policies.value?.total ?? 0
  : batches.value?.total ?? 0)

/**
 * 首次并行加载资源类型、策略和批次。
 */
async function loadInitial(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    const [types, policyPageData, batchPageData] = await Promise.all([
      apiRequest<string[]>('/api/admin/v1/operations/archive-resource-types'),
      requestPolicies(),
      requestBatches(),
    ])
    resourceTypes.value = types
    policies.value = policyPageData
    batches.value = batchPageData
    resourceType.value ||= types[0] ?? ''
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载归档治理数据')
  } finally {
    isLoading.value = false
  }
}

/**
 * 查询归档策略分页。
 *
 * @return 策略分页
 */
function requestPolicies(): Promise<PageResponse<ArchivePolicy>> {
  return apiRequest(
    `/api/admin/v1/operations/archive-policies?page=${policyPage.value}&size=20`,
  )
}

/**
 * 查询归档批次分页。
 *
 * @return 批次分页
 */
function requestBatches(): Promise<PageResponse<ArchiveBatch>> {
  return apiRequest(
    `/api/admin/v1/operations/archive-batches?page=${batchPage.value}&size=20`,
  )
}

/**
 * 查询当前批次的冷存储清单分页。
 *
 * @param batchId 归档批次主键
 * @return 清单分页
 */
function requestItems(batchId: number): Promise<PageResponse<ArchiveItem>> {
  return apiRequest(
    `/api/admin/v1/operations/archive-batches/${batchId}/items`
    + `?page=${itemPage.value}&size=100`,
  )
}

/**
 * 刷新当前视图。
 */
async function refreshActiveTab(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    if (activeTab.value === 'policies') {
      policies.value = await requestPolicies()
    } else {
      batches.value = await requestBatches()
    }
  } catch (error) {
    pageError.value = apiErrorMessage(error, '刷新归档治理数据失败')
  } finally {
    isLoading.value = false
  }
}

/**
 * 切换策略或批次视图。
 *
 * @param tab 目标视图
 */
async function switchTab(tab: ArchiveTab): Promise<void> {
  activeTab.value = tab
  await refreshActiveTab()
}

/**
 * 切换归档策略分页。
 *
 * @param page 目标页码
 */
async function changePolicyPage(page: number): Promise<void> {
  if (page < 1 || page > (policies.value?.totalPages ?? 0)) {
    return
  }
  policyPage.value = page
  await refreshActiveTab()
}

/**
 * 切换归档批次分页。
 *
 * @param page 目标页码
 */
async function changeBatchPage(page: number): Promise<void> {
  if (page < 1 || page > (batches.value?.totalPages ?? 0)) {
    return
  }
  batchPage.value = page
  await refreshActiveTab()
}

/**
 * 打开新建策略对话框并重置表单。
 */
function openPolicyDialog(): void {
  policyName.value = ''
  resourceType.value = resourceTypes.value[0] ?? ''
  retentionDays.value = 30
  executionMode.value = 'MANUAL'
  scheduleCron.value = ''
  archiveBucket.value = ''
  archivePrefix.value = ''
  archiveLimit.value = 1000
  policyEnabled.value = true
  policyDialogOpen.value = true
}

/**
 * 创建归档策略。
 */
async function createPolicy(): Promise<void> {
  isSubmitting.value = true
  pageError.value = ''
  try {
    await apiRequest('/api/admin/v1/operations/archive-policies', {
      method: 'POST',
      body: JSON.stringify({
        name: policyName.value.trim(),
        resourceType: resourceType.value,
        retentionDays: retentionDays.value,
        executionMode: executionMode.value,
        scheduleCron: executionMode.value === 'SCHEDULED'
          ? scheduleCron.value.trim()
          : null,
        selectionConfig: { limit: archiveLimit.value },
        storageType: 'MINIO',
        archiveBucket: archiveBucket.value.trim(),
        archivePrefix: archivePrefix.value.trim(),
        enabled: policyEnabled.value,
      }),
    })
    policyDialogOpen.value = false
    policyPage.value = 1
    policies.value = await requestPolicies()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '创建归档策略失败')
  } finally {
    isSubmitting.value = false
  }
}

/**
 * 更新归档策略启停状态。
 *
 * @param policy 归档策略
 */
async function togglePolicy(policy: ArchivePolicy): Promise<void> {
  const enabled = !policy.enabled
  if (!enabled && !window.confirm(`停用归档策略“${policy.name}”？`)) {
    return
  }
  isSubmitting.value = true
  pageError.value = ''
  try {
    const updated = await apiRequest<ArchivePolicy>(
      `/api/admin/v1/operations/archive-policies/${policy.id}/enabled`,
      {
        method: 'PUT',
        body: JSON.stringify({ enabled }),
      },
    )
    Object.assign(policy, updated)
  } catch (error) {
    pageError.value = apiErrorMessage(
      error,
      enabled ? '启用归档策略失败' : '停用归档策略失败',
    )
  } finally {
    isSubmitting.value = false
  }
}

/**
 * 为策略创建归档预览批次。
 *
 * @param policy 策略
 */
async function previewPolicy(policy: ArchivePolicy): Promise<void> {
  isSubmitting.value = true
  pageError.value = ''
  try {
    await apiRequest(
      `/api/admin/v1/operations/archive-policies/${policy.id}/preview`,
      { method: 'POST' },
    )
    batchPage.value = 1
    batches.value = await requestBatches()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '创建归档预览失败')
  } finally {
    isSubmitting.value = false
  }
}

/**
 * 批准并启动归档批次。
 *
 * @param batch 预览批次
 */
async function executeBatch(batch: ArchiveBatch): Promise<void> {
  if (!window.confirm('归档校验成功后将清理对应热数据，确认继续？')) {
    return
  }
  isSubmitting.value = true
  pageError.value = ''
  try {
    await apiRequest(
      `/api/admin/v1/operations/archive-batches/${batch.id}/execute`,
      { method: 'POST' },
    )
    batches.value = await requestBatches()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '启动归档任务失败')
  } finally {
    isSubmitting.value = false
  }
}

/**
 * 查询批次冷存储清单。
 *
 * @param batch 已归档批次
 */
async function inspectBatch(batch: ArchiveBatch): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  selectedBatch.value = batch
  selectedResourceIds.value = []
  itemPage.value = 1
  try {
    items.value = await requestItems(batch.id)
  } catch (error) {
    pageError.value = apiErrorMessage(error, '加载归档清单失败')
  } finally {
    isLoading.value = false
  }
}

/**
 * 切换归档清单分页。
 *
 * @param page 目标页码
 */
async function changeItemPage(page: number): Promise<void> {
  const batch = selectedBatch.value
  if (!batch || page < 1 || page > (items.value?.totalPages ?? 0)) {
    return
  }
  itemPage.value = page
  selectedResourceIds.value = []
  isLoading.value = true
  pageError.value = ''
  try {
    items.value = await requestItems(batch.id)
  } catch (error) {
    pageError.value = apiErrorMessage(error, '加载归档清单失败')
  } finally {
    isLoading.value = false
  }
}

/**
 * 判断批次是否具备查看清单和恢复的条件。
 *
 * @param batch 归档批次
 * @return 是否允许查看清单
 */
function canInspectBatch(batch: ArchiveBatch): boolean {
  return batch.status === 'SUCCEEDED'
    || (batch.status === 'FAILED'
      && Boolean(batch.verifiedAt)
      && Boolean(batch.manifestObjectKey))
}

/**
 * 创建选择性或整批恢复任务。
 *
 * @param all 是否恢复整批
 */
async function restoreBatch(all: boolean): Promise<void> {
  const batch = selectedBatch.value
  const resourceIds = all ? [] : selectedResourceIds.value
  if (!batch || (!all && resourceIds.length === 0)) {
    return
  }
  const scope = all ? '整批' : `${resourceIds.length} 条所选资源`
  if (!window.confirm(`恢复${scope}，遇到主键内容冲突时将停止，确认继续？`)) {
    return
  }
  isSubmitting.value = true
  pageError.value = ''
  try {
    await apiRequest(
      `/api/admin/v1/operations/archive-batches/${batch.id}/restore`,
      {
        method: 'POST',
        body: JSON.stringify({
          resourceIds: all ? null : resourceIds,
        }),
      },
    )
    batches.value = await requestBatches()
    await inspectBatch(batch)
  } catch (error) {
    pageError.value = apiErrorMessage(error, '创建恢复任务失败')
  } finally {
    isSubmitting.value = false
  }
}

/**
 * 返回归档资源类型中文名称。
 *
 * @param value 资源类型
 * @return 中文名称
 */
function resourceTypeLabel(value: string): string {
  return {
    AGENT_RUN: 'Agent 运行',
    AGENT_MESSAGE: '对话消息',
    AGENT_TOOL_CALL: '工具调用',
    OPEN_API_ACCESS_LOG: '开放访问日志',
    WEBHOOK_DELIVERY: 'Webhook 投递',
    KNOWLEDGE_JOB: '知识处理任务',
  }[value] ?? value
}

/**
 * 返回批次状态中文名称。
 *
 * @param value 批次状态
 * @return 中文名称
 */
function batchStatusLabel(value: ArchiveBatch['status']): string {
  return {
    PREVIEWED: '已预览',
    APPROVED: '已批准',
    EXPORTING: '导出中',
    VERIFIED: '已校验',
    PURGING: '清理热数据',
    SUCCEEDED: '已完成',
    FAILED: '失败',
  }[value]
}

/**
 * 返回恢复状态中文名称。
 *
 * @param value 恢复状态
 * @return 中文名称
 */
function restoreStatusLabel(value: ArchiveItem['restoreStatus']): string {
  return {
    NOT_REQUESTED: '未恢复',
    PENDING: '待恢复',
    RUNNING: '恢复中',
    SUCCEEDED: '已恢复',
    FAILED: '恢复失败',
  }[value]
}

/**
 * 格式化字节容量。
 *
 * @param bytes 字节数
 * @return 紧凑容量
 */
function bytesLabel(bytes?: number | null): string {
  if (bytes == null) {
    return '-'
  }
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  let value = bytes
  let unitIndex = 0
  while (value >= 1024 && unitIndex < units.length - 1) {
    value /= 1024
    unitIndex += 1
  }
  return `${new Intl.NumberFormat('zh-CN', {
    maximumFractionDigits: 1,
  }).format(value)} ${units[unitIndex]}`
}

/**
 * 格式化时间。
 *
 * @param value ISO 时间
 * @return 本地时间
 */
function timeLabel(value?: string | null): string {
  if (!value) {
    return '-'
  }
  return new Intl.DateTimeFormat('zh-CN', {
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    hour12: false,
  }).format(new Date(value))
}

onMounted(loadInitial)
</script>

<template>
  <section class="archive-operations">
    <header class="archive-operations__header">
      <div>
        <p>平台运维</p>
        <h1>归档与恢复</h1>
      </div>
      <div class="archive-operations__header-actions">
        <button
          v-if="activeTab === 'policies'"
          type="button"
          class="primary-button"
          data-testid="create-archive-policy"
          @click="openPolicyDialog"
        >
          <Plus :size="15" />
          新建策略
        </button>
        <button
          type="button"
          class="icon-button"
          :disabled="isLoading"
          title="刷新当前视图"
          aria-label="刷新当前视图"
          @click="refreshActiveTab"
        >
          <LoaderCircle v-if="isLoading" class="spin" :size="17" />
          <RefreshCw v-else :size="17" />
        </button>
      </div>
    </header>

    <nav class="archive-operations__tabs" aria-label="归档治理视图">
      <button
        type="button"
        data-testid="archive-tab-policies"
        :class="{ active: activeTab === 'policies' }"
        @click="switchTab('policies')"
      >
        <Archive :size="15" />
        策略
      </button>
      <button
        type="button"
        data-testid="archive-tab-batches"
        :class="{ active: activeTab === 'batches' }"
        @click="switchTab('batches')"
      >
        <List :size="15" />
        批次
      </button>
      <span>共 {{ currentTotal }} 条</span>
    </nav>

    <p v-if="pageError" class="archive-operations__error" role="alert">
      <CircleAlert :size="16" />
      {{ pageError }}
    </p>

    <div v-if="isLoading && !currentTotal" class="archive-operations__loading">
      <LoaderCircle class="spin" :size="20" />
      正在加载
    </div>

    <div
      v-else-if="activeTab === 'policies'
        && policies
        && (policies.items.length || policies.totalPages > 1)"
      class="archive-operations__table-wrap"
    >
      <table>
        <thead>
          <tr>
            <th>策略 / 资源</th>
            <th>保留与批量</th>
            <th>执行方式</th>
            <th>冷存储位置</th>
            <th>状态</th>
            <th aria-label="操作" />
          </tr>
        </thead>
        <tbody>
          <tr v-for="policy in policies.items" :key="policy.id">
            <td>
              <strong>{{ policy.name }}</strong>
              <small>{{ resourceTypeLabel(policy.resourceType) }}</small>
            </td>
            <td>
              <strong>{{ policy.retentionDays }} 天</strong>
              <small>每批 {{ policy.selectionConfig.limit || 1000 }} 条</small>
            </td>
            <td>
              <strong>
                {{ policy.executionMode === 'MANUAL' ? '手工' : '定时' }}
              </strong>
              <small>{{ policy.scheduleCron || '按需预览' }}</small>
            </td>
            <td class="archive-operations__object">
              <strong>{{ policy.archiveBucket }}</strong>
              <small :title="policy.archivePrefix">{{ policy.archivePrefix }}</small>
            </td>
            <td>
              <span class="status" :class="{ 'status--muted': !policy.enabled }">
                {{ policy.enabled ? '启用' : '停用' }}
              </span>
              <small>{{ timeLabel(policy.updatedAt) }}</small>
            </td>
            <td class="archive-operations__actions">
              <button
                type="button"
                class="icon-button"
                :data-testid="`toggle-archive-policy-${policy.id}`"
                :disabled="isSubmitting"
                :title="policy.enabled ? '停用归档策略' : '启用归档策略'"
                :aria-label="policy.enabled
                  ? `停用归档策略 ${policy.name}`
                  : `启用归档策略 ${policy.name}`"
                @click="togglePolicy(policy)"
              >
                <PowerOff v-if="policy.enabled" :size="15" />
                <Power v-else :size="15" />
              </button>
              <button
                type="button"
                class="secondary-button"
                :data-testid="`preview-archive-policy-${policy.id}`"
                :disabled="isSubmitting"
                @click="previewPolicy(policy)"
              >
                <Archive :size="14" />
                预览
              </button>
            </td>
          </tr>
        </tbody>
      </table>
      <footer
        v-if="policies.totalPages > 1"
        class="archive-operations__pagination"
      >
        <span>第 {{ policyPage }} / {{ policies.totalPages }} 页</span>
        <button
          type="button"
          class="icon-button"
          data-testid="archive-policies-previous"
          title="上一页策略"
          aria-label="上一页策略"
          :disabled="policyPage <= 1"
          @click="changePolicyPage(policyPage - 1)"
        >
          <ChevronLeft :size="15" />
        </button>
        <button
          type="button"
          class="icon-button"
          data-testid="archive-policies-next"
          title="下一页策略"
          aria-label="下一页策略"
          :disabled="policyPage >= policies.totalPages"
          @click="changePolicyPage(policyPage + 1)"
        >
          <ChevronRight :size="15" />
        </button>
      </footer>
    </div>

    <div
      v-else-if="activeTab === 'batches'
        && batches
        && (batches.items.length || batches.totalPages > 1)"
      class="archive-operations__body"
    >
      <div class="archive-operations__table-wrap">
        <table>
          <thead>
            <tr>
              <th>批次 / 策略</th>
              <th>状态</th>
              <th>数据范围</th>
              <th>数量 / 容量</th>
              <th>清单</th>
              <th aria-label="操作" />
            </tr>
          </thead>
          <tbody>
            <tr v-for="batch in batches.items" :key="batch.id">
              <td>
                <strong>#{{ batch.id }}</strong>
                <small>
                  {{ batch.policyName || `策略 #${batch.policyId}` }}
                  <template v-if="batch.resourceType">
                    · {{ resourceTypeLabel(batch.resourceType) }}
                  </template>
                </small>
              </td>
              <td>
                <span class="status" :class="`status--${batch.status.toLowerCase()}`">
                  {{ batchStatusLabel(batch.status) }}
                </span>
                <small v-if="batch.operationTaskId">
                  任务 #{{ batch.operationTaskId }}
                </small>
              </td>
              <td>
                <strong>{{ timeLabel(batch.rangeStart) }}</strong>
                <small>至 {{ timeLabel(batch.rangeEnd) }}</small>
              </td>
              <td>
                <strong>{{ batch.itemCount }} 条</strong>
                <small>{{ bytesLabel(batch.estimatedBytes) }}</small>
              </td>
              <td class="archive-operations__object">
                <strong>{{ batch.manifestBucket || '-' }}</strong>
                <small :title="batch.manifestObjectKey || ''">
                  {{ batch.manifestObjectKey || '尚未生成' }}
                </small>
              </td>
              <td class="archive-operations__actions">
                <button
                  v-if="batch.status === 'PREVIEWED'"
                  type="button"
                  class="danger-button"
                  :data-testid="`execute-archive-batch-${batch.id}`"
                  :disabled="isSubmitting"
                  @click="executeBatch(batch)"
                >
                  <Play :size="14" />
                  执行
                </button>
                <button
                  v-if="canInspectBatch(batch)"
                  type="button"
                  class="secondary-button"
                  :data-testid="`inspect-archive-batch-${batch.id}`"
                  @click="inspectBatch(batch)"
                >
                  <List :size="14" />
                  查看清单
                </button>
              </td>
            </tr>
          </tbody>
        </table>
        <footer
          v-if="batches.totalPages > 1"
          class="archive-operations__pagination"
        >
          <span>第 {{ batchPage }} / {{ batches.totalPages }} 页</span>
          <button
            type="button"
            class="icon-button"
            data-testid="archive-batches-previous"
            title="上一页批次"
            aria-label="上一页批次"
            :disabled="batchPage <= 1"
            @click="changeBatchPage(batchPage - 1)"
          >
            <ChevronLeft :size="15" />
          </button>
          <button
            type="button"
            class="icon-button"
            data-testid="archive-batches-next"
            title="下一页批次"
            aria-label="下一页批次"
            :disabled="batchPage >= batches.totalPages"
            @click="changeBatchPage(batchPage + 1)"
          >
            <ChevronRight :size="15" />
          </button>
        </footer>
      </div>

      <section v-if="selectedBatch && items" class="archive-operations__items">
        <header>
          <div>
            <p>批次 #{{ selectedBatch.id }}</p>
            <h2>冷存储清单</h2>
          </div>
          <div>
            <button
              type="button"
              class="secondary-button"
              data-testid="restore-selected-archive-items"
              :disabled="isSubmitting || !selectedResourceIds.length"
              @click="restoreBatch(false)"
            >
              <RotateCcw :size="14" />
              恢复所选
            </button>
            <button
              type="button"
              class="danger-button"
              :disabled="isSubmitting || !items.items.length"
              @click="restoreBatch(true)"
            >
              <RotateCcw :size="14" />
              整批恢复
            </button>
          </div>
        </header>
        <div class="archive-operations__table-wrap">
          <table>
            <thead>
              <tr>
                <th aria-label="选择" />
                <th>资源</th>
                <th>恢复顺序</th>
                <th>冷存储对象</th>
                <th>大小</th>
                <th>恢复状态</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in items.items" :key="item.id">
                <td>
                  <input
                    v-model="selectedResourceIds"
                    type="checkbox"
                    :value="item.resourceId"
                    :aria-label="`选择资源 ${item.resourceId}`"
                  >
                </td>
                <td>
                  <strong>资源 #{{ item.resourceId }}</strong>
                  <small>{{ resourceTypeLabel(item.resourceType) }}</small>
                </td>
                <td>{{ item.restoreOrder }}</td>
                <td class="archive-operations__object">
                  <strong :title="item.archiveObjectKey">
                    {{ item.archiveObjectKey }}
                  </strong>
                </td>
                <td>{{ bytesLabel(item.payloadSize) }}</td>
                <td>
                  <span class="status">
                    {{ restoreStatusLabel(item.restoreStatus) }}
                  </span>
                  <small v-if="item.restoreErrorSummary">
                    {{ item.restoreErrorSummary }}
                  </small>
                </td>
              </tr>
            </tbody>
          </table>
          <footer
            v-if="items.totalPages > 1"
            class="archive-operations__pagination"
          >
            <span>第 {{ itemPage }} / {{ items.totalPages }} 页</span>
            <button
              type="button"
              class="icon-button"
              data-testid="archive-items-previous"
              title="上一页清单"
              aria-label="上一页清单"
              :disabled="itemPage <= 1"
              @click="changeItemPage(itemPage - 1)"
            >
              <ChevronLeft :size="15" />
            </button>
            <button
              type="button"
              class="icon-button"
              data-testid="archive-items-next"
              title="下一页清单"
              aria-label="下一页清单"
              :disabled="itemPage >= items.totalPages"
              @click="changeItemPage(itemPage + 1)"
            >
              <ChevronRight :size="15" />
            </button>
          </footer>
        </div>
      </section>
    </div>

    <div v-else class="archive-operations__empty">
      <Archive :size="24" />
      <strong>
        {{ activeTab === 'policies' ? '暂无归档策略' : '暂无归档批次' }}
      </strong>
    </div>

    <div
      v-if="policyDialogOpen"
      class="archive-operations__dialog-backdrop"
      @click.self="policyDialogOpen = false"
    >
      <form
        class="archive-operations__dialog"
        data-testid="archive-policy-form"
        @submit.prevent="createPolicy"
      >
        <header>
          <div>
            <p>冷存储策略</p>
            <h2>新建归档策略</h2>
          </div>
          <button
            type="button"
            class="icon-button"
            title="关闭"
            aria-label="关闭"
            @click="policyDialogOpen = false"
          >
            <X :size="16" />
          </button>
        </header>
        <div class="archive-operations__form-grid">
          <label>
            <span>策略名称</span>
            <input
              v-model="policyName"
              name="policyName"
              type="text"
              maxlength="100"
              required
            >
          </label>
          <label>
            <span>资源类型</span>
            <select v-model="resourceType" name="resourceType" required>
              <option v-for="type in resourceTypes" :key="type" :value="type">
                {{ resourceTypeLabel(type) }}
              </option>
            </select>
          </label>
          <label>
            <span>热数据保留天数</span>
            <input
              v-model.number="retentionDays"
              name="retentionDays"
              type="number"
              min="1"
              required
            >
          </label>
          <label>
            <span>单批上限</span>
            <input
              v-model.number="archiveLimit"
              name="archiveLimit"
              type="number"
              min="1"
              max="1000"
              required
            >
          </label>
          <label>
            <span>执行方式</span>
            <select v-model="executionMode" name="executionMode">
              <option value="MANUAL">手工</option>
              <option value="SCHEDULED">定时</option>
            </select>
          </label>
          <label v-if="executionMode === 'SCHEDULED'">
            <span>Cron</span>
            <input
              v-model="scheduleCron"
              name="scheduleCron"
              type="text"
              maxlength="100"
              required
            >
          </label>
          <label>
            <span>冷存储 Bucket</span>
            <input
              v-model="archiveBucket"
              name="archiveBucket"
              type="text"
              maxlength="128"
              required
            >
          </label>
          <label>
            <span>对象前缀</span>
            <input
              v-model="archivePrefix"
              name="archivePrefix"
              type="text"
              maxlength="512"
              required
            >
          </label>
          <label class="archive-operations__toggle">
            <input v-model="policyEnabled" type="checkbox">
            <span>创建后启用</span>
          </label>
        </div>
        <footer>
          <button
            type="button"
            class="secondary-button"
            :disabled="isSubmitting"
            @click="policyDialogOpen = false"
          >
            取消
          </button>
          <button type="submit" class="primary-button" :disabled="isSubmitting">
            <LoaderCircle v-if="isSubmitting" class="spin" :size="15" />
            <Check v-else :size="15" />
            创建
          </button>
        </footer>
      </form>
    </div>
  </section>
</template>

<style scoped>
.archive-operations {
  width: 100%;
  height: 100%;
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-rows: 68px 44px auto minmax(0, 1fr);
  overflow: hidden;
  background: #f7f9fc;
}

.archive-operations__header,
.archive-operations__tabs,
.archive-operations__items > header,
.archive-operations__dialog > header,
.archive-operations__dialog > footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.archive-operations__header {
  padding: 0 22px;
  background: #ffffff;
  border-bottom: 1px solid var(--color-line);
}

.archive-operations__header p,
.archive-operations__items p,
.archive-operations__dialog p {
  margin: 0 0 3px;
  color: var(--color-subtle);
  font-size: 9px;
  font-weight: 800;
  text-transform: uppercase;
}

.archive-operations__header h1,
.archive-operations__items h2,
.archive-operations__dialog h2 {
  margin: 0;
  color: var(--color-ink);
  letter-spacing: 0;
}

.archive-operations__header h1 {
  font-size: 18px;
}

.archive-operations__items h2,
.archive-operations__dialog h2 {
  font-size: 14px;
}

.archive-operations__header-actions,
.archive-operations__items > header > div:last-child,
.archive-operations__actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.archive-operations__tabs {
  justify-content: flex-start;
  gap: 4px;
  padding: 0 22px;
  background: #ffffff;
  border-bottom: 1px solid var(--color-line);
}

.archive-operations__tabs button {
  height: 44px;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 0 13px;
  color: #667085;
  background: transparent;
  border: 0;
  border-bottom: 2px solid transparent;
  font-size: 10px;
  font-weight: 800;
}

.archive-operations__tabs button.active {
  color: #24554f;
  border-bottom-color: #2d776d;
}

.archive-operations__tabs span {
  margin-left: auto;
  color: var(--color-subtle);
  font-size: 9px;
}

.archive-operations__error {
  display: flex;
  align-items: center;
  gap: 7px;
  margin: 10px 22px 0;
  padding: 9px 11px;
  color: #8e2e27;
  background: #fff7f5;
  border: 1px solid #f0d4cf;
  border-radius: 6px;
  font-size: 10px;
}

.archive-operations__loading,
.archive-operations__empty {
  min-height: 220px;
  display: grid;
  place-content: center;
  justify-items: center;
  gap: 8px;
  color: var(--color-subtle);
  font-size: 10px;
}

.archive-operations__body {
  min-height: 0;
  display: grid;
  grid-template-rows: minmax(180px, 1fr) auto;
  overflow: auto;
}

.archive-operations__table-wrap {
  min-width: 0;
  overflow: auto;
  padding: 14px 22px 22px;
}

.archive-operations__pagination {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 7px;
  padding-top: 12px;
  color: var(--color-subtle);
  font-size: 9px;
}

table {
  width: 100%;
  min-width: 820px;
  border-collapse: collapse;
  background: #ffffff;
  border: 1px solid var(--color-line);
}

th,
td {
  padding: 10px 12px;
  text-align: left;
  border-bottom: 1px solid var(--color-line);
  vertical-align: middle;
}

th {
  color: #667085;
  background: #f8fafc;
  font-size: 9px;
  font-weight: 800;
}

td {
  color: #344054;
  font-size: 10px;
}

td strong,
td small {
  display: block;
}

td strong {
  color: var(--color-ink);
  font-size: 10px;
}

td small {
  max-width: 260px;
  margin-top: 3px;
  overflow: hidden;
  color: var(--color-subtle);
  font-size: 9px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.archive-operations__object {
  max-width: 300px;
}

.status {
  display: inline-flex;
  min-height: 22px;
  align-items: center;
  padding: 0 7px;
  color: #24554f;
  background: #eaf4f1;
  border: 1px solid #cfe5df;
  border-radius: 5px;
  font-size: 9px;
  font-weight: 800;
}

.status--failed,
.status--purging {
  color: #8e2e27;
  background: #fff1ef;
  border-color: #efcec8;
}

.status--muted,
.status--previewed {
  color: #667085;
  background: #f2f4f7;
  border-color: #e4e7ec;
}

.archive-operations__items {
  min-width: 0;
  padding-top: 2px;
  background: #eef2f7;
  border-top: 1px solid var(--color-line);
}

.archive-operations__items > header {
  min-height: 58px;
  padding: 0 22px;
  background: #ffffff;
  border-bottom: 1px solid var(--color-line);
}

.archive-operations__items .archive-operations__table-wrap {
  padding-top: 12px;
}

.archive-operations__dialog-backdrop {
  position: fixed;
  z-index: 30;
  inset: 0;
  display: grid;
  place-items: center;
  padding: 20px;
  background: rgb(16 24 40 / 48%);
}

.archive-operations__dialog {
  width: min(720px, 100%);
  max-height: min(720px, calc(100vh - 40px));
  overflow: auto;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 8px;
  box-shadow: 0 20px 48px rgb(16 24 40 / 20%);
}

.archive-operations__dialog > header,
.archive-operations__dialog > footer {
  min-height: 62px;
  padding: 0 18px;
}

.archive-operations__dialog > header {
  border-bottom: 1px solid var(--color-line);
}

.archive-operations__dialog > footer {
  justify-content: flex-end;
  gap: 8px;
  border-top: 1px solid var(--color-line);
}

.archive-operations__form-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
  padding: 18px;
}

.archive-operations__form-grid label {
  min-width: 0;
  display: grid;
  gap: 6px;
}

.archive-operations__form-grid label > span {
  color: #475467;
  font-size: 9px;
  font-weight: 800;
}

.archive-operations__form-grid input,
.archive-operations__form-grid select {
  width: 100%;
  min-width: 0;
  height: 36px;
  padding: 0 10px;
  color: var(--color-ink);
  background: #ffffff;
  border: 1px solid #d0d5dd;
  border-radius: 6px;
  font: inherit;
}

.archive-operations__toggle {
  grid-template-columns: auto 1fr;
  align-items: center;
  justify-content: start;
}

.archive-operations__toggle input {
  width: 16px;
  height: 16px;
}

.primary-button,
.secondary-button,
.danger-button,
.icon-button {
  min-height: 34px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  border-radius: 6px;
  font-size: 10px;
  font-weight: 800;
}

.primary-button,
.secondary-button,
.danger-button {
  padding: 0 11px;
}

.primary-button {
  color: #ffffff;
  background: #2d776d;
  border: 1px solid #2d776d;
}

.secondary-button {
  color: #24554f;
  background: #ffffff;
  border: 1px solid #b9d9d2;
}

.danger-button {
  color: #8e2e27;
  background: #fff7f5;
  border: 1px solid #efcec8;
}

.icon-button {
  width: 34px;
  padding: 0;
  color: #475467;
  background: #ffffff;
  border: 1px solid #d0d5dd;
}

button:disabled {
  cursor: not-allowed;
  opacity: 0.55;
}

.spin {
  animation: archive-spin 0.9s linear infinite;
}

@keyframes archive-spin {
  to {
    transform: rotate(360deg);
  }
}

@media (max-width: 760px) {
  .archive-operations {
    grid-template-rows: 60px 42px auto minmax(0, 1fr);
  }

  .archive-operations__header,
  .archive-operations__tabs,
  .archive-operations__items > header {
    padding-right: 12px;
    padding-left: 12px;
  }

  .archive-operations__table-wrap {
    padding: 10px 12px 18px;
  }

  .archive-operations__header h1 {
    font-size: 15px;
  }

  .archive-operations__form-grid {
    grid-template-columns: 1fr;
  }

  .archive-operations__items > header {
    align-items: flex-start;
    gap: 8px;
    padding-top: 10px;
    padding-bottom: 10px;
  }

  .archive-operations__items > header > div:last-child {
    flex-wrap: wrap;
    justify-content: flex-end;
  }
}
</style>
