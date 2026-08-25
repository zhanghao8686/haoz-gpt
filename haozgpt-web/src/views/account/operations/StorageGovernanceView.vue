<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  ArchiveX,
  Check,
  CircleAlert,
  FileSearch,
  HardDrive,
  LoaderCircle,
  RefreshCw,
  ScanSearch,
  Trash2,
  X,
} from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../../api'

type GovernanceTab = 'scans' | 'issues' | 'cleanups'

interface PageResponse<T> {
  page: number
  size: number
  total: number
  totalPages: number
  items: T[]
}

interface StorageScan {
  id: number
  operationTaskId: number
  scanType: 'SNAPSHOT' | 'CONSISTENCY'
  storageType: string
  bucket: string
  objectPrefix?: string | null
  manifestObjectKey?: string | null
  objectCount: number
  totalSize: number
  referenceCount: number
  missingCount: number
  orphanCount: number
  snapshotAt?: string | null
  createdAt: string
}

interface StorageIssue {
  id: number
  scanId: number
  issueType: 'MISSING' | 'ORPHAN'
  bucket: string
  objectKey: string
  objectSize?: number | null
  resourceModule?: string | null
  resourceType?: string | null
  resourceId?: string | null
  status: 'OPEN' | 'IGNORED' | 'CLEANUP_REQUESTED' | 'RESOLVED'
  createdAt: string
  updatedAt: string
}

interface StorageCleanup {
  id: number
  storageIssueId: number
  status:
    | 'PENDING'
    | 'APPROVED'
    | 'REJECTED'
    | 'WAITING_RETENTION'
    | 'RUNNING'
    | 'SUCCEEDED'
    | 'FAILED'
  requestReason: string
  retentionUntil?: string | null
  operationTaskId?: number | null
  errorSummary?: string | null
  executedAt?: string | null
  createdAt: string
  updatedAt: string
  issueType: string
  bucket: string
  objectKey: string
  objectSize?: number | null
}

interface CleanupDialog {
  mode: 'request' | 'approve' | 'reject'
  issue?: StorageIssue
  cleanup?: StorageCleanup
}

const activeTab = ref<GovernanceTab>('scans')
const scans = ref<PageResponse<StorageScan>>()
const issues = ref<PageResponse<StorageIssue>>()
const cleanups = ref<PageResponse<StorageCleanup>>()
const scanPage = ref(1)
const issuePage = ref(1)
const cleanupPage = ref(1)
const scanType = ref<'SNAPSHOT' | 'CONSISTENCY'>('CONSISTENCY')
const objectPrefix = ref('')
const issueType = ref('')
const issueStatus = ref('OPEN')
const cleanupStatus = ref('')
const isLoading = ref(false)
const isSubmitting = ref(false)
const pageError = ref('')
const dialog = ref<CleanupDialog>()
const requestReason = ref('')
const decisionNote = ref('')
const retentionDays = ref<number | null>(7)

const currentTotal = computed(() => {
  if (activeTab.value === 'scans') {
    return scans.value?.total ?? 0
  }
  if (activeTab.value === 'issues') {
    return issues.value?.total ?? 0
  }
  return cleanups.value?.total ?? 0
})

/**
 * 查询当前页签数据。
 */
async function loadActiveTab(): Promise<void> {
  if (activeTab.value === 'scans') {
    await loadScans()
  } else if (activeTab.value === 'issues') {
    await loadIssues()
  } else {
    await loadCleanups()
  }
}

/**
 * 查询扫描记录。
 */
async function loadScans(): Promise<void> {
  await loadPage(async () => {
    scans.value = await apiRequest<PageResponse<StorageScan>>(
      `/api/admin/v1/operations/storage-scans?page=${scanPage.value}&size=20`,
    )
    scanPage.value = scans.value.page
  }, '无法加载存储扫描')
}

/**
 * 查询存储问题。
 */
async function loadIssues(): Promise<void> {
  await loadPage(async () => {
    const query = new URLSearchParams({
      page: String(issuePage.value),
      size: '20',
    })
    if (issueType.value) {
      query.set('issueType', issueType.value)
    }
    if (issueStatus.value) {
      query.set('status', issueStatus.value)
    }
    issues.value = await apiRequest<PageResponse<StorageIssue>>(
      `/api/admin/v1/operations/storage-issues?${query}`,
    )
    issuePage.value = issues.value.page
  }, '无法加载存储问题')
}

/**
 * 查询清理申请。
 */
async function loadCleanups(): Promise<void> {
  await loadPage(async () => {
    const query = new URLSearchParams({
      page: String(cleanupPage.value),
      size: '20',
    })
    if (cleanupStatus.value) {
      query.set('status', cleanupStatus.value)
    }
    cleanups.value = await apiRequest<PageResponse<StorageCleanup>>(
      `/api/admin/v1/operations/storage-cleanups?${query}`,
    )
    cleanupPage.value = cleanups.value.page
  }, '无法加载清理申请')
}

/**
 * 统一处理分页查询状态。
 *
 * @param request 当前查询
 * @param fallback 默认错误文案
 */
async function loadPage(
  request: () => Promise<void>,
  fallback: string,
): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    await request()
  } catch (error) {
    pageError.value = apiErrorMessage(error, fallback)
  } finally {
    isLoading.value = false
  }
}

/**
 * 切换治理视图并按需加载数据。
 *
 * @param tab 目标视图
 */
async function switchTab(tab: GovernanceTab): Promise<void> {
  activeTab.value = tab
  await loadActiveTab()
}

/**
 * 创建快照或一致性扫描。
 */
async function createScan(): Promise<void> {
  isSubmitting.value = true
  pageError.value = ''
  try {
    await apiRequest('/api/admin/v1/operations/storage-scans', {
      method: 'POST',
      body: JSON.stringify({
        scanType: scanType.value,
        bucket: null,
        objectPrefix: objectPrefix.value.trim() || null,
      }),
    })
    scanPage.value = 1
    await loadScans()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '创建存储扫描失败')
  } finally {
    isSubmitting.value = false
  }
}

/**
 * 打开孤儿清理申请。
 *
 * @param issue 存储问题
 */
function openCleanupRequest(issue: StorageIssue): void {
  requestReason.value = ''
  dialog.value = { mode: 'request', issue }
}

/**
 * 提交孤儿清理申请。
 */
async function submitCleanupRequest(): Promise<void> {
  const issue = dialog.value?.issue
  const reason = requestReason.value.trim()
  if (!issue || !reason) {
    return
  }
  isSubmitting.value = true
  pageError.value = ''
  try {
    await apiRequest(
      `/api/admin/v1/operations/storage-issues/${issue.id}/cleanups`,
      {
        method: 'POST',
        body: JSON.stringify({ requestReason: reason }),
      },
    )
    closeDialog()
    await loadIssues()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '创建清理申请失败')
  } finally {
    isSubmitting.value = false
  }
}

/**
 * 打开批准或拒绝清理申请对话框。
 *
 * @param cleanup 清理申请
 * @param mode 审批动作
 */
function openCleanupDecision(
  cleanup: StorageCleanup,
  mode: 'approve' | 'reject',
): void {
  decisionNote.value = ''
  retentionDays.value = mode === 'approve' ? 7 : null
  dialog.value = { mode, cleanup }
}

/**
 * 提交清理审批。
 */
async function submitCleanupDecision(): Promise<void> {
  const currentDialog = dialog.value
  const cleanup = currentDialog?.cleanup
  if (!currentDialog || !cleanup || currentDialog.mode === 'request') {
    return
  }
  if (
    currentDialog.mode === 'approve'
    && (!retentionDays.value || retentionDays.value < 1)
  ) {
    return
  }
  isSubmitting.value = true
  pageError.value = ''
  try {
    await apiRequest(
      `/api/admin/v1/operations/storage-cleanups/${cleanup.id}/approve`,
      {
        method: 'POST',
        body: JSON.stringify({
          approved: currentDialog.mode === 'approve',
          decisionNote: decisionNote.value.trim() || null,
          retentionDays: currentDialog.mode === 'approve'
            ? retentionDays.value
            : null,
        }),
      },
    )
    closeDialog()
    await loadCleanups()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '审批清理申请失败')
  } finally {
    isSubmitting.value = false
  }
}

/**
 * 关闭当前操作对话框。
 */
function closeDialog(): void {
  if (!isSubmitting.value) {
    dialog.value = undefined
  }
}

/**
 * 修改当前页签筛选并返回第一页。
 */
async function changeFilters(): Promise<void> {
  if (activeTab.value === 'issues') {
    issuePage.value = 1
  } else if (activeTab.value === 'cleanups') {
    cleanupPage.value = 1
  }
  await loadActiveTab()
}

/**
 * 切换当前页签的分页。
 *
 * @param targetPage 目标页码
 */
async function changePage(targetPage: number): Promise<void> {
  const pageData = activeTab.value === 'scans'
    ? scans.value
    : activeTab.value === 'issues'
      ? issues.value
      : cleanups.value
  if (
    !pageData
    || targetPage < 1
    || targetPage > pageData.totalPages
    || isLoading.value
  ) {
    return
  }
  if (activeTab.value === 'scans') {
    scanPage.value = targetPage
  } else if (activeTab.value === 'issues') {
    issuePage.value = targetPage
  } else {
    cleanupPage.value = targetPage
  }
  await loadActiveTab()
}

/**
 * 返回扫描类型中文名称。
 *
 * @param value 扫描类型
 * @return 中文名称
 */
function scanTypeLabel(value: StorageScan['scanType']): string {
  return value === 'CONSISTENCY' ? '一致性扫描' : '容量快照'
}

/**
 * 返回问题状态中文名称。
 *
 * @param value 问题状态
 * @return 中文名称
 */
function issueStatusLabel(value: StorageIssue['status']): string {
  return {
    OPEN: '待处理',
    IGNORED: '已忽略',
    CLEANUP_REQUESTED: '已申请清理',
    RESOLVED: '已解决',
  }[value]
}

/**
 * 返回清理状态中文名称。
 *
 * @param value 清理状态
 * @return 中文名称
 */
function cleanupStatusLabel(value: StorageCleanup['status']): string {
  return {
    PENDING: '待审批',
    APPROVED: '已批准',
    REJECTED: '已拒绝',
    WAITING_RETENTION: '保留期中',
    RUNNING: '清理中',
    SUCCEEDED: '已清理',
    FAILED: '失败',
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

onMounted(loadScans)
</script>

<template>
  <section class="storage-governance">
    <header class="storage-governance__header">
      <div>
        <p>平台运维</p>
        <h1>存储治理</h1>
      </div>
      <button
        type="button"
        class="icon-button"
        :disabled="isLoading"
        title="刷新当前视图"
        aria-label="刷新当前视图"
        @click="loadActiveTab"
      >
        <LoaderCircle v-if="isLoading" class="spin" :size="17" />
        <RefreshCw v-else :size="17" />
      </button>
    </header>

    <nav class="storage-governance__tabs" aria-label="存储治理视图">
      <button
        type="button"
        data-testid="storage-tab-scans"
        :class="{ active: activeTab === 'scans' }"
        @click="switchTab('scans')"
      >
        <ScanSearch :size="15" />
        扫描
      </button>
      <button
        type="button"
        data-testid="storage-tab-issues"
        :class="{ active: activeTab === 'issues' }"
        @click="switchTab('issues')"
      >
        <CircleAlert :size="15" />
        问题
      </button>
      <button
        type="button"
        data-testid="storage-tab-cleanups"
        :class="{ active: activeTab === 'cleanups' }"
        @click="switchTab('cleanups')"
      >
        <Trash2 :size="15" />
        清理审批
      </button>
      <span>共 {{ currentTotal }} 条</span>
    </nav>

    <form
      v-if="activeTab === 'scans'"
      class="storage-governance__toolbar"
      @submit.prevent="createScan"
    >
      <label>
        <span>扫描类型</span>
        <select v-model="scanType" name="scanType">
          <option value="CONSISTENCY">一致性扫描</option>
          <option value="SNAPSHOT">容量快照</option>
        </select>
      </label>
      <label class="storage-governance__prefix">
        <span>对象前缀</span>
        <input
          v-model="objectPrefix"
          name="objectPrefix"
          type="text"
          maxlength="512"
          placeholder="全部对象"
        >
      </label>
      <button
        type="button"
        class="primary-button"
        data-testid="create-storage-scan"
        :disabled="isSubmitting"
        @click="createScan"
      >
        <LoaderCircle v-if="isSubmitting" class="spin" :size="15" />
        <FileSearch v-else :size="15" />
        创建扫描
      </button>
    </form>

    <div
      v-else-if="activeTab === 'issues'"
      class="storage-governance__toolbar"
    >
      <label>
        <span>问题类型</span>
        <select v-model="issueType" name="issueType" @change="changeFilters">
          <option value="">全部类型</option>
          <option value="MISSING">对象缺失</option>
          <option value="ORPHAN">孤儿对象</option>
        </select>
      </label>
      <label>
        <span>问题状态</span>
        <select v-model="issueStatus" name="issueStatus" @change="changeFilters">
          <option value="">全部状态</option>
          <option value="OPEN">待处理</option>
          <option value="CLEANUP_REQUESTED">已申请清理</option>
          <option value="RESOLVED">已解决</option>
          <option value="IGNORED">已忽略</option>
        </select>
      </label>
    </div>

    <div v-else class="storage-governance__toolbar">
      <label>
        <span>申请状态</span>
        <select
          v-model="cleanupStatus"
          name="cleanupStatus"
          @change="changeFilters"
        >
          <option value="">全部状态</option>
          <option value="PENDING">待审批</option>
          <option value="WAITING_RETENTION">保留期中</option>
          <option value="RUNNING">清理中</option>
          <option value="SUCCEEDED">已清理</option>
          <option value="FAILED">失败</option>
          <option value="REJECTED">已拒绝</option>
        </select>
      </label>
    </div>

    <p v-if="pageError" class="storage-governance__error" role="alert">
      <CircleAlert :size="16" />
      {{ pageError }}
    </p>

    <div v-if="isLoading && !currentTotal" class="storage-governance__loading">
      <LoaderCircle class="spin" :size="20" />
      正在加载
    </div>

    <div
      v-else-if="activeTab === 'scans' && scans?.items.length"
      class="storage-governance__table-wrap"
    >
      <table>
        <thead>
          <tr>
            <th>扫描 / 任务</th>
            <th>范围</th>
            <th>对象</th>
            <th>引用</th>
            <th>问题</th>
            <th>快照时间</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="scan in scans.items" :key="scan.id">
            <td>
              <strong>{{ scanTypeLabel(scan.scanType) }}</strong>
              <small>#{{ scan.id }} · 任务 #{{ scan.operationTaskId }}</small>
            </td>
            <td>
              <strong>{{ scan.bucket }}</strong>
              <small>{{ scan.objectPrefix || '全部对象' }}</small>
            </td>
            <td>
              <strong>{{ scan.objectCount }}</strong>
              <small>{{ bytesLabel(scan.totalSize) }}</small>
            </td>
            <td>{{ scan.referenceCount }}</td>
            <td>
              <span class="issue-count issue-count--missing">
                缺失 {{ scan.missingCount }}
              </span>
              <span class="issue-count issue-count--orphan">
                孤儿 {{ scan.orphanCount }}
              </span>
            </td>
            <td>{{ timeLabel(scan.snapshotAt || scan.createdAt) }}</td>
          </tr>
        </tbody>
      </table>
    </div>

    <div
      v-else-if="activeTab === 'issues' && issues?.items.length"
      class="storage-governance__table-wrap"
    >
      <table>
        <thead>
          <tr>
            <th>类型 / 状态</th>
            <th>对象</th>
            <th>业务引用</th>
            <th>发现时间</th>
            <th aria-label="操作" />
          </tr>
        </thead>
        <tbody>
          <tr v-for="issue in issues.items" :key="issue.id">
            <td>
              <span class="status" :class="`status--${issue.issueType.toLowerCase()}`">
                {{ issue.issueType === 'ORPHAN' ? '孤儿对象' : '对象缺失' }}
              </span>
              <small>{{ issueStatusLabel(issue.status) }}</small>
            </td>
            <td class="storage-governance__object">
              <strong :title="issue.objectKey">{{ issue.objectKey }}</strong>
              <small>{{ issue.bucket }} · {{ bytesLabel(issue.objectSize) }}</small>
            </td>
            <td>
              <strong>{{ issue.resourceType || '-' }}</strong>
              <small v-if="issue.resourceModule || issue.resourceId">
                {{ issue.resourceModule || '-' }} / {{ issue.resourceId || '-' }}
              </small>
            </td>
            <td>{{ timeLabel(issue.createdAt) }}</td>
            <td class="storage-governance__actions">
              <button
                v-if="issue.issueType === 'ORPHAN' && issue.status === 'OPEN'"
                type="button"
                class="danger-button"
                data-testid="request-storage-cleanup"
                title="申请清理孤儿对象"
                @click="openCleanupRequest(issue)"
              >
                <Trash2 :size="14" />
                申请清理
              </button>
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <div
      v-else-if="activeTab === 'cleanups' && cleanups?.items.length"
      class="storage-governance__table-wrap"
    >
      <table>
        <thead>
          <tr>
            <th>申请 / 状态</th>
            <th>对象</th>
            <th>申请原因</th>
            <th>保留期</th>
            <th>错误摘要</th>
            <th aria-label="操作" />
          </tr>
        </thead>
        <tbody>
          <tr v-for="cleanup in cleanups.items" :key="cleanup.id">
            <td>
              <strong>#{{ cleanup.id }}</strong>
              <small>{{ cleanupStatusLabel(cleanup.status) }}</small>
            </td>
            <td class="storage-governance__object">
              <strong :title="cleanup.objectKey">{{ cleanup.objectKey }}</strong>
              <small>{{ cleanup.bucket }} · {{ bytesLabel(cleanup.objectSize) }}</small>
            </td>
            <td class="storage-governance__reason" :title="cleanup.requestReason">
              {{ cleanup.requestReason }}
            </td>
            <td>{{ timeLabel(cleanup.retentionUntil) }}</td>
            <td class="storage-governance__reason" :title="cleanup.errorSummary || ''">
              {{ cleanup.errorSummary || '-' }}
            </td>
            <td class="storage-governance__actions">
              <template v-if="cleanup.status === 'PENDING'">
                <button
                  type="button"
                  class="approve-button"
                  data-testid="approve-storage-cleanup"
                  title="批准清理申请"
                  @click="openCleanupDecision(cleanup, 'approve')"
                >
                  <Check :size="14" />
                  批准
                </button>
                <button
                  type="button"
                  class="reject-button"
                  title="拒绝清理申请"
                  @click="openCleanupDecision(cleanup, 'reject')"
                >
                  <X :size="14" />
                  拒绝
                </button>
              </template>
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <div v-else-if="!isLoading" class="storage-governance__empty">
      <HardDrive :size="22" />
      <span v-if="activeTab === 'scans'">暂无扫描记录</span>
      <span v-else-if="activeTab === 'issues'">暂无存储问题</span>
      <span v-else>暂无清理申请</span>
    </div>

    <footer
      v-if="(activeTab === 'scans' ? scans : activeTab === 'issues' ? issues : cleanups)?.totalPages"
      class="storage-governance__pagination"
    >
      <button
        type="button"
        :disabled="(activeTab === 'scans'
          ? scanPage
          : activeTab === 'issues'
            ? issuePage
            : cleanupPage) <= 1"
        @click="changePage((activeTab === 'scans'
          ? scanPage
          : activeTab === 'issues'
            ? issuePage
            : cleanupPage) - 1)"
      >
        上一页
      </button>
      <span>
        第
        {{ activeTab === 'scans'
          ? scanPage
          : activeTab === 'issues'
            ? issuePage
            : cleanupPage }}
        /
        {{ (activeTab === 'scans'
          ? scans
          : activeTab === 'issues'
            ? issues
            : cleanups)?.totalPages }}
        页
      </span>
      <button
        type="button"
        :disabled="(activeTab === 'scans'
          ? scanPage
          : activeTab === 'issues'
            ? issuePage
            : cleanupPage) >= ((activeTab === 'scans'
          ? scans
          : activeTab === 'issues'
            ? issues
            : cleanups)?.totalPages ?? 0)"
        @click="changePage((activeTab === 'scans'
          ? scanPage
          : activeTab === 'issues'
            ? issuePage
            : cleanupPage) + 1)"
      >
        下一页
      </button>
    </footer>

    <div
      v-if="dialog"
      class="storage-governance__backdrop"
      role="presentation"
      @click.self="closeDialog"
    >
      <section
        class="storage-governance__dialog"
        role="dialog"
        aria-modal="true"
        :aria-label="dialog.mode === 'request'
          ? '申请清理孤儿对象'
          : dialog.mode === 'approve'
            ? '批准清理申请'
            : '拒绝清理申请'"
      >
        <header>
          <div>
            <ArchiveX :size="18" />
            <h2>
              {{ dialog.mode === 'request'
                ? '申请清理孤儿对象'
                : dialog.mode === 'approve'
                  ? '批准清理申请'
                  : '拒绝清理申请' }}
            </h2>
          </div>
          <button
            type="button"
            class="icon-button"
            title="关闭"
            aria-label="关闭"
            @click="closeDialog"
          >
            <X :size="16" />
          </button>
        </header>

        <p class="storage-governance__warning">
          {{ dialog.issue?.objectKey || dialog.cleanup?.objectKey }}
          <span v-if="dialog.mode === 'approve'">
            保留期结束后将异步删除对象，删除不可通过代码回滚恢复。
          </span>
        </p>

        <label v-if="dialog.mode === 'request'">
          <span>申请原因</span>
          <textarea
            v-model="requestReason"
            name="requestReason"
            maxlength="1000"
            rows="4"
          />
        </label>
        <template v-else>
          <label v-if="dialog.mode === 'approve'">
            <span>保留天数</span>
            <input
              v-model.number="retentionDays"
              name="retentionDays"
              type="number"
              min="1"
              step="1"
            >
          </label>
          <label>
            <span>审批备注</span>
            <textarea
              v-model="decisionNote"
              name="decisionNote"
              maxlength="1000"
              rows="4"
            />
          </label>
        </template>

        <footer>
          <button type="button" class="secondary-button" @click="closeDialog">
            取消
          </button>
          <button
            v-if="dialog.mode === 'request'"
            type="button"
            class="danger-button"
            data-testid="submit-storage-cleanup"
            :disabled="isSubmitting || !requestReason.trim()"
            @click="submitCleanupRequest"
          >
            <LoaderCircle v-if="isSubmitting" class="spin" :size="15" />
            <Trash2 v-else :size="15" />
            提交申请
          </button>
          <button
            v-else
            type="button"
            :class="dialog.mode === 'approve' ? 'danger-button' : 'secondary-button'"
            data-testid="submit-cleanup-decision"
            :disabled="isSubmitting
              || (dialog.mode === 'approve'
                && (!retentionDays || retentionDays < 1))"
            @click="submitCleanupDecision"
          >
            <LoaderCircle v-if="isSubmitting" class="spin" :size="15" />
            <Check v-else-if="dialog.mode === 'approve'" :size="15" />
            <X v-else :size="15" />
            {{ dialog.mode === 'approve' ? '确认批准' : '确认拒绝' }}
          </button>
        </footer>
      </section>
    </div>
  </section>
</template>

<style scoped>
.storage-governance {
  width: 100%;
  height: 100%;
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-rows: auto auto auto auto minmax(0, 1fr) auto;
  overflow: hidden;
  color: var(--color-ink);
  background: #f7f9fc;
}

.storage-governance__header {
  min-height: 72px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 14px 22px;
  background: #ffffff;
  border-bottom: 1px solid var(--color-line);
}

.storage-governance__header p,
.storage-governance__header h1 {
  margin: 0;
}

.storage-governance__header p {
  color: var(--color-subtle);
  font-size: 9px;
  font-weight: 800;
}

.storage-governance__header h1 {
  margin-top: 4px;
  font-size: 18px;
}

.icon-button {
  width: 34px;
  height: 34px;
  display: grid;
  flex: 0 0 auto;
  place-items: center;
  padding: 0;
  color: #526174;
  background: #ffffff;
  border: 1px solid #d8dee8;
  border-radius: 6px;
}

.storage-governance__tabs {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 10px 22px 0;
  background: #ffffff;
}

.storage-governance__tabs button {
  min-height: 34px;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 0 12px;
  color: #667085;
  background: transparent;
  border: 0;
  border-bottom: 2px solid transparent;
  font-size: 10px;
  font-weight: 800;
}

.storage-governance__tabs button.active {
  color: #255fd6;
  border-bottom-color: #255fd6;
}

.storage-governance__tabs > span {
  margin-left: auto;
  color: var(--color-subtle);
  font-size: 9px;
}

.storage-governance__toolbar {
  min-height: 64px;
  display: flex;
  align-items: flex-end;
  gap: 10px;
  padding: 10px 22px 12px;
  background: #ffffff;
  border-bottom: 1px solid var(--color-line);
}

.storage-governance__toolbar label,
.storage-governance__dialog label {
  min-width: 140px;
  display: grid;
  gap: 5px;
}

.storage-governance__toolbar label > span,
.storage-governance__dialog label > span {
  color: #667085;
  font-size: 9px;
  font-weight: 800;
}

.storage-governance__toolbar select,
.storage-governance__toolbar input,
.storage-governance__dialog input,
.storage-governance__dialog textarea {
  width: 100%;
  min-height: 34px;
  box-sizing: border-box;
  color: var(--color-ink);
  background: #ffffff;
  border: 1px solid #d8dee8;
  border-radius: 6px;
  font: inherit;
  font-size: 10px;
}

.storage-governance__toolbar select,
.storage-governance__toolbar input,
.storage-governance__dialog input {
  padding: 0 9px;
}

.storage-governance__prefix {
  flex: 1 1 280px;
}

.primary-button,
.secondary-button,
.danger-button,
.approve-button,
.reject-button {
  min-height: 34px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 0 11px;
  border-radius: 6px;
  font-size: 10px;
  font-weight: 800;
}

.primary-button {
  color: #ffffff;
  background: #255fd6;
  border: 1px solid #255fd6;
}

.secondary-button {
  color: #526174;
  background: #ffffff;
  border: 1px solid #d8dee8;
}

.danger-button,
.reject-button {
  color: #922f28;
  background: #fff7f5;
  border: 1px solid #ebc5bf;
}

.approve-button {
  color: #1f6a51;
  background: #effaf5;
  border: 1px solid #bde4d3;
}

button:disabled {
  cursor: not-allowed;
  opacity: 0.55;
}

.storage-governance__error {
  display: flex;
  align-items: center;
  gap: 7px;
  margin: 10px 22px 0;
  padding: 9px 11px;
  color: #922f28;
  background: #fff7f5;
  border: 1px solid #ebc5bf;
  border-radius: 6px;
  font-size: 10px;
}

.storage-governance__loading,
.storage-governance__empty {
  min-height: 160px;
  display: grid;
  place-items: center;
  align-content: center;
  gap: 8px;
  color: var(--color-subtle);
  font-size: 10px;
}

.storage-governance__table-wrap {
  min-width: 0;
  min-height: 0;
  margin: 12px 22px;
  overflow: auto;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

table {
  width: 100%;
  min-width: 760px;
  border-collapse: collapse;
  table-layout: fixed;
}

th,
td {
  padding: 10px 12px;
  text-align: left;
  vertical-align: middle;
  border-bottom: 1px solid #edf0f5;
  font-size: 10px;
}

th {
  color: #667085;
  background: #fafbfc;
  font-size: 9px;
  font-weight: 800;
}

td strong,
td small {
  display: block;
}

td strong {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 10px;
}

td small {
  margin-top: 4px;
  color: var(--color-subtle);
  font-size: 9px;
}

.issue-count,
.status {
  display: inline-flex;
  align-items: center;
  min-height: 22px;
  padding: 0 7px;
  border-radius: 4px;
  font-size: 9px;
  font-weight: 800;
}

.issue-count + .issue-count {
  margin-left: 5px;
}

.issue-count--missing,
.status--missing {
  color: #a34b17;
  background: #fff5e9;
}

.issue-count--orphan,
.status--orphan {
  color: #922f28;
  background: #fff0ee;
}

.storage-governance__object,
.storage-governance__reason {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.storage-governance__actions {
  display: flex;
  justify-content: flex-end;
  gap: 6px;
}

.storage-governance__actions button {
  min-height: 30px;
  padding: 0 8px;
}

.storage-governance__pagination {
  min-height: 48px;
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
  padding: 0 22px 12px;
  color: var(--color-subtle);
  font-size: 9px;
}

.storage-governance__pagination button {
  min-height: 30px;
  padding: 0 10px;
  color: #526174;
  background: #ffffff;
  border: 1px solid #d8dee8;
  border-radius: 6px;
  font-size: 9px;
}

.storage-governance__backdrop {
  position: fixed;
  z-index: 50;
  inset: 0;
  display: grid;
  place-items: center;
  padding: 18px;
  background: rgb(22 30 43 / 42%);
}

.storage-governance__dialog {
  width: min(460px, 100%);
  max-height: calc(100vh - 36px);
  overflow: auto;
  padding: 16px;
  background: #ffffff;
  border: 1px solid #d8dee8;
  border-radius: 8px;
  box-shadow: 0 18px 48px rgb(22 30 43 / 18%);
}

.storage-governance__dialog header,
.storage-governance__dialog header > div,
.storage-governance__dialog footer {
  display: flex;
  align-items: center;
}

.storage-governance__dialog header {
  justify-content: space-between;
  gap: 12px;
}

.storage-governance__dialog header > div {
  gap: 8px;
}

.storage-governance__dialog h2 {
  margin: 0;
  font-size: 14px;
}

.storage-governance__warning {
  margin: 14px 0;
  padding: 10px;
  overflow-wrap: anywhere;
  color: #7f352f;
  background: #fff7f5;
  border: 1px solid #ebc5bf;
  border-radius: 6px;
  font-size: 10px;
  line-height: 1.6;
}

.storage-governance__warning span {
  display: block;
  margin-top: 5px;
  font-weight: 800;
}

.storage-governance__dialog label + label {
  margin-top: 12px;
}

.storage-governance__dialog textarea {
  min-height: 88px;
  padding: 8px 9px;
  resize: vertical;
}

.storage-governance__dialog footer {
  justify-content: flex-end;
  gap: 8px;
  margin-top: 16px;
}

.spin {
  animation: spin 0.8s linear infinite;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

@media (max-width: 760px) {
  .storage-governance__header,
  .storage-governance__tabs,
  .storage-governance__toolbar {
    padding-right: 14px;
    padding-left: 14px;
  }

  .storage-governance__toolbar {
    align-items: stretch;
    flex-wrap: wrap;
  }

  .storage-governance__toolbar label {
    flex: 1 1 140px;
  }

  .storage-governance__prefix {
    flex-basis: 100%;
  }

  .storage-governance__toolbar .primary-button {
    flex: 1 1 100%;
  }

  .storage-governance__table-wrap {
    margin-right: 14px;
    margin-left: 14px;
  }

  .storage-governance__tabs button {
    padding: 0 8px;
  }

  .storage-governance__pagination {
    justify-content: center;
    padding-right: 14px;
    padding-left: 14px;
  }
}
</style>
