<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  Archive,
  Bot,
  Braces,
  ExternalLink,
  LoaderCircle,
  Plus,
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

const agents = ref<AgentListItem[]>([])
const searchQuery = ref('')
const typeFilter = ref<'ALL' | AgentType>('ALL')
const isLoading = ref(true)
const archivingId = ref<number>()
const pageError = ref('')

const filteredAgents = computed(() => {
  const query = searchQuery.value.trim().toLocaleLowerCase()
  return agents.value.filter(agent => {
    const matchesType = typeFilter.value === 'ALL' || agent.agentType === typeFilter.value
    const matchesQuery = !query
      || agent.name.toLocaleLowerCase().includes(query)
      || agent.description?.toLocaleLowerCase().includes(query)
    return matchesType && matchesQuery
  })
})

/**
 * 查询 Agent 列表及各自当前发布状态。
 */
async function loadAgents(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    const drafts = await apiRequest<AgentSummary[]>('/api/admin/v1/agents')
    agents.value = await Promise.all(drafts.map(async agent => {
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
      <label>
        <Search :size="15" />
        <input v-model="searchQuery" type="search" placeholder="搜索 Agent" aria-label="搜索 Agent" />
      </label>
      <div class="workbench-home__filters" aria-label="Agent 类型筛选">
        <button
          type="button"
          data-testid="agent-filter-all"
          :class="{ active: typeFilter === 'ALL' }"
          @click="typeFilter = 'ALL'"
        >
          全部
        </button>
        <button
          type="button"
          data-testid="agent-filter-conversation"
          :class="{ active: typeFilter === 'CONVERSATION' }"
          @click="typeFilter = 'CONVERSATION'"
        >
          对话
        </button>
        <button
          type="button"
          data-testid="agent-filter-workflow"
          :class="{ active: typeFilter === 'WORKFLOW' }"
          @click="typeFilter = 'WORKFLOW'"
        >
          工作流
        </button>
      </div>
      <span>{{ filteredAgents.length }} 个 Agent</span>
    </div>

    <div v-if="isLoading" class="workbench-home__state" aria-live="polite">
      <LoaderCircle class="spin" :size="20" />
      正在加载 Agent
    </div>

    <div v-else-if="!filteredAgents.length" class="workbench-home__state">
      <Bot :size="25" />
      <strong>{{ searchQuery ? '没有匹配的 Agent' : '还没有 Agent' }}</strong>
      <RouterLink v-if="!searchQuery" to="/workbench/agents/new">创建第一个 Agent</RouterLink>
    </div>

    <div v-else class="agent-list" aria-label="Agent 列表">
      <article v-for="agent in filteredAgents" :key="agent.id">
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
          </div>
          <p>{{ agent.description || '尚未填写 Agent 说明' }}</p>
          <small>
            草稿 v{{ agent.draftVersion }}
            <template v-if="agent.updatedAt"> · 更新于 {{ formatDateTime(agent.updatedAt) }}</template>
          </small>
        </div>
        <div class="agent-list__actions">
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
