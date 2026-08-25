<script setup lang="ts">
import { onMounted, ref } from 'vue'
import {
  Archive,
  Bot,
  Braces,
  ChevronLeft,
  ChevronRight,
  ExternalLink,
  LoaderCircle,
  Power,
  PowerOff,
  Plus,
  RadioTower,
  Search,
  Settings2,
  Wrench,
} from '@lucide/vue'
import { ApiError, apiErrorMessage, apiRequest } from '../../api'
import {
  agentEditorPath,
  type AgentType,
} from './agentContext'

interface AgentSummary {
  id: number
  name: string
  description?: string
  status: string
  enabled: boolean
  agentType: AgentType
  draftVersion: number
  updatedAt?: string
}

interface PublicationSummary {
  id: number
  agentId: number
  versionNo: number
  status: string
  publishedAt?: string
}

interface AgentListItem extends AgentSummary {
  publication?: PublicationSummary
}

interface AgentPage {
  page: number
  size: number
  total: number
  totalPages: number
  items: AgentSummary[]
}

const agents = ref<AgentListItem[]>([])
const searchQuery = ref('')
const typeFilter = ref<'ALL' | AgentType>('ALL')
const enabledFilter = ref('')
const statusFilter = ref('')
const currentPage = ref(1)
const pageSize = 20
const total = ref(0)
const totalPages = ref(0)
const isLoading = ref(true)
const archivingId = ref<number>()
const togglingId = ref<number>()
const pageError = ref('')

/**
 * 查询 Agent 列表及各自当前发布状态。
 */
async function loadAgents(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    const query = new URLSearchParams({
      page: String(currentPage.value),
      size: String(pageSize),
    })
    const keyword = searchQuery.value.trim()
    if (keyword) {
      query.set('keyword', keyword)
    }
    if (typeFilter.value !== 'ALL') {
      query.set('agentType', typeFilter.value)
    }
    if (enabledFilter.value) {
      query.set('enabled', enabledFilter.value)
    }
    if (statusFilter.value) {
      query.set('status', statusFilter.value)
    }
    const page = await apiRequest<AgentPage>(`/api/admin/v1/agents?${query}`)
    currentPage.value = page.page
    total.value = page.total
    totalPages.value = page.totalPages
    agents.value = await Promise.all(page.items.map(async agent => {
      try {
        const publication = await apiRequest<PublicationSummary>(
          `/api/admin/v1/agents/${agent.id}/publication`,
        )
        return { ...agent, publication }
      } catch (error) {
        if (error instanceof ApiError && error.status === 404) {
          return agent
        }
        throw error
      }
    }))
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载 Agent 列表')
  } finally {
    isLoading.value = false
  }
}

/**
 * 从第一页应用当前查询条件。
 */
async function applyFilters(): Promise<void> {
  currentPage.value = 1
  await loadAgents()
}

/**
 * 更新 Agent 类型筛选。
 *
 * @param value Agent 类型
 */
async function selectType(value: 'ALL' | AgentType): Promise<void> {
  typeFilter.value = value
  await applyFilters()
}

/**
 * 切换 Agent 是否允许创建新运行。
 *
 * @param agent Agent 列表项
 */
async function toggleAgent(agent: AgentListItem): Promise<void> {
  if (
    togglingId.value !== undefined
    || (agent.enabled && !confirm(`停用 Agent“${agent.name}”？新的调试和对话请求将被拒绝。`))
  ) {
    return
  }
  togglingId.value = agent.id
  pageError.value = ''
  try {
    await apiRequest<AgentSummary>(`/api/admin/v1/agents/${agent.id}/enabled`, {
      method: 'PUT',
      body: JSON.stringify({ enabled: !agent.enabled }),
    })
    agent.enabled = !agent.enabled
  } catch (error) {
    pageError.value = apiErrorMessage(error, agent.enabled ? '停用 Agent 失败' : '启用 Agent 失败')
  } finally {
    togglingId.value = undefined
  }
}

/**
 * 跳转到指定分页。
 *
 * @param page 目标页码
 */
async function goToPage(page: number): Promise<void> {
  if (page < 1 || page > totalPages.value || page === currentPage.value) {
    return
  }
  currentPage.value = page
  await loadAgents()
}

/**
 * 归档一个已下线的 Agent。
 *
 * @param agent Agent 列表项
 */
async function archiveAgent(agent: AgentListItem): Promise<void> {
  if (agent.publication || archivingId.value !== undefined || !confirm(
    `归档 Agent“${agent.name}”？草稿将从默认列表隐藏，运行和发布历史会保留。`,
  )) {
    return
  }
  archivingId.value = agent.id
  pageError.value = ''
  try {
    await apiRequest<void>(`/api/admin/v1/agents/${agent.id}`, {
      method: 'DELETE',
    })
    await loadAgents()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '归档 Agent 失败')
  } finally {
    archivingId.value = undefined
  }
}

/**
 * 将更新时间转换为本地展示文本。
 *
 * @param value ISO 时间
 * @return 本地时间
 */
function formatDateTime(value: string): string {
  return new Intl.DateTimeFormat('zh-CN', {
    dateStyle: 'short',
    timeStyle: 'short',
  }).format(new Date(value))
}

onMounted(loadAgents)
</script>

<template>
  <section class="workbench-home">
    <header class="workbench-home__header">
      <div>
        <span>AGENT WORKBENCH</span>
        <h1>工作台</h1>
        <p>创建、配置和发布 Agent。正式使用请前往门户。</p>
      </div>
      <div class="workbench-home__actions">
        <RouterLink to="/workbench/tools"><Wrench :size="15" />工具</RouterLink>
        <RouterLink to="/workbench/skills"><Braces :size="15" />技能</RouterLink>
        <RouterLink class="primary" to="/workbench/agents/new">
          <Plus :size="16" />
          创建 Agent
        </RouterLink>
      </div>
    </header>

    <div class="workbench-home__toolbar">
      <form data-testid="agent-search-form" @submit.prevent="applyFilters">
        <label>
        <Search :size="15" />
        <input v-model="searchQuery" type="search" placeholder="搜索 Agent" aria-label="搜索 Agent" />
        </label>
      </form>
      <div class="workbench-home__filters" aria-label="Agent 类型筛选">
        <button
          type="button"
          data-testid="agent-filter-all"
          :class="{ active: typeFilter === 'ALL' }"
          @click="selectType('ALL')"
        >
          全部
        </button>
        <button
          type="button"
          data-testid="agent-filter-conversation"
          :class="{ active: typeFilter === 'CONVERSATION' }"
          @click="selectType('CONVERSATION')"
        >
          对话
        </button>
        <button
          type="button"
          data-testid="agent-filter-workflow"
          :class="{ active: typeFilter === 'WORKFLOW' }"
          @click="selectType('WORKFLOW')"
        >
          工作流
        </button>
      </div>
      <select
        v-model="enabledFilter"
        name="agentEnabledFilter"
        aria-label="Agent 启停筛选"
        @change="applyFilters"
      >
        <option value="">全部启停状态</option>
        <option value="true">已启用</option>
        <option value="false">已停用</option>
      </select>
      <select
        v-model="statusFilter"
        name="agentStatusFilter"
        aria-label="Agent 状态筛选"
        @change="applyFilters"
      >
        <option value="">未归档</option>
        <option value="DRAFT">草稿</option>
        <option value="ARCHIVED">已归档</option>
      </select>
      <span>{{ total }} 个 Agent</span>
    </div>

    <div v-if="isLoading" class="workbench-home__state" aria-live="polite">
      <LoaderCircle class="spin" :size="20" />
      正在加载 Agent
    </div>

    <div v-else-if="!agents.length" class="workbench-home__state">
      <Bot :size="25" />
      <strong>{{ searchQuery ? '没有匹配的 Agent' : '还没有 Agent' }}</strong>
      <RouterLink v-if="!searchQuery" to="/workbench/agents/new">创建第一个 Agent</RouterLink>
    </div>

    <div v-else class="agent-list" aria-label="Agent 列表">
      <article v-for="agent in agents" :key="agent.id">
        <span class="agent-list__icon"><Bot :size="19" /></span>
        <div class="agent-list__body">
          <div>
            <h2>{{ agent.name }}</h2>
            <span class="agent-type">
              {{ agent.agentType === 'CONVERSATION' ? '对话 Agent' : '工作流 Agent' }}
            </span>
            <span v-if="agent.publication" class="status status--online">
              线上 v{{ agent.publication.versionNo }}
            </span>
            <span v-else class="status">未发布</span>
            <span v-if="!agent.enabled" class="status status--disabled">已停用</span>
          </div>
          <p>{{ agent.description || '尚未填写 Agent 说明' }}</p>
          <small>
            草稿 v{{ agent.draftVersion }}
            <template v-if="agent.updatedAt"> · 更新于 {{ formatDateTime(agent.updatedAt) }}</template>
          </small>
        </div>
        <div class="agent-list__actions">
          <button
            type="button"
            :data-testid="`toggle-agent-${agent.id}`"
            :title="agent.enabled ? '停用 Agent' : '启用 Agent'"
            :aria-label="agent.enabled ? `停用 ${agent.name}` : `启用 ${agent.name}`"
            :disabled="togglingId !== undefined"
            @click="toggleAgent(agent)"
          >
            <LoaderCircle v-if="togglingId === agent.id" class="spin" :size="15" />
            <PowerOff v-else-if="agent.enabled" :size="15" />
            <Power v-else :size="15" />
          </button>
          <RouterLink
            v-if="agent.publication"
            :to="`/portal`"
            title="在门户使用"
            aria-label="在门户使用"
          >
            <ExternalLink :size="15" />
          </RouterLink>
          <RouterLink
            :to="agentEditorPath(agent)"
            title="配置 Agent"
            :aria-label="`配置 Agent ${agent.name}`"
          >
            <Settings2 :size="15" />
          </RouterLink>
          <RouterLink
            :to="`/workbench/agents/${agent.id}/channels`"
            title="渠道管理"
            :aria-label="`管理 ${agent.name} 的渠道`"
          >
            <RadioTower :size="15" />
          </RouterLink>
          <button
            type="button"
            :data-testid="`archive-agent-${agent.id}`"
            :title="agent.publication ? '请先下线当前发布版本' : '归档 Agent'"
            :aria-label="agent.publication ? `请先下线 ${agent.name}` : `归档 ${agent.name}`"
            :disabled="Boolean(agent.publication) || archivingId !== undefined"
            @click="archiveAgent(agent)"
          >
            <LoaderCircle
              v-if="archivingId === agent.id"
              class="spin"
              :size="15"
            />
            <Archive v-else :size="15" />
          </button>
        </div>
      </article>
    </div>

    <nav v-if="totalPages > 1" class="workbench-home__pagination" aria-label="Agent 分页">
      <button
        type="button"
        data-testid="agent-previous-page"
        title="上一页"
        aria-label="上一页"
        :disabled="currentPage <= 1 || isLoading"
        @click="goToPage(currentPage - 1)"
      >
        <ChevronLeft :size="15" />
      </button>
      <span>第 {{ currentPage }} / {{ totalPages }} 页</span>
      <button
        type="button"
        data-testid="agent-next-page"
        title="下一页"
        aria-label="下一页"
        :disabled="currentPage >= totalPages || isLoading"
        @click="goToPage(currentPage + 1)"
      >
        <ChevronRight :size="15" />
      </button>
    </nav>

    <p v-if="pageError" class="workbench-home__error" role="alert">{{ pageError }}</p>
  </section>
</template>

<style scoped>
.workbench-home {
  height: 100%;
  overflow: auto;
  padding: 30px 34px 48px;
}

.workbench-home__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 28px;
  padding-bottom: 22px;
  border-bottom: 1px solid var(--color-line);
}

.workbench-home__header span {
  color: var(--color-accent-strong);
  font-size: 9px;
  font-weight: 800;
}

.workbench-home__header h1 {
  margin: 5px 0 0;
  color: var(--color-ink);
  font-size: 24px;
}

.workbench-home__header p {
  margin: 7px 0 0;
  color: var(--color-muted);
  font-size: 11px;
}

.workbench-home__actions {
  display: flex;
  align-items: center;
  gap: 7px;
}

.workbench-home__actions a {
  min-height: 35px;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 0 11px;
  color: #4f5b6d;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
  font-size: 10px;
  font-weight: 700;
  text-decoration: none;
}

.workbench-home__actions a.primary {
  color: #ffffff;
  background: var(--color-accent-strong);
  border-color: var(--color-accent-strong);
}

.workbench-home__toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  padding: 18px 0 12px;
}

.workbench-home__toolbar form {
  width: min(320px, 100%);
}

.workbench-home__toolbar label {
  width: min(320px, 100%);
  height: 36px;
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 0 10px;
  color: #778293;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.workbench-home__toolbar select {
  min-height: 36px;
  padding: 0 9px;
  color: #5e6a7b;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
  font-size: 9px;
}

.workbench-home__toolbar input {
  min-width: 0;
  flex: 1;
  border: 0;
  font-size: 11px;
}

.workbench-home__toolbar > span {
  color: var(--color-subtle);
  font-size: 10px;
}

.workbench-home__filters {
  display: flex;
  align-items: center;
  padding: 3px;
  background: #eef1f5;
  border-radius: 6px;
}

.workbench-home__filters button {
  min-height: 28px;
  padding: 0 10px;
  color: #687487;
  background: transparent;
  border: 0;
  border-radius: 4px;
  font-size: 9px;
}

.workbench-home__filters button.active {
  color: #244f9f;
  background: #ffffff;
  box-shadow: 0 1px 2px rgb(16 24 40 / 8%);
}

.agent-list {
  display: grid;
  gap: 8px;
}

.agent-list article {
  min-width: 0;
  display: grid;
  grid-template-columns: 42px minmax(0, 1fr) auto;
  align-items: center;
  gap: 13px;
  padding: 14px 15px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

.agent-list__icon {
  width: 42px;
  height: 42px;
  display: grid;
  place-items: center;
  color: #17685f;
  background: #e3f4f0;
  border: 1px solid #c9e8e1;
  border-radius: 7px;
}

.agent-list__body,
.agent-list__body > div {
  min-width: 0;
}

.agent-list__body > div {
  display: flex;
  align-items: center;
  gap: 9px;
}

.agent-list h2 {
  margin: 0;
  overflow: hidden;
  color: var(--color-ink);
  font-size: 13px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.status {
  flex: 0 0 auto;
  padding: 2px 5px;
  color: #7a8595;
  background: #f1f3f6;
  border-radius: 4px;
  font-size: 8px;
  font-weight: 750;
}

.agent-type {
  flex: 0 0 auto;
  padding: 2px 5px;
  color: #315d9d;
  background: #edf3ff;
  border-radius: 4px;
  font-size: 8px;
  font-weight: 750;
}

.status--online {
  color: #17685f;
  background: #e2f3ef;
}

.status--disabled {
  color: #9a4a43;
  background: #fff0ee;
}

.agent-list p {
  margin: 4px 0 0;
  overflow: hidden;
  color: var(--color-muted);
  font-size: 10px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.agent-list small {
  display: block;
  margin-top: 4px;
  color: var(--color-subtle);
  font-size: 8px;
}

.agent-list__actions {
  display: flex;
  gap: 5px;
}

.agent-list__actions a,
.agent-list__actions button {
  width: 32px;
  height: 32px;
  display: grid;
  place-items: center;
  color: #687487;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 5px;
}

.agent-list__actions button {
  color: #9a4a43;
}

.agent-list__actions button:disabled {
  color: #a8afba;
  background: #f3f5f7;
}

.workbench-home__state {
  min-height: 260px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 9px;
  color: var(--color-muted);
  font-size: 11px;
}

.workbench-home__state strong {
  color: var(--color-ink);
}

.workbench-home__state a {
  color: var(--color-accent-strong);
}

.workbench-home__error {
  color: var(--color-danger);
  font-size: 10px;
}

.workbench-home__pagination {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  padding-top: 14px;
  color: var(--color-muted);
  font-size: 9px;
}

.workbench-home__pagination button {
  width: 30px;
  height: 30px;
  display: grid;
  place-items: center;
  color: #596679;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 5px;
}

.workbench-home__pagination button:disabled {
  opacity: 0.45;
}

@media (max-width: 760px) {
  .workbench-home {
    padding: 24px 16px 36px;
  }

  .workbench-home__header {
    display: grid;
  }

  .workbench-home__actions {
    flex-wrap: wrap;
  }

  .workbench-home__toolbar {
    align-items: stretch;
    flex-direction: column;
    gap: 8px;
  }

  .workbench-home__toolbar select {
    width: 100%;
  }

  .workbench-home__filters {
    align-self: flex-start;
  }

  .agent-list article {
    grid-template-columns: 38px minmax(0, 1fr);
  }

  .agent-list__actions {
    grid-column: 1 / -1;
    justify-content: flex-end;
  }
}
</style>
