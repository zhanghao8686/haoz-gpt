<script setup lang="ts">
import { computed, provide, ref, watch } from 'vue'
import {
  ArrowLeft,
  Bot,
  FlaskConical,
  LoaderCircle,
  RadioTower,
  Rocket,
  Settings2,
  Workflow,
} from '@lucide/vue'
import { useRoute, useRouter } from 'vue-router'
import { apiErrorMessage, apiRequest } from '../api'
import {
  agentContextKey,
  agentEditorPath,
  type AgentDraft,
} from '../views/workbench/agentContext'

const route = useRoute()
const router = useRouter()
const agent = ref<AgentDraft>()
const isLoading = ref(true)
const pageError = ref('')
const isConversationAgent = computed(() => agent.value?.agentType === 'CONVERSATION')
let loadSequence = 0

/**
 * 将错误的 Agent 子路由纠正到对应类型的编辑器。
 *
 * @param currentAgent 当前 Agent
 */
async function ensureCorrectEditor(currentAgent: AgentDraft): Promise<void> {
  const routeSection = route.path.split('/').filter(Boolean).at(-1) ?? ''
  const isSharedRoute = ['publish', 'channels'].includes(routeSection)
  const isMatchingEditor = currentAgent.agentType === 'CONVERSATION'
    ? routeSection === 'conversation'
    : ['settings', 'workflow', 'debug'].includes(routeSection)
  if (!isSharedRoute && !isMatchingEditor) {
    await router.replace(agentEditorPath(currentAgent))
  }
}

/**
 * 查询当前路由对应的 Agent 摘要。
 */
async function refreshAgent(): Promise<void> {
  const agentId = Number(route.params.agentId)
  const requestSequence = ++loadSequence
  const isAgentChange = agent.value !== undefined && agent.value.id !== agentId
  const shouldShowLoading = !agent.value || isAgentChange
  if (isAgentChange) {
    agent.value = undefined
  }
  if (shouldShowLoading) {
    isLoading.value = true
  }
  pageError.value = ''
  try {
    const response = await apiRequest<AgentDraft>(`/api/admin/v1/agents/${agentId}`)
    if (requestSequence === loadSequence) {
      agent.value = response
      await ensureCorrectEditor(response)
    }
  } catch (error) {
    if (requestSequence === loadSequence) {
      if (shouldShowLoading) {
        agent.value = undefined
      }
      pageError.value = apiErrorMessage(error, '无法加载 Agent')
    }
  } finally {
    if (requestSequence === loadSequence) {
      isLoading.value = false
    }
  }
}

provide(agentContextKey, {
  agent,
  refreshAgent,
})

watch(() => route.params.agentId, refreshAgent, { immediate: true })
watch(() => route.name, () => {
  if (agent.value) {
    void ensureCorrectEditor(agent.value)
  }
})
</script>

<template>
  <section
    class="agent-layout"
    :class="{ 'agent-layout--conversation': isConversationAgent }"
  >
    <div v-if="isLoading" class="agent-layout__state" aria-live="polite">
      <LoaderCircle class="spin" :size="20" />
      正在加载 Agent
    </div>

    <div v-else-if="!agent" class="agent-layout__state" role="alert">
      <Bot :size="24" />
      <strong>Agent 不可用</strong>
      <span>{{ pageError }}</span>
      <RouterLink to="/workbench">返回工作台</RouterLink>
    </div>

    <template v-else>
      <header class="agent-layout__header">
        <RouterLink
          class="agent-layout__back"
          to="/workbench"
          title="返回工作台"
          aria-label="返回工作台"
        >
          <ArrowLeft :size="17" />
        </RouterLink>
        <span class="agent-layout__icon"><Bot :size="18" /></span>
        <div>
          <strong>{{ agent.name }}</strong>
          <small>
            {{ isConversationAgent ? '对话 Agent' : '工作流 Agent' }}
            · 草稿 v{{ agent.draftVersion }}
          </small>
        </div>
        <RouterLink
          class="agent-layout__channel-link"
          :to="`/workbench/agents/${agent.id}/channels`"
          title="渠道管理"
          aria-label="渠道管理"
          data-testid="agent-nav-channels"
        >
          <RadioTower :size="16" />
        </RouterLink>
      </header>

      <nav
        v-if="!isConversationAgent"
        class="agent-layout__nav"
        aria-label="Agent 生命周期"
      >
        <RouterLink
          :to="`/workbench/agents/${agent.id}/settings`"
          data-testid="agent-nav-settings"
        >
          <Settings2 :size="15" />
          基础配置
        </RouterLink>
        <RouterLink
          :to="`/workbench/agents/${agent.id}/workflow`"
          data-testid="agent-nav-workflow"
        >
          <Workflow :size="15" />
          工作流
        </RouterLink>
        <RouterLink
          :to="`/workbench/agents/${agent.id}/debug`"
          data-testid="agent-nav-debug"
        >
          <FlaskConical :size="15" />
          预览调试
        </RouterLink>
        <RouterLink
          :to="`/workbench/agents/${agent.id}/publish`"
          data-testid="agent-nav-publish"
        >
          <Rocket :size="15" />
          发布管理
        </RouterLink>
      </nav>

      <main class="agent-layout__content">
        <RouterView />
      </main>
    </template>
  </section>
</template>

<style scoped>
.agent-layout {
  width: 100%;
  height: 100%;
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-columns: 190px minmax(0, 1fr);
  grid-template-rows: 64px minmax(0, 1fr);
  overflow: hidden;
  background: #f7f9fc;
}

.agent-layout__header {
  grid-column: 1 / -1;
  min-width: 0;
  display: grid;
  grid-template-columns: 34px 36px minmax(0, 1fr) 34px;
  align-items: center;
  gap: 9px;
  padding: 0 16px;
  background: #ffffff;
  border-bottom: 1px solid var(--color-line);
}

.agent-layout__channel-link {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  color: #596579;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.agent-layout__channel-link.router-link-active {
  color: var(--color-accent-strong);
  background: var(--color-accent-soft);
}

.agent-layout__back,
.agent-layout__icon {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  border-radius: 6px;
}

.agent-layout__back {
  color: #596579;
  border: 1px solid var(--color-line);
}

.agent-layout__icon {
  color: #17685f;
  background: #e3f4f0;
  border: 1px solid #c9e8e1;
}

.agent-layout__header strong,
.agent-layout__header small {
  display: block;
}

.agent-layout__header strong {
  color: var(--color-ink);
  font-size: 13px;
}

.agent-layout__header small {
  margin-top: 3px;
  color: var(--color-subtle);
  font-size: 9px;
}

.agent-layout__nav {
  min-height: 0;
  display: grid;
  align-content: start;
  gap: 4px;
  padding: 14px 10px;
  background: #ffffff;
  border-right: 1px solid var(--color-line);
}

.agent-layout__nav a {
  min-height: 38px;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 10px;
  color: #667085;
  border-radius: 6px;
  font-size: 10px;
  font-weight: 700;
  text-decoration: none;
}

.agent-layout__nav a.router-link-active {
  color: #255fd6;
  background: #eef3ff;
}

.agent-layout__content {
  min-width: 0;
  min-height: 0;
  overflow: hidden;
}

.agent-layout--conversation {
  grid-template-columns: minmax(0, 1fr);
}

.agent-layout--conversation .agent-layout__content {
  grid-column: 1;
}

.agent-layout__state {
  grid-column: 1 / -1;
  grid-row: 1 / -1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 24px;
  color: var(--color-muted);
  text-align: center;
  font-size: 11px;
}

.agent-layout__state strong {
  color: var(--color-ink);
  font-size: 15px;
}

.agent-layout__state a {
  margin-top: 4px;
  color: var(--color-accent-strong);
  font-weight: 700;
}

@media (max-width: 760px) {
  .agent-layout {
    grid-template-columns: 1fr;
    grid-template-rows: 58px 48px minmax(0, 1fr);
  }

  .agent-layout__header {
    grid-column: 1;
  }

  .agent-layout__nav {
    grid-row: 2;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    padding: 5px 8px;
    border-right: 0;
    border-bottom: 1px solid var(--color-line);
  }

  .agent-layout__nav a {
    min-width: 0;
    justify-content: center;
    padding: 0 5px;
    font-size: 9px;
  }

  .agent-layout__content {
    grid-row: 3;
  }
}

@media (max-width: 480px) {
  .agent-layout__nav a {
    font-size: 0;
  }

  .agent-layout__nav a svg {
    width: 17px;
    height: 17px;
  }
}
</style>
