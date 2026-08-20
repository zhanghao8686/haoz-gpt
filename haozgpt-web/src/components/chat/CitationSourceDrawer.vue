<script setup lang="ts">
import { computed } from 'vue'
import { FileText, X } from '@lucide/vue'
import {
  citationKey,
  citationLocation,
  renderSafeMarkdown,
  type ChatCitation,
} from '../../composables/useAgentRun'

const props = defineProps<{
  open?: boolean
  citation?: ChatCitation
  citations?: ChatCitation[]
}>()

const emit = defineEmits<{
  close: []
}>()

const sourceCitations = computed(() => {
  const candidates = props.citations?.length
    ? props.citations
    : props.citation
      ? [props.citation]
      : []
  const seen = new Set<string>()
  return candidates.filter(citation => {
    const key = citationKey(citation)
    if (seen.has(key)) {
      return false
    }
    seen.add(key)
    return true
  })
})

const documentName = computed(() => sourceCitations.value[0]?.documentName || '')

/**
 * 将来源分片正文安全地渲染为 Markdown。
 *
 * @param citation 来源分片
 * @return 安全 HTML
 */
function sourceHtml(citation: ChatCitation): string {
  return renderSafeMarkdown(citation.content || citation.contentPreview || '')
}
</script>

<template>
  <aside
    v-if="open && sourceCitations.length"
    class="citation-source-drawer"
    data-testid="citation-source-drawer"
    aria-label="引用来源"
  >
    <header class="citation-source-drawer__header">
      <div>
        <span>引用文件</span>
        <strong><FileText :size="15" />{{ documentName }}</strong>
      </div>
      <button type="button" title="关闭引用来源" aria-label="关闭引用来源" @click="emit('close')">
        <X :size="17" />
      </button>
    </header>

    <div class="citation-source-drawer__summary">
      共 {{ sourceCitations.length }} 个分片
    </div>

    <ol class="citation-source-drawer__chunks">
      <li v-for="(citation, index) in sourceCitations" :key="citationKey(citation)">
        <div v-if="citationLocation(citation)" class="citation-source-drawer__location">
          {{ citationLocation(citation) }}
        </div>
        <div v-if="citation.content || citation.contentPreview" class="citation-source-drawer__content" v-html="sourceHtml(citation)" />
        <p v-else class="citation-source-drawer__empty">
          第 {{ index + 1 }} 个分片没有可展示的正文。
        </p>
      </li>
    </ol>
  </aside>
</template>

<style scoped>
.citation-source-drawer {
  position: absolute;
  inset: 0 0 0 auto;
  z-index: 55;
  width: min(440px, calc(100% - 32px));
  overflow: auto;
  background: #ffffff;
  border-left: 1px solid var(--color-line);
  box-shadow: -12px 0 28px rgba(26, 38, 58, 0.16);
}

.citation-source-drawer__header {
  min-height: 64px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 0 18px;
  border-bottom: 1px solid var(--color-line-soft);
}

.citation-source-drawer__header span,
.citation-source-drawer__header strong {
  display: block;
}

.citation-source-drawer__header span {
  color: var(--color-subtle);
  font-size: 9px;
}

.citation-source-drawer__header strong {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-top: 4px;
  overflow: hidden;
  color: var(--color-ink);
  font-size: 12px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.citation-source-drawer__header button {
  width: 30px;
  height: 30px;
  display: grid;
  flex: 0 0 auto;
  place-items: center;
  color: var(--color-muted);
  background: transparent;
  border: 0;
  border-radius: 5px;
}

.citation-source-drawer__location {
  padding: 12px 18px;
  color: #536b66;
  background: #f4faf8;
  border-bottom: 1px solid #e1efeb;
  font-size: 10px;
  line-height: 1.5;
}

.citation-source-drawer__summary {
  padding: 10px 18px;
  color: var(--color-subtle);
  background: #fbfcfe;
  border-bottom: 1px solid var(--color-line-soft);
  font-size: 10px;
}

.citation-source-drawer__chunks {
  display: grid;
  gap: 14px;
  margin: 0;
  padding: 16px 18px 32px;
  list-style: none;
}

.citation-source-drawer__chunks li {
  overflow: hidden;
  background: #fbfcfe;
  border: 1px solid var(--color-line-soft);
  border-radius: 6px;
}

.citation-source-drawer__chunks .citation-source-drawer__location {
  border-bottom: 1px solid var(--color-line-soft);
}

.citation-source-drawer__content {
  padding: 14px 16px 16px;
  color: #2f3d3a;
  font-size: 12px;
  line-height: 1.75;
  overflow-wrap: anywhere;
}

.citation-source-drawer__content :deep(:first-child) {
  margin-top: 0;
}

.citation-source-drawer__content :deep(:last-child) {
  margin-bottom: 0;
}

.citation-source-drawer__empty {
  margin: 20px 18px;
  color: var(--color-muted);
  font-size: 11px;
  line-height: 1.7;
}
</style>
