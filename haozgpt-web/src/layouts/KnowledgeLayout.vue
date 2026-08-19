<script setup lang="ts">
import { onUnmounted, provide, ref, watch } from 'vue'
import {
  ArrowLeft,
  Database,
  FileText,
  LoaderCircle,
  Search,
  Settings2,
} from '@lucide/vue'
import { useRoute } from 'vue-router'
import { apiErrorMessage, apiRequest } from '../api'
import {
  knowledgeContextKey,
  type KnowledgeBase,
} from '../views/knowledge/knowledgeContext'

const route = useRoute()
const knowledge = ref<KnowledgeBase>()
const isLoading = ref(true)
const pageError = ref('')
let loadSequence = 0
let rebuildPollTimer: ReturnType<typeof setTimeout> | undefined

/**
 * 清除索引重建状态轮询。
 */
function clearRebuildPoll(): void {
  if (rebuildPollTimer !== undefined) {
    clearTimeout(rebuildPollTimer)
    rebuildPollTimer = undefined
  }
}

/**
 * 在索引重建期间安排下一次知识库详情刷新。
 */
function scheduleRebuildPoll(): void {
  clearRebuildPoll()
  if (!['PENDING', 'RUNNING'].includes(knowledge.value?.embeddingRebuildStatus ?? 'IDLE')) {
    return
  }
  rebuildPollTimer = setTimeout(() => {
    void loadKnowledge(false)
  }, 3000)
}

/**
 * 查询当前路由对应的知识库详情。
 *
 * @param showLoading 是否展示页面级加载状态
 */
async function loadKnowledge(showLoading: boolean): Promise<void> {
  const knowledgeId = Number(route.params.knowledgeId)
  const requestSequence = ++loadSequence
  if (showLoading) {
    isLoading.value = true
  }
  pageError.value = ''
  try {
    const response = await apiRequest<KnowledgeBase>(
      `/api/admin/v1/knowledge-bases/${knowledgeId}`,
    )
    if (requestSequence === loadSequence) {
      knowledge.value = {
        ...response,
        embeddingRebuildStatus: response.embeddingRebuildStatus ?? 'IDLE',
      }
      scheduleRebuildPoll()
    }
  } catch (error) {
    if (requestSequence === loadSequence) {
      pageError.value = apiErrorMessage(error, '无法加载知识库')
      if (showLoading) {
        knowledge.value = undefined
      } else {
        scheduleRebuildPoll()
      }
    }
  } finally {
    if (showLoading && requestSequence === loadSequence) {
      isLoading.value = false
    }
  }
}

/**
 * 主动刷新当前知识库详情。
 */
async function refreshKnowledge(): Promise<void> {
  await loadKnowledge(true)
}

/**
 * 使用写接口返回值更新布局内的知识库摘要。
 *
 * @param value 最新知识库
 */
function replaceKnowledge(value: KnowledgeBase): void {
  knowledge.value = {
    ...value,
    embeddingRebuildStatus: value.embeddingRebuildStatus ?? 'IDLE',
  }
}

provide(knowledgeContextKey, {
  knowledge,
  refreshKnowledge,
  replaceKnowledge,
})

watch(
  () => route.params.knowledgeId,
  () => {
    clearRebuildPoll()
    void refreshKnowledge()
  },
  { immediate: true },
)
onUnmounted(clearRebuildPoll)
</script>

<template>
  <section class="knowledge-layout">
    <div v-if="isLoading" class="knowledge-layout__state" aria-live="polite">
      <LoaderCircle class="spin" :size="20" />
      正在加载知识库
    </div>

    <div v-else-if="!knowledge" class="knowledge-layout__state" role="alert">
      <Database :size="24" />
      <strong>知识库不可用</strong>
      <span>{{ pageError }}</span>
      <RouterLink to="/knowledge">返回知识库列表</RouterLink>
    </div>

    <template v-else>
      <header class="knowledge-layout__header">
        <RouterLink
          class="knowledge-layout__back"
          to="/knowledge"
          title="返回知识库列表"
          aria-label="返回知识库列表"
        >
          <ArrowLeft :size="17" />
        </RouterLink>
        <span class="knowledge-layout__icon"><Database :size="18" /></span>
        <div>
          <strong>{{ knowledge.name }}</strong>
          <small>
            {{ knowledge.status === 'ARCHIVED' ? '已归档' : '可用' }}
            <template v-if="knowledge.activeIndexVersion">
              · 索引 v{{ knowledge.activeIndexVersion }}
            </template>
          </small>
        </div>
      </header>

      <nav class="knowledge-layout__nav" aria-label="知识库管理">
        <RouterLink
          :to="`/knowledge/${knowledge.id}/datasets`"
          data-testid="knowledge-nav-datasets"
        >
          <FileText :size="15" />
          数据集
        </RouterLink>
        <RouterLink
          :to="`/knowledge/${knowledge.id}/search`"
          data-testid="knowledge-nav-search"
        >
          <Search :size="15" />
          检索测试
        </RouterLink>
        <RouterLink
          :to="`/knowledge/${knowledge.id}/settings`"
          data-testid="knowledge-nav-settings"
        >
          <Settings2 :size="15" />
          设置
        </RouterLink>
      </nav>

      <main class="knowledge-layout__content">
        <RouterView />
      </main>
    </template>
  </section>
</template>

<style scoped>
.knowledge-layout {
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

.knowledge-layout__header {
  grid-column: 1 / -1;
  min-width: 0;
  display: grid;
  grid-template-columns: 34px 36px minmax(0, 1fr);
  align-items: center;
  gap: 9px;
  padding: 0 16px;
  background: #ffffff;
  border-bottom: 1px solid var(--color-line);
}

.knowledge-layout__back,
.knowledge-layout__icon {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  border-radius: 6px;
}

.knowledge-layout__back {
  color: #596579;
  border: 1px solid var(--color-line);
}

.knowledge-layout__icon {
  color: #17685f;
  background: #e3f4f0;
  border: 1px solid #c9e8e1;
}

.knowledge-layout__header strong,
.knowledge-layout__header small {
  display: block;
}

.knowledge-layout__header strong {
  color: var(--color-ink);
  font-size: 13px;
}

.knowledge-layout__header small {
  margin-top: 3px;
  color: var(--color-subtle);
  font-size: 9px;
}

.knowledge-layout__nav {
  min-height: 0;
  display: grid;
  align-content: start;
  gap: 4px;
  padding: 14px 10px;
  background: #ffffff;
  border-right: 1px solid var(--color-line);
}

.knowledge-layout__nav a {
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

.knowledge-layout__nav a.router-link-active {
  color: #255fd6;
  background: #eef3ff;
}

.knowledge-layout__content {
  min-width: 0;
  min-height: 0;
  overflow: hidden;
}

.knowledge-layout__state {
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

.knowledge-layout__state strong {
  color: var(--color-ink);
  font-size: 15px;
}

.knowledge-layout__state a {
  margin-top: 4px;
  color: var(--color-accent-strong);
  font-weight: 700;
}

@media (max-width: 760px) {
  .knowledge-layout {
    grid-template-columns: 1fr;
    grid-template-rows: 58px 48px minmax(0, 1fr);
  }

  .knowledge-layout__header {
    grid-column: 1;
  }

  .knowledge-layout__nav {
    grid-row: 2;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    padding: 5px 8px;
    border-right: 0;
    border-bottom: 1px solid var(--color-line);
  }

  .knowledge-layout__nav a {
    min-width: 0;
    justify-content: center;
    padding: 0 5px;
    font-size: 9px;
  }

  .knowledge-layout__content {
    grid-row: 3;
  }
}
</style>
