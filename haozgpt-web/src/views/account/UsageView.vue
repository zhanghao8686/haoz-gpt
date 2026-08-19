<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  Activity,
  ChevronLeft,
  ChevronRight,
  CircleAlert,
  Clock3,
  LoaderCircle,
} from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../api'

type UsageRange = '7D' | '30D' | 'ALL'

interface UsageSummary {
  totalRuns: number
  succeededRuns: number
  failedRuns: number
  cancelledRuns: number
  averageDurationMs: number
}

interface UsageRecord {
  id: number
  agentId: number
  agentName: string
  workflowSource: 'DRAFT' | 'PUBLISHED'
  workflowVersion: number
  status: 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'CANCELLED'
  startedAt: string
  durationMs?: number
  requestId?: string
}

interface UsageResponse {
  range: UsageRange
  summary: UsageSummary
  page: number
  size: number
  total: number
  totalPages: number
  records: UsageRecord[]
}

const selectedRange = ref<UsageRange>('30D')
const currentPage = ref(1)
const pageSize = 20
const usage = ref<UsageResponse>()
const isLoading = ref(true)
const pageError = ref('')
let requestSequence = 0

const summary = computed<UsageSummary>(() => usage.value?.summary ?? {
  totalRuns: 0,
  succeededRuns: 0,
  failedRuns: 0,
  cancelledRuns: 0,
  averageDurationMs: 0,
})

/**
 * 查询当前筛选条件下的真实运行记录。
 */
async function loadUsage(): Promise<void> {
  const sequence = ++requestSequence
  isLoading.value = true
  pageError.value = ''
  try {
    const response = await apiRequest<UsageResponse>(
      `/api/admin/v1/account/usage?range=${selectedRange.value}`
      + `&page=${currentPage.value}&size=${pageSize}`,
    )
    if (sequence === requestSequence) {
      usage.value = response
    }
  } catch (error) {
    if (sequence === requestSequence) {
      pageError.value = apiErrorMessage(error, '无法加载使用记录')
    }
  } finally {
    if (sequence === requestSequence) {
      isLoading.value = false
    }
  }
}

/**
 * 切换使用记录时间范围并回到第一页。
 *
 * @param range 新时间范围
 */
function selectRange(range: UsageRange): void {
  if (selectedRange.value === range) {
    return
  }
  selectedRange.value = range
  currentPage.value = 1
  void loadUsage()
}

/**
 * 切换使用记录页码。
 *
 * @param page 目标页码
 */
function changePage(page: number): void {
  if (page < 1 || page > (usage.value?.totalPages ?? 1)) {
    return
  }
  currentPage.value = page
  void loadUsage()
}

/**
 * 格式化运行耗时。
 *
 * @param durationMs 耗时毫秒数
 * @return 耗时文案
 */
function formatDuration(durationMs?: number): string {
  if (durationMs === undefined || durationMs === null) {
    return '运行中'
  }
  return durationMs < 1000
    ? `${durationMs} ms`
    : `${(durationMs / 1000).toFixed(2)} s`
}

/**
 * 格式化运行开始时间。
 *
 * @param value ISO 时间
 * @return 本地时间文案
 */
function formatDate(value: string): string {
  return new Intl.DateTimeFormat('zh-CN', {
    dateStyle: 'short',
    timeStyle: 'medium',
  }).format(new Date(value))
}

/**
 * 返回运行状态中文名称。
 *
 * @param status 运行状态
 * @return 状态中文名称
 */
function statusLabel(status: UsageRecord['status']): string {
  return {
    RUNNING: '运行中',
    SUCCEEDED: '成功',
    FAILED: '失败',
    CANCELLED: '已取消',
  }[status]
}

onMounted(loadUsage)
</script>

<template>
  <section class="usage-page">
    <header class="usage-page__header">
      <div>
        <span>USAGE</span>
        <h1>使用记录</h1>
        <p>查看 Agent 的真实运行汇总和可追踪明细。</p>
      </div>
      <div class="usage-range" aria-label="使用记录时间范围">
        <button
          type="button"
          data-testid="usage-range-7D"
          :class="{ 'usage-range__active': selectedRange === '7D' }"
          @click="selectRange('7D')"
        >
          7 天
        </button>
        <button
          type="button"
          data-testid="usage-range-30D"
          :class="{ 'usage-range__active': selectedRange === '30D' }"
          @click="selectRange('30D')"
        >
          30 天
        </button>
        <button
          type="button"
          data-testid="usage-range-ALL"
          :class="{ 'usage-range__active': selectedRange === 'ALL' }"
          @click="selectRange('ALL')"
        >
          全部
        </button>
      </div>
    </header>

    <div class="usage-summary" aria-label="运行汇总">
      <article>
        <span>总运行数</span>
        <strong>{{ summary.totalRuns }}</strong>
      </article>
      <article>
        <span>成功</span>
        <strong>{{ summary.succeededRuns }}</strong>
      </article>
      <article>
        <span>失败</span>
        <strong>{{ summary.failedRuns }}</strong>
      </article>
      <article>
        <span>平均耗时</span>
        <strong>{{ formatDuration(summary.averageDurationMs) }}</strong>
      </article>
    </div>

    <p v-if="pageError" class="usage-page__error" role="alert">
      <CircleAlert :size="15" />
      {{ pageError }}
    </p>

    <div v-if="isLoading" class="usage-page__state" aria-live="polite">
      <LoaderCircle class="spin" :size="20" />
      正在加载运行记录
    </div>

    <div v-else-if="!usage?.records.length" class="usage-page__state">
      <Activity :size="24" />
      <strong>当前范围还没有运行记录</strong>
      <span>发布或调试 Agent 后，运行明细会出现在这里。</span>
    </div>

    <template v-else>
      <div class="usage-table-wrap">
        <table>
          <thead>
            <tr>
              <th>Agent</th>
              <th>来源</th>
              <th>版本</th>
              <th>状态</th>
              <th>开始时间</th>
              <th>耗时</th>
              <th>请求标识</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="record in usage.records" :key="record.id">
              <td><strong>{{ record.agentName }}</strong></td>
              <td>{{ record.workflowSource === 'PUBLISHED' ? '正式发布' : '草稿调试' }}</td>
              <td>v{{ record.workflowVersion }}</td>
              <td>
                <span class="usage-status" :class="`usage-status--${record.status.toLowerCase()}`">
                  {{ statusLabel(record.status) }}
                </span>
              </td>
              <td>{{ formatDate(record.startedAt) }}</td>
              <td>
                <span class="usage-duration">
                  <Clock3 :size="13" />
                  {{ formatDuration(record.durationMs) }}
                </span>
              </td>
              <td><code>{{ record.requestId || '-' }}</code></td>
            </tr>
          </tbody>
        </table>
      </div>

      <footer class="usage-pagination">
        <span>共 {{ usage.total }} 条 · 第 {{ usage.page }} / {{ Math.max(usage.totalPages, 1) }} 页</span>
        <div>
          <button
            type="button"
            title="上一页"
            aria-label="上一页"
            :disabled="usage.page <= 1 || isLoading"
            @click="changePage(usage.page - 1)"
          >
            <ChevronLeft :size="16" />
          </button>
          <button
            type="button"
            title="下一页"
            aria-label="下一页"
            data-testid="usage-next-page"
            :disabled="usage.page >= usage.totalPages || isLoading"
            @click="changePage(usage.page + 1)"
          >
            <ChevronRight :size="16" />
          </button>
        </div>
      </footer>
    </template>
  </section>
</template>

<style scoped>
.usage-page {
  height: 100%;
  overflow: auto;
  padding: 24px 28px 40px;
  color: var(--color-ink);
}

.usage-page__header {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 18px;
}

.usage-page__header > div:first-child > span {
  color: #748096;
  font-size: 9px;
  font-weight: 800;
}

.usage-page h1 {
  margin: 6px 0 0;
  font-size: 20px;
}

.usage-page__header p {
  margin: 7px 0 0;
  color: var(--color-muted);
  font-size: 11px;
}

.usage-range {
  display: inline-grid;
  grid-template-columns: repeat(3, auto);
  padding: 3px;
  background: #edf1f6;
  border-radius: 6px;
}

.usage-range button {
  min-height: 30px;
  padding: 0 11px;
  color: #667085;
  background: transparent;
  border: 0;
  border-radius: 4px;
  font-size: 10px;
  font-weight: 700;
}

.usage-range .usage-range__active {
  color: #255fd6;
  background: #ffffff;
  box-shadow: 0 1px 2px rgb(16 24 40 / 8%);
}

.usage-summary {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin-top: 22px;
}

.usage-summary article {
  min-width: 0;
  padding: 13px 14px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

.usage-summary span,
.usage-summary strong {
  display: block;
}

.usage-summary span {
  color: var(--color-muted);
  font-size: 9px;
}

.usage-summary strong {
  margin-top: 8px;
  font-size: 19px;
}

.usage-table-wrap {
  margin-top: 18px;
  overflow-x: auto;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

.usage-table-wrap table {
  width: 100%;
  min-width: 820px;
  border-collapse: collapse;
}

.usage-table-wrap th,
.usage-table-wrap td {
  padding: 11px 12px;
  border-bottom: 1px solid #edf0f4;
  text-align: left;
  white-space: nowrap;
}

.usage-table-wrap th {
  color: #667085;
  background: #f8fafc;
  font-size: 9px;
  font-weight: 800;
}

.usage-table-wrap td {
  color: #526078;
  font-size: 10px;
}

.usage-table-wrap tbody tr:last-child td {
  border-bottom: 0;
}

.usage-table-wrap td strong {
  color: var(--color-ink);
}

.usage-table-wrap code {
  color: #475467;
  font-size: 9px;
}

.usage-status {
  display: inline-flex;
  padding: 4px 7px;
  color: #17685f;
  background: #e8f5f1;
  border-radius: 5px;
  font-size: 9px;
  font-weight: 700;
}

.usage-status--failed,
.usage-status--cancelled {
  color: #8e2e27;
  background: #fff1ef;
}

.usage-status--running {
  color: #8a5a10;
  background: #fff5da;
}

.usage-duration {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.usage-pagination {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 12px;
  color: var(--color-muted);
  font-size: 9px;
}

.usage-pagination > div {
  display: flex;
  gap: 6px;
}

.usage-pagination button {
  width: 32px;
  height: 32px;
  display: grid;
  place-items: center;
  color: #526078;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.usage-pagination button:disabled {
  opacity: 0.45;
}

.usage-page__state {
  min-height: 210px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 7px;
  color: var(--color-muted);
  font-size: 10px;
}

.usage-page__state strong {
  color: var(--color-ink);
  font-size: 13px;
}

.usage-page__error {
  display: flex;
  align-items: center;
  gap: 7px;
  margin: 16px 0 0;
  padding: 9px 10px;
  color: #8e2e27;
  background: #fff2f0;
  border: 1px solid #efc8c2;
  border-radius: 6px;
  font-size: 10px;
}

@media (max-width: 760px) {
  .usage-page {
    padding: 18px 14px 32px;
  }

  .usage-page__header {
    align-items: flex-start;
    flex-direction: column;
  }

  .usage-summary {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
