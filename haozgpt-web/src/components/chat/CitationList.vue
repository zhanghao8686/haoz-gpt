<script setup lang="ts">
import { BookOpenText, ChevronRight } from '@lucide/vue'
import {
  citationElementId,
  type ChatCitation,
} from '../../composables/useAgentRun'

const { citations, idPrefix = 'citation' } = defineProps<{
  citations: ChatCitation[]
  idPrefix?: string
}>()

const emit = defineEmits<{
  select: [citation: ChatCitation]
}>()
</script>

<template>
  <ol class="citation-list" aria-label="回答引用">
    <li
      v-for="(citation, index) in citations"
      :id="citationElementId(idPrefix, citation)"
      :key="`${citation.documentId}-${citation.chunkId}-${citation.indexVersion}-${index}`"
    >
      <button type="button" @click="emit('select', citation)">
        <span class="citation-list__index">{{ index + 1 }}</span>
        <BookOpenText :size="14" />
        <span class="citation-list__content">
          <strong>{{ citation.documentName }}</strong>
          <small>
            {{ citation.headingPath || '未标注标题路径' }}
            <template v-if="citation.position"> · {{ citation.position }}</template>
            <template v-if="citation.chunkId"> · 分片 {{ citation.chunkId }}</template>
          </small>
        </span>
        <ChevronRight :size="14" />
      </button>
    </li>
  </ol>
</template>

<style scoped>
.citation-list {
  display: grid;
  gap: 6px;
  margin: 14px 0 0;
  padding: 12px 0 0;
  border-top: 1px solid var(--color-line-soft);
  list-style: none;
}

.citation-list button {
  width: 100%;
  min-width: 0;
  display: grid;
  grid-template-columns: 20px 16px minmax(0, 1fr) 14px;
  align-items: center;
  gap: 7px;
  padding: 8px;
  color: #52615f;
  text-align: left;
  background: #f8faf9;
  border: 1px solid #e2e9e7;
  border-radius: 6px;
}

.citation-list button:hover {
  border-color: #c6d9d5;
  background: #f2f8f6;
}

.citation-list__index {
  width: 20px;
  height: 20px;
  display: grid;
  place-items: center;
  color: #17685f;
  background: #dff1ed;
  border-radius: 4px;
  font-size: 9px;
  font-weight: 800;
}

.citation-list__content,
.citation-list__content strong,
.citation-list__content small {
  min-width: 0;
  display: block;
}

.citation-list__content strong {
  overflow: hidden;
  color: #34443f;
  font-size: 10px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.citation-list__content small {
  margin-top: 3px;
  overflow: hidden;
  color: #7a8985;
  font-size: 9px;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
