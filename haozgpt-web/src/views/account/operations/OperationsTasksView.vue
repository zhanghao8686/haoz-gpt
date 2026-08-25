<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  Ban,
  CircleAlert,
  Database,
  HardDrive,
  LoaderCircle,
  RefreshCw,
} from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../../api'

type OperationTaskState = 'QUEUED' | 'RUNNING' | 'FAILED' | 'CANCELLED' | 'COMPLETED'

interface OperationTask {
  type: string
  id: number
  state: OperationTaskState
  sourceStatus: string
  stage?: string | null
  progressCurrent?: number | null
  progressTotal?: number | null
  resourceType?: string | null
  resourceId?: string | null
  createdAt: string
  startedAt?: string | null
  completedAt?: string | null
  updatedAt: string
  errorSummary?: string | null
  cancellable: boolean
}

interface OperationsOverview {
  counts: {
    queued: number
    running: number
    failed: number
    cancelled: number
    completed: number
  }
  tasks: {
    page: number
    size: number
    total: number
    totalPages: number
    items: OperationTask[]
  }
  health: {
    modelFailureCount: number
    flywayStatus: string
    flywayVersion: string
    storage: {
      status: string
      usedBytes?: number | null
      totalBytes?: number | null
    }
  }
}

const taskType = ref('')
const taskState = ref('')
const fromTime = ref('')
const toTime = ref('')
const page = ref(1)
const overview = ref<OperationsOverview>()
const isLoading = ref(false)
const activeCancellation = ref('')
const pageError = ref('')

const tasks = computed(() => overview.value?.tasks.items ?? [])
const totalPages = computed(() => overview.value?.tasks.totalPages ?? 0)

/**
 * 查询当前筛选和页码对应的运行任务总览。
 */
async function loadOverview(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  const query = new URLSearchParams({
    page: String(page.value),
    size: '20',
  })
  if (taskType.value) {
    query.set('type', taskType.value)
  }
  if (taskState.value) {
    query.set('state', taskState.value)
  }
  if (fromTime.value) {
    query.set('from', new Date(fromTime.value).toISOString())
  }
  if (toTime.value) {
    query.set('to', new Date(toTime.value).toISOString())
  }
  try {
    overview.value = await apiRequest<OperationsOverview>(
      `/api/admin/v1/operations/overview?${query}`,
    )
    page.value = overview.value.tasks.page
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载运行任务')
  } finally {
    isLoading.value = false
  }
}

/**
 * 修改筛选条件后返回第一页重新查询。
 */
async function changeFilters(): Promise<void> {
  page.value = 1
  await loadOverview()
}

/**
 * 切换任务分页。
 *
 * @param targetPage 目标页码
 */
async function changePage(targetPage: number): Promise<void> {
  if (targetPage < 1 || targetPage > totalPages.value || isLoading.value) {
    return
  }
  page.value = targetPage
  await loadOverview()
}

/**
 * 请求取消一条仍可取消的任务。
 *
 * @param task 待取消任务
 */
async function cancelTask(task: OperationTask): Promise<void> {
  if (!window.confirm(
    `确认取消 ${task.type} #${task.id}？该操作会通知当前执行器停止任务。`,
  )) {
    return
  }
  activeCancellation.value = `${task.type}-${task.id}`
  pageError.value = ''
  try {
    await apiRequest(
      `/api/admin/v1/operations/tasks/${task.type}/${task.id}/cancel`,
      {
        method: 'POST',
        body: JSON.stringify({ reason: '管理员从运行总览取消任务' }),
      },
    )
    await loadOverview()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '取消运行任务失败')
  } finally {
    activeCancellation.value = ''
  }
}

/**
 * 返回统一任务状态中文名称。
 *
 * @param state 统一状态
 * @return 中文状态
 */
function stateLabel(state: OperationTaskState): string {
  return {
    QUEUED: '排队中',
    RUNNING: '运行中',
    FAILED: '失败',
    CANCELLED: '已取消',
    COMPLETED: '已完成',
  }[state]
}

/**
 * 格式化任务进度。
 *
 * @param task 当前任务
 * @return 进度文本
 */
function progressLabel(task: OperationTask): string {
  if (task.progressCurrent == null && task.progressTotal == null) {
    return '-'
  }
  if (task.progressTotal == null) {
    return String(task.progressCurrent ?? 0)
  }
  return `${task.progressCurrent ?? 0} / ${task.progressTotal}`
}

/**
 * 返回 Flyway 状态中文名称。
 *
 * @param status Flyway 状态
 * @return 中文状态
 */
function flywayStatusLabel(status: string): string {
  return {
    READY: '正常',
    FAILED: '失败',
    UNKNOWN: '未知',
  }[status] ?? status
}

/**
 * 格式化 Flyway 健康摘要。
 *
 * @param status Flyway 状态
 * @param version 最近成功版本
 * @return 健康摘要
 */
function flywayHealthLabel(status: string, version?: string | null): string {
  return `Flyway ${flywayStatusLabel(status)}${version ? ` · V${version}` : ''}`
}

/**
 * 将字节数格式化为紧凑容量。
 *
 * @param bytes 字节数
 * @return 容量文本
 */
function storageCapacityLabel(bytes?: number | null): string {
  if (bytes == null) {
    return '容量不可用'
  }
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  let value = bytes
  let unitIndex = 0
  while (value >= 1024 && unitIndex < units.length - 1) {
    value /= 1024
    unitIndex += 1
  }
  return `已用 ${new Intl.NumberFormat('zh-CN', {
    maximumFractionDigits: 1,
  }).format(value)} ${units[unitIndex]}`
}

/**
 * 格式化任务时间。
 *
 * @param value ISO 时间
 * @return 本地时间文本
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
    second: '2-digit',
    hour12: false,
  }).format(new Date(value))
}

onMounted(loadOverview)
</script>

<template>
  <section class="operations-tasks">
    <header class="operations-tasks__header">
      <div>
        <p>平台运维</p>
        <h1>运行任务</h1>
      </div>
      <button
        type="button"
        class="icon-button"
        :disabled="isLoading"
        title="刷新运行任务"
        aria-label="刷新运行任务"
        @click="loadOverview"
      >
        <LoaderCircle v-if="isLoading" class="spin" :size="17" />
        <RefreshCw v-else :size="17" />
      </button>
    </header>

    <div v-if="overview" class="operations-tasks__summary" aria-label="任务状态统计">
      <span><i class="status-dot status-dot--queued" />排队 {{ overview.counts.queued }}</span>
      <span><i class="status-dot status-dot--running" />运行 {{ overview.counts.running }}</span>
      <span><i class="status-dot status-dot--failed" />失败 {{ overview.counts.failed }}</span>
      <span><i class="status-dot status-dot--cancelled" />取消 {{ overview.counts.cancelled }}</span>
      <span><i class="status-dot status-dot--completed" />完成 {{ overview.counts.completed }}</span>
    </div>

    <div v-if="overview" class="operations-tasks__health">
      <span>
        <CircleAlert :size="15" />
        模型失败 {{ overview.health.modelFailureCount }}
      </span>
      <span>
        <Database :size="15" />
        {{ flywayHealthLabel(
          overview.health.flywayStatus,
          overview.health.flywayVersion,
        ) }}
      </span>
      <span>
        <HardDrive :size="15" />
        {{ storageCapacityLabel(overview.health.storage.usedBytes) }}
      </span>
    </div>

    <div class="operations-tasks__filters">
      <label>
        <span>任务类型</span>
        <select name="taskType" v-model="taskType" @change="changeFilters">
          <option value="">全部类型</option>
          <option value="AGENT_RUN">Agent 运行</option>
          <option value="EVALUATION_RUN">评测运行</option>
          <option value="KNOWLEDGE_JOB">知识处理</option>
          <option value="KNOWLEDGE_IMPORT_JOB">知识导入</option>
          <option value="WEBHOOK_DELIVERY">Webhook 投递</option>
          <option value="STORAGE_SCAN">存储扫描</option>
          <option value="STORAGE_CLEANUP">存储清理</option>
          <option value="ARCHIVE_EXPORT">归档导出</option>
          <option value="ARCHIVE_PURGE">归档清理</option>
          <option value="ARCHIVE_RESTORE">归档恢复</option>
          <option value="EXTERNAL_SERVICE_TEST">外部服务自检</option>
        </select>
      </label>
      <label>
        <span>任务状态</span>
        <select name="taskState" v-model="taskState" @change="changeFilters">
          <option value="">全部状态</option>
          <option value="QUEUED">排队中</option>
          <option value="RUNNING">运行中</option>
          <option value="FAILED">失败</option>
          <option value="CANCELLED">已取消</option>
          <option value="COMPLETED">已完成</option>
        </select>
      </label>
      <label>
        <span>开始时间</span>
        <input
          v-model="fromTime"
          name="from"
          type="datetime-local"
          @change="changeFilters"
        >
      </label>
      <label>
        <span>结束时间</span>
        <input
          v-model="toTime"
          name="to"
          type="datetime-local"
          @change="changeFilters"
        >
      </label>
      <span class="operations-tasks__total">
        共 {{ overview?.tasks.total ?? 0 }} 条
      </span>
    </div>

    <p v-if="pageError" class="operations-tasks__error" role="alert">
      <CircleAlert :size="16" />
      {{ pageError }}
    </p>

    <div v-if="isLoading && !overview" class="operations-tasks__loading">
      <LoaderCircle class="spin" :size="20" />
      正在加载运行任务
    </div>

    <div v-else-if="tasks.length" class="operations-tasks__table-wrap">
      <table>
        <thead>
          <tr>
            <th>类型 / ID</th>
            <th>状态</th>
            <th>阶段</th>
            <th>进度</th>
            <th>开始时间</th>
            <th>更新时间</th>
            <th>错误摘要</th>
            <th aria-label="操作" />
          </tr>
        </thead>
        <tbody>
          <tr v-for="task in tasks" :key="`${task.type}-${task.id}`">
            <td>
              <strong>{{ task.type }}</strong>
              <small>#{{ task.id }}</small>
            </td>
            <td>
              <span class="task-state" :class="`task-state--${task.state.toLowerCase()}`">
                {{ stateLabel(task.state) }}
              </span>
              <small>{{ task.sourceStatus }}</small>
            </td>
            <td>{{ task.stage || '-' }}</td>
            <td class="operations-tasks__progress">{{ progressLabel(task) }}</td>
            <td>{{ timeLabel(task.startedAt || task.createdAt) }}</td>
            <td>{{ timeLabel(task.updatedAt) }}</td>
            <td class="operations-tasks__error-summary" :title="task.errorSummary || ''">
              {{ task.errorSummary || '-' }}
            </td>
            <td class="operations-tasks__action">
              <button
                v-if="task.cancellable"
                type="button"
                class="cancel-button"
                data-testid="cancel-operation-task"
                :disabled="activeCancellation === `${task.type}-${task.id}`"
                :title="`取消 ${task.type} #${task.id}`"
                :aria-label="`取消 ${task.type} #${task.id}`"
                @click="cancelTask(task)"
              >
                <LoaderCircle
                  v-if="activeCancellation === `${task.type}-${task.id}`"
                  class="spin"
                  :size="15"
                />
                <Ban v-else :size="15" />
              </button>
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <div v-else-if="overview && !isLoading" class="operations-tasks__empty">
      当前筛选下没有运行任务
    </div>

    <footer v-if="overview" class="operations-tasks__pagination">
      <button
        type="button"
        :disabled="page <= 1 || isLoading"
        @click="changePage(page - 1)"
      >
        上一页
      </button>
      <span>第 {{ page }} / {{ Math.max(totalPages, 1) }} 页</span>
      <button
        type="button"
        data-testid="next-operation-task-page"
        :disabled="page >= totalPages || isLoading"
        @click="changePage(page + 1)"
      >
        下一页
      </button>
    </footer>
  </section>
</template>

<style scoped>
.operations-tasks {
  width: 100%;
  height: 100%;
  min-width: 0;
  overflow: auto;
  padding: 22px 24px 28px;
  color: var(--color-ink);
}

.operations-tasks__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 16px;
}

.operations-tasks__header p {
  margin: 0 0 4px;
  color: #667085;
  font-size: 10px;
  font-weight: 700;
}

.operations-tasks__header h1 {
  margin: 0;
  font-size: 22px;
  line-height: 1.2;
}

.icon-button,
.cancel-button {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  flex: 0 0 auto;
  border-radius: 6px;
}

.icon-button {
  color: #344054;
  background: #ffffff;
  border: 1px solid #d0d5dd;
}

.operations-tasks__summary,
.operations-tasks__health {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 18px;
  min-height: 40px;
  padding: 0 12px;
  background: #ffffff;
  border: 1px solid #e4e7ec;
}

.operations-tasks__summary {
  border-bottom: 0;
}

.operations-tasks__summary span,
.operations-tasks__health span {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: #475467;
  font-size: 11px;
  font-weight: 700;
}

.operations-tasks__health {
  color: #667085;
  background: #f9fafb;
}

.status-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
}

.status-dot--queued { background: #98a2b3; }
.status-dot--running { background: #2e6de6; }
.status-dot--failed { background: #d92d20; }
.status-dot--cancelled { background: #b54708; }
.status-dot--completed { background: #039855; }

.operations-tasks__filters {
  display: flex;
  align-items: flex-end;
  gap: 10px;
  padding: 14px 0 10px;
}

.operations-tasks__filters label {
  display: grid;
  gap: 5px;
}

.operations-tasks__filters label span {
  color: #667085;
  font-size: 9px;
  font-weight: 700;
}

.operations-tasks__filters select,
.operations-tasks__filters input {
  min-width: 154px;
  height: 34px;
  color: #344054;
  background: #ffffff;
  border: 1px solid #d0d5dd;
  border-radius: 5px;
  font-size: 11px;
}

.operations-tasks__filters select {
  padding: 0 30px 0 10px;
}

.operations-tasks__filters input {
  padding: 0 9px;
}

.operations-tasks__total {
  margin-left: auto;
  padding-bottom: 8px;
  color: #667085;
  font-size: 10px;
}

.operations-tasks__error,
.operations-tasks__loading,
.operations-tasks__empty {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 84px;
  margin: 0;
  color: #667085;
  background: #ffffff;
  border: 1px solid #e4e7ec;
  font-size: 11px;
}

.operations-tasks__error {
  justify-content: flex-start;
  min-height: 42px;
  margin-bottom: 10px;
  padding: 0 12px;
  color: #b42318;
  background: #fffbfa;
  border-color: #fecdca;
}

.operations-tasks__table-wrap {
  overflow-x: auto;
  background: #ffffff;
  border: 1px solid #e4e7ec;
}

table {
  width: 100%;
  min-width: 920px;
  border-collapse: collapse;
  table-layout: fixed;
}

th,
td {
  padding: 10px 12px;
  text-align: left;
  vertical-align: middle;
  border-bottom: 1px solid #eaecf0;
  font-size: 10px;
}

th {
  color: #667085;
  background: #f9fafb;
  font-size: 9px;
  font-weight: 800;
}

th:nth-child(1) { width: 156px; }
th:nth-child(2) { width: 96px; }
th:nth-child(3) { width: 126px; }
th:nth-child(4) { width: 74px; }
th:nth-child(5),
th:nth-child(6) { width: 126px; }
th:nth-child(8) { width: 52px; }

tbody tr:last-child td {
  border-bottom: 0;
}

td strong,
td small {
  display: block;
}

td strong {
  overflow: hidden;
  text-overflow: ellipsis;
  color: #344054;
  font-size: 10px;
  white-space: nowrap;
}

td small {
  margin-top: 3px;
  color: #98a2b3;
  font-size: 8px;
}

.task-state {
  display: inline-flex;
  align-items: center;
  min-height: 22px;
  padding: 0 7px;
  border-radius: 4px;
  font-size: 9px;
  font-weight: 800;
}

.task-state--queued { color: #475467; background: #f2f4f7; }
.task-state--running { color: #175cd3; background: #eff4ff; }
.task-state--failed { color: #b42318; background: #fef3f2; }
.task-state--cancelled { color: #b54708; background: #fffaeb; }
.task-state--completed { color: #027a48; background: #ecfdf3; }

.operations-tasks__progress {
  font-variant-numeric: tabular-nums;
}

.operations-tasks__error-summary {
  overflow: hidden;
  color: #667085;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.operations-tasks__action {
  text-align: right;
}

.cancel-button {
  margin-left: auto;
  color: #b42318;
  background: #fff7f5;
  border: 1px solid #fecdca;
}

button:disabled {
  cursor: not-allowed;
  opacity: 0.55;
}

.operations-tasks__pagination {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
  padding-top: 12px;
  color: #667085;
  font-size: 10px;
}

.operations-tasks__pagination button {
  min-width: 64px;
  height: 30px;
  color: #344054;
  background: #ffffff;
  border: 1px solid #d0d5dd;
  border-radius: 5px;
  font-size: 10px;
  font-weight: 700;
}

@media (max-width: 760px) {
  .operations-tasks {
    padding: 16px 12px 22px;
  }

  .operations-tasks__summary,
  .operations-tasks__health {
    gap: 10px 16px;
    padding: 9px 10px;
  }

  .operations-tasks__filters {
    align-items: stretch;
    flex-wrap: wrap;
  }

  .operations-tasks__filters label {
    flex: 1 1 140px;
  }

  .operations-tasks__filters select,
  .operations-tasks__filters input {
    width: 100%;
    min-width: 0;
  }

  .operations-tasks__total {
    width: 100%;
    margin-left: 0;
    padding-bottom: 0;
  }
}
</style>
