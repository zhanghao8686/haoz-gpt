<script setup lang="ts">
import { onMounted, ref } from 'vue'
import {
  ArrowRight,
  Bot,
  LoaderCircle,
  MessageSquarePlus,
  PackageOpen,
} from '@lucide/vue'
import { useRouter } from 'vue-router'
import { apiErrorMessage, apiRequest } from '../../api'

interface PublishedAgent {
  id: number
  agentId: number
  name: string
  description?: string
  versionNo: number
  status: string
  publishedAt?: string
}

interface ConversationSummary {
  id: number
}

const router = useRouter()
const agents = ref<PublishedAgent[]>([])
const isLoading = ref(true)
const creatingAgentId = ref<number>()
const pageError = ref('')

/**
 * 查询可用于门户的已发布 Agent。
 */
async function loadAgents(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    agents.value = await apiRequest<PublishedAgent[]>('/api/admin/v1/portal/agents')
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载已发布 Agent')
  } finally {
    isLoading.value = false
  }
}

/**
 * 为选中的 Agent 创建固定发布版本会话。
 *
 * @param agentId Agent 主键
 */
async function createConversation(agentId: number): Promise<void> {
  if (creatingAgentId.value !== undefined) {
    return
  }
  creatingAgentId.value = agentId
  pageError.value = ''
  try {
    const conversation = await apiRequest<ConversationSummary>(
      '/api/admin/v1/portal/conversations',
      {
        method: 'POST',
        body: JSON.stringify({ agentId }),
      },
    )
    await router.push(`/portal/chats/${conversation.id}`)
  } catch (error) {
    pageError.value = apiErrorMessage(error, '新建对话失败')
  } finally {
    creatingAgentId.value = undefined
  }
}

onMounted(loadAgents)
</script>

<template>
  <section class="portal-home">
    <header class="portal-home__header">
      <div>
        <span class="portal-home__eyebrow">已发布应用</span>
        <h1>开始一段新对话</h1>
        <p>选择一个已发布的 Agent。模型、知识库和工作流由发布版本决定。</p>
      </div>
      <MessageSquarePlus :size="30" />
    </header>

    <div v-if="isLoading" class="portal-home__state" aria-live="polite">
      <LoaderCircle class="spin" :size="20" />
      正在加载应用
    </div>

    <div v-else-if="!agents.length" class="portal-home__state portal-home__state--empty">
      <PackageOpen :size="28" />
      <strong>还没有已发布的 Agent</strong>
      <span>先在工作台完成 Agent 配置、调试和发布。</span>
      <RouterLink to="/workbench">
        前往工作台
        <ArrowRight :size="15" />
      </RouterLink>
    </div>

    <div v-else class="portal-agent-list" aria-label="已发布 Agent">
      <article v-for="agent in agents" :key="agent.agentId" class="portal-agent">
        <span class="portal-agent__icon"><Bot :size="20" /></span>
        <div class="portal-agent__body">
          <div class="portal-agent__title">
            <h2>{{ agent.name }}</h2>
            <span>发布版本 v{{ agent.versionNo }}</span>
          </div>
          <p>{{ agent.description || '尚未填写应用说明' }}</p>
        </div>
        <button
          type="button"
          :data-testid="`create-conversation-${agent.agentId}`"
          :disabled="creatingAgentId !== undefined"
          @click="createConversation(agent.agentId)"
        >
          <LoaderCircle
            v-if="creatingAgentId === agent.agentId"
            class="spin"
            :size="16"
          />
          <MessageSquarePlus v-else :size="16" />
          新建对话
        </button>
      </article>
    </div>

    <p v-if="pageError" class="portal-home__error" role="alert">{{ pageError }}</p>
  </section>
</template>

<style scoped>
.portal-home {
  width: min(920px, 100%);
  margin: 0 auto;
  padding: 56px 42px;
}

.portal-home__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 32px;
  padding-bottom: 26px;
  border-bottom: 1px solid var(--color-line);
}

.portal-home__header > svg {
  flex: 0 0 auto;
  color: var(--color-accent-strong);
}

.portal-home__eyebrow {
  color: var(--color-accent-strong);
  font-size: 11px;
  font-weight: 750;
}

.portal-home h1 {
  margin: 7px 0 0;
  color: var(--color-ink);
  font-size: 25px;
  letter-spacing: 0;
}

.portal-home__header p {
  margin: 9px 0 0;
  color: var(--color-muted);
  font-size: 12px;
  line-height: 1.7;
}

.portal-agent-list {
  display: grid;
  gap: 10px;
  padding-top: 20px;
}

.portal-agent {
  min-width: 0;
  display: grid;
  grid-template-columns: 42px minmax(0, 1fr) auto;
  align-items: center;
  gap: 14px;
  padding: 15px 16px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

.portal-agent:hover {
  border-color: #bdcae0;
  box-shadow: 0 4px 13px rgba(31, 41, 55, 0.05);
}

.portal-agent__icon {
  width: 42px;
  height: 42px;
  display: grid;
  place-items: center;
  color: #17685f;
  background: #e6f5f1;
  border: 1px solid #cce8e1;
  border-radius: 7px;
}

.portal-agent__body {
  min-width: 0;
}

.portal-agent__title {
  display: flex;
  align-items: baseline;
  gap: 10px;
}

.portal-agent h2 {
  min-width: 0;
  margin: 0;
  overflow: hidden;
  color: var(--color-ink);
  font-size: 14px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.portal-agent__title span {
  flex: 0 0 auto;
  color: #23766c;
  font-size: 10px;
  font-weight: 700;
}

.portal-agent p {
  margin: 5px 0 0;
  overflow: hidden;
  color: var(--color-muted);
  font-size: 11px;
  line-height: 1.5;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.portal-agent button,
.portal-home__state a {
  min-height: 36px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  padding: 0 14px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
  border-radius: 6px;
  font-size: 11px;
  font-weight: 700;
  text-decoration: none;
}

.portal-agent button:disabled {
  opacity: 0.62;
}

.portal-home__state {
  min-height: 280px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 9px;
  color: var(--color-muted);
  font-size: 12px;
}

.portal-home__state--empty {
  flex-direction: column;
  text-align: center;
}

.portal-home__state--empty strong {
  margin-top: 3px;
  color: var(--color-ink);
  font-size: 15px;
}

.portal-home__state--empty span {
  margin-bottom: 6px;
}

.portal-home__error {
  margin: 16px 0 0;
  color: var(--color-danger);
  font-size: 11px;
}

@media (max-width: 720px) {
  .portal-home {
    padding: 32px 18px;
  }

  .portal-agent {
    grid-template-columns: 38px minmax(0, 1fr);
  }

  .portal-agent button {
    grid-column: 1 / -1;
    width: 100%;
  }
}
</style>
