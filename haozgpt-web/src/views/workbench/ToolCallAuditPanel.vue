<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  ChevronLeft,
  ChevronRight,
  CircleAlert,
  LoaderCircle,
  RefreshCw,
  ShieldCheck,
} from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../api'

interface ToolCallAudit {
  id: number
  runId: number
  agentId: number
  agentName: string
  conversationId?: number
  toolId: number
  toolName: string
  requestId?: string
  traceId?: string
  callStatus: string
  confirmationStatus?: string
  securityStatus: string
  riskLevel: string
  httpStatus?: number
  requestSummary?: string
  responseSummary?: string
  errorSummary?: string
  durationMs?: number
  createdAt?: string
}

interface ToolCallAuditPage {
  items: ToolCallAudit[]
  total: number
}

const items = ref<ToolCallAudit[]>([])
const page = ref(1)
const size = 20
const total = ref(0)
const callStatus = ref('')
const securityStatus = ref('')
const httpStatus = ref('')
const agentId = ref('')
const toolId = ref('')
const conversationId = ref('')
const isLoading = ref(true)
const errorMessage = ref('')

const totalPages = computed(() => Math.ceil(total.value / size))

/**
 * 查询工具调用审计分页。
 */
async function loadAudit(): Promise<void> {
  isLoading.value = true
  errorMessage.value = ''
  try {
    const query = new URLSearchParams({
      page: String(page.value),
      size: String(size),
    })
    const filters = {
      callStatus: callStatus.value,
      securityStatus: securityStatus.value,
      httpStatus: httpStatus.value,
      agentId: agentId.value,
      toolId: toolId.value,
      conversationId: conversationId.value,
    }
    Object.entries(filters).forEach(([name, value]) => {
      if (value.trim()) {
        query.set(name, value.trim())
      }
    })
    const response = await apiRequest<ToolCallAuditPage>(
      `/api/admin/v1/tool-calls?${query}`,
    )
    items.value = response.items
    total.value = response.total
  } catch (error) {
    errorMessage.value = apiErrorMessage(error, '无法加载工具调用审计')
  } finally {
    isLoading.value = false
  }
}

/**
 * 从第一页应用筛选条件。
 */
async function applyFilters(): Promise<void> {
  page.value = 1
  await loadAudit()
}

/**
 * 切换审计分页。
 *
 * @param targetPage 目标页码
 */
async function goToPage(targetPage: number): Promise<void> {
  if (targetPage < 1 || targetPage > totalPages.value || targetPage === page.value) {
    return
  }
  page.value = targetPage
  await loadAudit()
}

/**
 * 格式化审计耗时。
 *
 * @param durationMs 毫秒耗时
 * @return 可读耗时
 */
function duration(durationMs?: number): string {
  if (durationMs === undefined) {
    return ''
  }
  return durationMs >= 1000
    ? `${(durationMs / 1000).toFixed(1)} s`
    : `${durationMs} ms`
}

/**
 * 格式化创建时间。
 *
 * @param value ISO 时间
 * @return 本地时间
 */
function formatDateTime(value?: string): string {
  return value
    ? new Intl.DateTimeFormat('zh-CN', {
        dateStyle: 'short',
        timeStyle: 'short',
      }).format(new Date(value))
    : ''
}

onMounted(loadAudit)
</script>

<template>
  <section class="tool-audit">
    <div class="tool-audit__filters">
      <select v-model="callStatus" name="toolCallStatus" @change="applyFilters">
        <option value="">全部调用状态</option>
        <option value="PENDING">等待中</option>
        <option value="RUNNING">运行中</option>
        <option value="SUCCEEDED">成功</option>
        <option value="FAILED">失败</option>
        <option value="REJECTED">已拒绝</option>
        <option value="BLOCKED">已阻断</option>
      </select>
      <select v-model="securityStatus" name="toolSecurityStatus" @change="applyFilters">
        <option value="">全部安全状态</option>
        <option value="PASSED">已放行</option>
        <option value="BLOCKED">已阻断</option>
      </select>
      <input v-model="agentId" type="number" min="1" placeholder="Agent ID" />
      <input v-model="toolId" type="number" min="1" placeholder="工具 ID" />
      <input v-model="conversationId" type="number" min="1" placeholder="会话 ID" />
      <input v-model="httpStatus" type="number" min="100" max="599" placeholder="HTTP 状态" />
      <button type="button" title="应用筛选" aria-label="应用筛选" @click="applyFilters">
        <RefreshCw :size="14" />
      </button>
    </div>

    <div v-if="isLoading" class="tool-audit__state" aria-live="polite">
      <LoaderCircle class="spin" :size="19" />
      正在加载工具调用审计
    </div>
    <div v-else-if="errorMessage" class="tool-audit__state" role="alert">
      <CircleAlert :size="19" />
      {{ errorMessage }}
    </div>
    <div v-else-if="!items.length" class="tool-audit__state">
      <ShieldCheck :size="22" />
      当前筛选条件下没有工具调用记录
    </div>
    <div v-else class="tool-audit__list">
      <article v-for="item in items" :key="item.id">
        <header>
          <div>
            <strong>{{ item.toolName }}</strong>
            <span>{{ item.agentName }} · 运行 #{{ item.runId }}</span>
          </div>
          <div class="tool-audit__badges">
            <span :class="`status status--${item.callStatus.toLowerCase()}`">
              {{ item.callStatus }}
            </span>
            <span>{{ item.securityStatus }}</span>
            <span v-if="item.httpStatus">HTTP {{ item.httpStatus }}</span>
            <span v-if="item.durationMs !== undefined">{{ duration(item.durationMs) }}</span>
          </div>
        </header>
        <dl>
          <dt>Request ID</dt>
          <dd>{{ item.requestId || '-' }}</dd>
          <dt>Trace ID</dt>
          <dd>{{ item.traceId || '-' }}</dd>
          <dt>确认状态</dt>
          <dd>{{ item.confirmationStatus || '-' }}</dd>
          <dt>风险等级</dt>
          <dd>{{ item.riskLevel }}</dd>
          <dt v-if="item.createdAt">创建时间</dt>
          <dd v-if="item.createdAt">{{ formatDateTime(item.createdAt) }}</dd>
        </dl>
        <details v-if="item.requestSummary || item.responseSummary || item.errorSummary">
          <summary>查看脱敏摘要</summary>
          <strong v-if="item.requestSummary">请求摘要</strong>
          <pre v-if="item.requestSummary">{{ item.requestSummary }}</pre>
          <strong v-if="item.responseSummary">响应摘要</strong>
          <pre v-if="item.responseSummary">{{ item.responseSummary }}</pre>
          <p v-if="item.errorSummary">{{ item.errorSummary }}</p>
        </details>
      </article>
    </div>

    <footer v-if="totalPages > 1">
      <button
        type="button"
        title="上一页"
        aria-label="上一页"
        :disabled="page <= 1"
        @click="goToPage(page - 1)"
      >
        <ChevronLeft :size="14" />
      </button>
      <span>第 {{ page }} / {{ totalPages }} 页 · 共 {{ total }} 条</span>
      <button
        type="button"
        title="下一页"
        aria-label="下一页"
        :disabled="page >= totalPages"
        @click="goToPage(page + 1)"
      >
        <ChevronRight :size="14" />
      </button>
    </footer>
  </section>
</template>

<style scoped>
.tool-audit {
  min-width: 0;
}

.tool-audit__filters {
  display: grid;
  grid-template-columns: repeat(2, minmax(130px, 1fr)) repeat(4, minmax(90px, 0.7fr)) 34px;
  gap: 7px;
  padding: 14px 18px;
  background: #ffffff;
  border-bottom: 1px solid var(--color-line);
}

.tool-audit__filters input,
.tool-audit__filters select {
  min-width: 0;
  height: 34px;
  padding: 0 8px;
  color: #4f5b6d;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 5px;
  font-size: 9px;
}

.tool-audit__filters button,
.tool-audit footer button {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  color: #536074;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 5px;
}

.tool-audit__state {
  min-height: 260px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--color-muted);
  font-size: 10px;
}

.tool-audit__list {
  display: grid;
  gap: 8px;
  padding: 14px 18px;
}

.tool-audit__list article {
  padding: 13px 14px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.tool-audit__list article > header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.tool-audit__list header strong,
.tool-audit__list header span {
  display: block;
}

.tool-audit__list header strong {
  color: var(--color-ink);
  font-size: 11px;
}

.tool-audit__list header span {
  margin-top: 3px;
  color: var(--color-muted);
  font-size: 8px;
}

.tool-audit__badges {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 5px;
}

.tool-audit__badges span {
  padding: 3px 5px;
  color: #5f6b7c;
  background: #f0f3f7;
  border-radius: 4px;
  font-size: 7px;
  font-weight: 750;
}

.tool-audit__badges .status--succeeded {
  color: #17685f;
  background: #e2f3ef;
}

.tool-audit__badges .status--failed,
.tool-audit__badges .status--blocked {
  color: #963b35;
  background: #fff0ee;
}

.tool-audit dl {
  display: grid;
  grid-template-columns: 80px minmax(0, 1fr) 80px minmax(0, 1fr);
  gap: 5px 10px;
  margin: 11px 0 0;
  font-size: 8px;
}

.tool-audit dt {
  color: #7b8797;
}

.tool-audit dd {
  min-width: 0;
  margin: 0;
  overflow-wrap: anywhere;
  color: #455164;
}

.tool-audit details {
  margin-top: 10px;
  padding-top: 9px;
  border-top: 1px solid var(--color-line-soft);
  color: #596679;
  font-size: 8px;
}

.tool-audit details strong {
  display: block;
  margin-top: 8px;
}

.tool-audit pre {
  max-height: 160px;
  overflow: auto;
  margin: 4px 0 0;
  padding: 8px;
  background: #f7f9fc;
  white-space: pre-wrap;
}

.tool-audit footer {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  padding: 0 18px 18px;
  color: var(--color-muted);
  font-size: 8px;
}

.tool-audit footer button:disabled {
  opacity: 0.45;
}

@media (max-width: 900px) {
  .tool-audit__filters {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .tool-audit dl {
    grid-template-columns: 70px minmax(0, 1fr);
  }
}
</style>
