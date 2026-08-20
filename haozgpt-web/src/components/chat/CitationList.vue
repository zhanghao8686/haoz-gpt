<script setup lang="ts">
import { BookOpenText, ChevronRight } from '@lucide/vue'
import {
  citationElementId,
  citationLocation,
  type ChatCitation,
} from '../../composables/useAgentRun'

const { citations, idPrefix = 'citation', showPreview = false } = defineProps<{
  citations: ChatCitation[]
  idPrefix?: string
  showPreview?: boolean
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
            <small v-if="citationLocation(citation)">{{ citationLocation(citation) }}</small>
            <p v-if="showPreview && citation.contentPreview" class="citation-list__preview">
              {{ citation.contentPreview }}
            </p>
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
.citation-list__content small,
.citation-list__preview {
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

.citation-list__preview {
  display: -webkit-box;
  margin: 7px 0 0;
  overflow: hidden;
  color: #586762;
  font-size: 9px;
  line-height: 1.55;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 5;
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
