<script setup lang="ts">
import { onMounted, provide, ref, watch } from 'vue'
import {
  ChevronLeft,
  MessageSquarePlus,
  MessagesSquare,
  PanelLeftOpen,
  Trash2,
} from '@lucide/vue'
import { useRoute, useRouter } from 'vue-router'
import { apiErrorMessage, apiRequest } from '../api'
import { portalContextKey } from '../views/portal/portalContext'

interface ConversationSummary {
  id: number
  title: string
  agentId: number
  agentName: string
  publicationVersion: number
  updatedAt?: string
}

interface ConversationPage {
  items: ConversationSummary[]
}

const route = useRoute()
const router = useRouter()
const conversations = ref<ConversationSummary[]>([])
const isLoading = ref(true)
const deletingId = ref<number>()
const pageError = ref('')
const conversationDrawerOpen = ref(false)

/**
 * 查询当前管理员最近会话。
 */
async function loadConversations(): Promise<void> {
  pageError.value = ''
  try {
    const page = await apiRequest<ConversationPage>(
      '/api/admin/v1/portal/conversations?page=1&size=20',
    )
    conversations.value = page.items
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法加载门户会话')
  } finally {
    isLoading.value = false
  }
}

/**
 * 删除指定会话并保留独立运行审计。
 *
 * @param conversation 会话摘要
 */
async function deleteConversation(conversation: ConversationSummary): Promise<void> {
  if (deletingId.value !== undefined || !confirm(
    `删除对话“${conversation.title}”？消息将被删除，运行审计记录会保留。`,
  )) {
    return
  }
  deletingId.value = conversation.id
  pageError.value = ''
  try {
    await apiRequest<void>(`/api/admin/v1/portal/conversations/${conversation.id}`, {
      method: 'DELETE',
    })
    if (String(route.params.conversationId) === String(conversation.id)) {
      await router.push('/portal')
    }
    await loadConversations()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '删除对话失败')
  } finally {
    deletingId.value = undefined
  }
}

/**
 * 格式化会话最近更新时间。
 *
 * @param value ISO 时间
 * @return 本地短时间
 */
function formatTime(value?: string): string {
  if (!value) {
    return ''
  }
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) {
    return ''
  }
  return new Intl.DateTimeFormat('zh-CN', {
    month: 'numeric',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  }).format(date)
}

provide(portalContextKey, {
  refreshConversations: loadConversations,
})

watch(() => route.fullPath, () => {
  conversationDrawerOpen.value = false
})
onMounted(loadConversations)
</script>

<template>
  <div class="portal-layout">
    <button
      class="portal-layout__drawer-button"
      type="button"
      data-testid="open-conversations"
      title="打开会话列表"
      aria-label="打开会话列表"
      @click="conversationDrawerOpen = true"
    >
      <PanelLeftOpen :size="18" />
    </button>

    <button
      v-if="conversationDrawerOpen"
      class="portal-layout__scrim"
      type="button"
      aria-label="关闭会话列表"
      @click="conversationDrawerOpen = false"
    />

    <aside
      class="portal-conversations"
      :class="{ 'portal-conversations--open': conversationDrawerOpen }"
      aria-label="门户会话"
    >
      <header>
        <div>
          <span>PORTAL</span>
          <strong>对话</strong>
        </div>
        <button
          class="portal-conversations__close"
          type="button"
          title="关闭会话列表"
          aria-label="关闭会话列表"
          @click="conversationDrawerOpen = false"
        >
          <ChevronLeft :size="17" />
        </button>
      </header>

      <RouterLink class="portal-conversations__new" to="/portal">
        <MessageSquarePlus :size="16" />
        新建对话
      </RouterLink>

      <div v-if="isLoading" class="portal-conversations__state">正在加载会话</div>
      <div v-else-if="!conversations.length" class="portal-conversations__state">
        <MessagesSquare :size="20" />
        <span>还没有对话</span>
      </div>
      <nav v-else class="portal-conversations__list" aria-label="最近会话">
        <RouterLink
          v-for="conversation in conversations"
          :key="conversation.id"
          :to="`/portal/chats/${conversation.id}`"
          :class="{
            active: String(route.params.conversationId) === String(conversation.id),
          }"
        >
          <span class="portal-conversations__item">
            <strong>{{ conversation.title }}</strong>
            <small>{{ conversation.agentName }} · v{{ conversation.publicationVersion }}</small>
            <time>{{ formatTime(conversation.updatedAt) }}</time>
          </span>
          <button
            type="button"
            :data-testid="`delete-conversation-${conversation.id}`"
            title="删除对话"
            :aria-label="`删除对话 ${conversation.title}`"
            :disabled="deletingId !== undefined"
            @click.prevent.stop="deleteConversation(conversation)"
          >
            <Trash2 :size="14" />
          </button>
        </RouterLink>
      </nav>

      <p v-if="pageError" class="portal-conversations__error" role="alert">
        {{ pageError }}
      </p>
    </aside>

    <main class="portal-layout__content">
      <RouterView />
    </main>
  </div>
</template>

<style scoped>
.portal-layout {
  position: relative;
  width: 100%;
  height: 100%;
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-columns: 258px minmax(0, 1fr);
  background: #f7f9fc;
}

.portal-conversations {
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  padding: 15px 12px;
  background: #ffffff;
  border-right: 1px solid var(--color-line);
}

.portal-conversations > header {
  min-height: 42px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 0 6px;
}

.portal-conversations > header span,
.portal-conversations > header strong {
  display: block;
}

.portal-conversations > header span {
  color: #97a0af;
  font-size: 8px;
  font-weight: 750;
}

.portal-conversations > header strong {
  margin-top: 2px;
  color: var(--color-ink);
  font-size: 15px;
}

.portal-conversations__close {
  display: none;
}

.portal-conversations__new {
  min-height: 38px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  margin: 8px 0 14px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
  border-radius: 6px;
  font-size: 11px;
  font-weight: 700;
  text-decoration: none;
}

.portal-conversations__list {
  min-height: 0;
  display: grid;
  align-content: start;
  gap: 4px;
  overflow: auto;
  scrollbar-width: thin;
}

.portal-conversations__list > a {
  min-width: 0;
  display: grid;
  grid-template-columns: minmax(0, 1fr) 26px;
  align-items: center;
  gap: 5px;
  padding: 9px 7px 9px 9px;
  color: inherit;
  border: 1px solid transparent;
  border-radius: 6px;
  text-decoration: none;
}

.portal-conversations__list > a:hover {
  background: #f5f7fb;
}

.portal-conversations__list > a.active {
  background: #edf3ff;
  border-color: #d6e1fb;
}

.portal-conversations__item,
.portal-conversations__item strong,
.portal-conversations__item small,
.portal-conversations__item time {
  min-width: 0;
  display: block;
}

.portal-conversations__item strong {
  overflow: hidden;
  color: #354052;
  font-size: 11px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.portal-conversations__item small,
.portal-conversations__item time {
  margin-top: 4px;
  color: #8791a1;
  font-size: 8px;
}

.portal-conversations__list > a > button {
  width: 26px;
  height: 26px;
  display: grid;
  place-items: center;
  opacity: 0;
  color: #8d5660;
  background: transparent;
  border: 0;
  border-radius: 4px;
}

.portal-conversations__list > a:hover > button,
.portal-conversations__list > a.active > button,
.portal-conversations__list > a > button:focus-visible {
  opacity: 1;
}

.portal-conversations__state {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: #8a94a4;
  font-size: 10px;
}

.portal-conversations__error {
  margin: 10px 4px 0;
  color: var(--color-danger);
  font-size: 9px;
  line-height: 1.5;
}

.portal-layout__content {
  min-width: 0;
  min-height: 0;
  overflow: hidden;
}

.portal-layout__drawer-button,
.portal-layout__scrim {
  display: none;
}

@media (max-width: 760px) {
  .portal-layout {
    display: block;
  }

  .portal-layout__content {
    height: 100%;
  }

  .portal-conversations {
    position: absolute;
    inset: 0 auto 0 0;
    z-index: 45;
    width: min(278px, calc(100% - 42px));
    box-shadow: 10px 0 28px rgba(26, 38, 58, 0.16);
    transform: translateX(-105%);
    visibility: hidden;
    pointer-events: none;
    transition: transform 180ms ease;
  }

  .portal-conversations--open {
    transform: translateX(0);
    visibility: visible;
    pointer-events: auto;
  }

  .portal-conversations__close {
    width: 30px;
    height: 30px;
    display: grid;
    place-items: center;
    color: var(--color-muted);
    background: transparent;
    border: 0;
  }

  .portal-layout__drawer-button {
    position: absolute;
    top: 14px;
    left: 12px;
    z-index: 25;
    width: 34px;
    height: 34px;
    display: grid;
    place-items: center;
    color: #526071;
    background: #ffffff;
    border: 1px solid var(--color-line);
    border-radius: 6px;
  }

  .portal-layout__scrim {
    position: absolute;
    inset: 0;
    z-index: 40;
    display: block;
    background: rgba(22, 31, 46, 0.28);
    border: 0;
  }
}

@media (prefers-reduced-motion: reduce) {
  .portal-conversations {
    transition: none;
  }
}
</style>
