<script setup lang="ts">
import {
  Check,
  CircleAlert,
  Clock3,
  LoaderCircle,
  X,
} from '@lucide/vue'
import type {
  ChatCitation,
  RunProjection,
} from '../../composables/useAgentRun'
import CitationList from './CitationList.vue'

defineProps<{
  run: RunProjection
  open?: boolean
}>()

const emit = defineEmits<{
  close: []
  openDetail: []
  selectCitation: [citation: ChatCitation, citations: ChatCitation[]]
}>()

/**
 * 格式化毫秒耗时。
 *
 * @param durationMs 毫秒
 * @return 界面耗时
 */
function duration(durationMs?: number): string {
  if (durationMs === undefined) {
    return ''
  }
  return durationMs >= 1000
    ? `${(durationMs / 1000).toFixed(1)} s`
    : `${durationMs} ms`
}
</script>

<template>
  <aside
    class="run-transparency"
    :class="{ 'run-transparency--open': open }"
    data-testid="run-panel"
    aria-label="运行详情"
  >
    <header class="run-transparency__header">
      <div>
        <span>运行详情</span>
        <strong>
          <template v-if="run.status === 'running'">正在执行</template>
          <template v-else-if="run.status === 'completed'">运行完成</template>
          <template v-else-if="run.status === 'failed'">运行失败</template>
          <template v-else-if="run.status === 'stopped'">已停止</template>
          <template v-else>等待提问</template>
        </strong>
      </div>
      <button type="button" title="关闭运行详情" aria-label="关闭运行详情" @click="emit('close')">
        <X :size="17" />
      </button>
    </header>
    <button
      type="button"
      data-testid="open-run-detail"
      class="run-transparency__detail-button"
      :disabled="!run.runId"
      @click="emit('openDetail')"
    >
      查看完整运行详情
    </button>

    <div class="run-transparency__summary">
      <span>
        <Clock3 :size="13" />
        {{ run.durationMs === undefined ? '等待耗时' : duration(run.durationMs) }}
      </span>
      <span>
        {{ run.steps.filter(step => step.status === 'succeeded').length }}
        / {{ run.steps.length }} 节点
      </span>
    </div>

    <section v-if="run.intent" class="run-transparency__facts">
      <h3>意图路由</h3>
      <p>
        {{ run.intent.intentCode || '普通对话' }}
        · {{ run.intent.method || 'DEFAULT' }}
        · {{ run.intent.targetType || 'DEFAULT' }}
      </p>
    </section>

    <section v-if="run.knowledgeUsages.length" class="run-transparency__facts">
      <h3>知识库使用</h3>
      <ul>
        <li v-for="usage in run.knowledgeUsages" :key="usage.knowledgeBaseId">
          知识库 #{{ usage.knowledgeBaseId }}
          · 召回 {{ usage.retrievedCount }}
          · 命中 {{ usage.hitCount }}
          · 引用 {{ usage.citationCount }}
        </li>
      </ul>
    </section>

    <div v-if="!run.steps.length" class="run-transparency__empty">
      发送问题后，这里会展示工作流真实节点、耗时和引用。
    </div>

    <ol v-else class="run-step-list">
      <li v-for="step in run.steps" :key="step.nodeId">
        <span
          class="run-step-list__status"
          :class="`run-step-list__status--${step.status}`"
        >
          <LoaderCircle v-if="step.status === 'running'" class="spin" :size="13" />
          <CircleAlert v-else-if="step.status === 'failed'" :size="13" />
          <Check v-else :size="13" />
        </span>
        <div>
          <strong>{{ step.label }}</strong>
          <small>
            {{ step.summary || step.nodeType }}
            <template v-if="step.durationMs !== undefined"> · {{ duration(step.durationMs) }}</template>
          </small>
        </div>
      </li>
    </ol>

    <section v-if="run.citations.length" class="run-transparency__citations">
      <h3>引用来源</h3>
      <CitationList
        :citations="run.citations"
        group-by-document
        id-prefix="run-panel"
        show-preview
        @select="(citation, citations) => emit('selectCitation', citation, citations)"
      />
    </section>

    <p v-if="run.error" class="run-transparency__error" role="alert">
      {{ run.error }}
      <small v-if="run.requestId">请求标识：{{ run.requestId }}</small>
    </p>
  </aside>
</template>

<style scoped>
.run-transparency {
  width: 300px;
  min-width: 0;
  min-height: 0;
  overflow: auto;
  background: #ffffff;
  border-left: 1px solid var(--color-line);
  scrollbar-width: thin;
}

.run-transparency__header {
  min-height: 62px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 0 16px;
  border-bottom: 1px solid var(--color-line-soft);
}

.run-transparency__header span,
.run-transparency__header strong {
  display: block;
}

.run-transparency__header span {
  color: var(--color-subtle);
  font-size: 9px;
}

.run-transparency__header strong {
  margin-top: 3px;
  color: var(--color-ink);
  font-size: 12px;
}

.run-transparency__header button {
  width: 30px;
  height: 30px;
  display: none;
  place-items: center;
  color: var(--color-muted);
  background: transparent;
  border: 0;
  border-radius: 5px;
}

.run-transparency__summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 16px;
  color: #657184;
  background: #f7f9fc;
  border-bottom: 1px solid var(--color-line-soft);
  font-size: 10px;
}

.run-transparency__detail-button {
  width: calc(100% - 32px);
  min-height: 30px;
  margin: 12px 16px 0;
  color: #405a83;
  background: #f5f8ff;
  border: 1px solid #d9e3f5;
  border-radius: 5px;
  font-size: 10px;
}

.run-transparency__detail-button:disabled {
  opacity: 0.55;
}

.run-transparency__summary span {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.run-transparency__empty {
  padding: 24px 16px;
  color: #8892a1;
  font-size: 10px;
  line-height: 1.7;
}

.run-transparency__facts {
  padding: 11px 16px;
  border-bottom: 1px solid var(--color-line-soft);
}

.run-transparency__facts h3 {
  margin: 0;
  color: #4b5667;
  font-size: 9px;
}

.run-transparency__facts p,
.run-transparency__facts ul {
  margin: 6px 0 0;
  color: #6b7788;
  font-size: 8px;
  line-height: 1.6;
}

.run-transparency__facts ul {
  padding: 0;
  list-style: none;
}

.run-step-list {
  display: grid;
  gap: 0;
  margin: 0;
  padding: 8px 16px;
  list-style: none;
}

.run-step-list li {
  display: grid;
  grid-template-columns: 23px minmax(0, 1fr);
  gap: 8px;
  padding: 11px 0;
  border-bottom: 1px solid var(--color-line-soft);
}

.run-step-list__status {
  width: 22px;
  height: 22px;
  display: grid;
  place-items: center;
  color: #1d7369;
  background: #e2f3ef;
  border-radius: 50%;
}

.run-step-list__status--running {
  color: #255fd6;
  background: #e9efff;
}

.run-step-list__status--failed {
  color: #a43e37;
  background: #fff0ee;
}

.run-step-list strong,
.run-step-list small {
  display: block;
}

.run-step-list strong {
  color: #344054;
  font-size: 11px;
}

.run-step-list small {
  margin-top: 4px;
  color: #7a8595;
  font-size: 9px;
  line-height: 1.5;
}

.run-transparency__citations {
  padding: 12px 16px 18px;
}

.run-transparency__citations h3 {
  margin: 0;
  color: #4b5667;
  font-size: 10px;
}

.run-transparency__citations :deep(.citation-list) {
  margin-top: 8px;
}

.run-transparency__error {
  margin: 8px 16px 16px;
  padding: 10px;
  color: #963b35;
  background: #fff4f2;
  border: 1px solid #efcfcb;
  border-radius: 6px;
  font-size: 10px;
  line-height: 1.5;
}

.run-transparency__error small {
  display: block;
  margin-top: 3px;
}

@media (max-width: 1100px) {
  .run-transparency {
    position: absolute;
    top: 0;
    right: 0;
    bottom: 0;
    z-index: 35;
    width: min(320px, calc(100% - 48px));
    box-shadow: -10px 0 28px rgba(26, 38, 58, 0.14);
    transform: translateX(105%);
    visibility: hidden;
    pointer-events: none;
    transition: transform 180ms ease;
  }

  .run-transparency--open {
    transform: translateX(0);
    visibility: visible;
    pointer-events: auto;
  }

  .run-transparency__header button {
    display: grid;
  }
}

@media (prefers-reduced-motion: reduce) {
  .run-transparency {
    transition: none;
  }
}
</style>
