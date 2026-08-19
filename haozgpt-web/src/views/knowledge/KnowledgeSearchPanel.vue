<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { CircleAlert, LoaderCircle, Search } from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../api'

type RetrievalMode = 'SEMANTIC' | 'KEYWORD' | 'HYBRID'

interface KnowledgeBaseOption {
  id: string | number
  name: string
  status: 'ACTIVE' | 'ARCHIVED'
}

interface RerankModelOption {
  id: string | number
  name: string
}

interface Citation {
  documentId: number
  documentName: string
  headingPath?: string
  chunkId: number
  content: string
  position: number
  tokenCount: number
  indexVersion: number
  semanticScore?: number | null
  keywordScore?: number | null
  rrfScore?: number | null
  rerankScore?: number | null
  finalScoreType: string
}

interface SearchResult {
  insufficient: boolean
  citations: Citation[]
}

const props = defineProps<{
  knowledgeBases: KnowledgeBaseOption[]
  rerankModels: RerankModelOption[]
  preferredKnowledgeBaseId?: string | number
  lockKnowledgeBaseSelection?: boolean
}>()

const form = reactive({
  query: '',
  knowledgeBaseIds: [] as number[],
  mode: 'HYBRID' as RetrievalMode,
  rerankModelConfigId: '' as string | number,
  minimumScoreEnabled: false,
  minimumRelevance: 0.7,
  citationTokenBudget: 3000,
})
const isSearching = ref(false)
const searchError = ref('')
const result = ref<SearchResult>()

const activeKnowledgeBases = computed(() =>
  props.knowledgeBases.filter(({ status }) => status === 'ACTIVE'),
)

/**
 * 在知识库详情页自动选中当前知识库。
 */
function selectPreferredKnowledgeBase(): void {
  const preferredId = Number(props.preferredKnowledgeBaseId)
  if (
    Number.isSafeInteger(preferredId)
    && activeKnowledgeBases.value.some(({ id }) => Number(id) === preferredId)
    && !form.knowledgeBaseIds.includes(preferredId)
  ) {
    form.knowledgeBaseIds = [preferredId]
  }
}

/**
 * 将未知错误转为界面可读信息。
 *
 * @param error 捕获到的错误
 * @return 错误说明
 */
function errorDetail(error: unknown): string {
  return apiErrorMessage(error, '检索失败，请稍后重试')
}

/**
 * 调用管理端知识检索接口并展示引用结果。
 */
async function searchKnowledge(): Promise<void> {
  if (!form.knowledgeBaseIds.length) {
    searchError.value = '请至少选择一个知识库'
    return
  }

  isSearching.value = true
  searchError.value = ''
  result.value = undefined
  try {
    result.value = await apiRequest<SearchResult>('/api/admin/v1/knowledge-search', {
      method: 'POST',
      body: JSON.stringify({
        query: form.query.trim(),
        knowledgeBaseIds: [...form.knowledgeBaseIds],
        mode: form.mode,
        ...(form.rerankModelConfigId
          ? { rerankModelConfigId: Number(form.rerankModelConfigId) }
          : {}),
        ...(form.minimumScoreEnabled
          ? { minimumRelevance: form.minimumRelevance }
          : {}),
        citationTokenBudget: form.citationTokenBudget,
      }),
    })
  } catch (error) {
    searchError.value = errorDetail(error)
  } finally {
    isSearching.value = false
  }
}

/**
 * 返回最终排序分数的紧凑说明。
 *
 * @param citation 引用结果
 * @return 分数说明
 */
function finalScore(citation: Citation): string {
  const scoreByType: Record<string, number | null | undefined> = {
    SEMANTIC: citation.semanticScore,
    KEYWORD: citation.keywordScore,
    RRF: citation.rrfScore,
    RERANK: citation.rerankScore,
  }
  const score = scoreByType[citation.finalScoreType]
  return score == null
    ? citation.finalScoreType
    : `${citation.finalScoreType} ${score.toFixed(3)}`
}

/**
 * 格式化可选阶段分数。
 *
 * @param label 分数名称
 * @param score 分数
 * @return 分数说明或空值
 */
function stageScore(label: string, score?: number | null): string {
  return score == null ? '' : `${label} ${score.toFixed(3)}`
}

watch(
  () => [props.preferredKnowledgeBaseId, props.knowledgeBases] as const,
  selectPreferredKnowledgeBase,
  { immediate: true },
)
</script>

<template>
  <section class="retrieval-panel" aria-labelledby="retrieval-heading">
    <div class="retrieval-heading">
      <div>
        <span>Retrieval</span>
        <h2 id="retrieval-heading">知识检索测试</h2>
        <p>检查召回、排序和最终引用定位。</p>
      </div>
    </div>

    <div class="retrieval-layout">
      <form class="retrieval-form" data-testid="retrieval-form" @submit.prevent="searchKnowledge">
        <label class="retrieval-field">
          <span>测试问题 <small>必填</small></span>
          <textarea
            v-model="form.query"
            name="retrievalQuery"
            rows="4"
            maxlength="4000"
            required
            placeholder="输入要验证的知识问题"
          />
        </label>

        <fieldset class="retrieval-fieldset">
          <legend>知识库 <small>可多选</small></legend>
          <label v-for="knowledgeBase in activeKnowledgeBases" :key="knowledgeBase.id">
            <input
              v-model="form.knowledgeBaseIds"
              name="retrievalKnowledgeBaseIds"
              type="checkbox"
              :value="Number(knowledgeBase.id)"
              :disabled="lockKnowledgeBaseSelection"
            />
            <span>{{ knowledgeBase.name }}</span>
          </label>
          <span v-if="!activeKnowledgeBases.length" class="retrieval-hint">暂无可用知识库</span>
        </fieldset>

        <fieldset class="retrieval-fieldset">
          <legend>检索模式</legend>
          <div class="mode-control">
            <button
              v-for="mode in [
                { value: 'SEMANTIC', label: '语义' },
                { value: 'KEYWORD', label: '关键词' },
                { value: 'HYBRID', label: '混合' },
              ] as const"
              :key="mode.value"
              type="button"
              :data-testid="`retrieval-mode-${mode.value.toLowerCase()}`"
              :class="{ 'mode-control__active': form.mode === mode.value }"
              :aria-pressed="form.mode === mode.value"
              @click="form.mode = mode.value"
            >
              {{ mode.label }}
            </button>
          </div>
        </fieldset>

        <label class="retrieval-field">
          <span>Rerank 模型 <small>可选</small></span>
          <select v-model="form.rerankModelConfigId" name="rerankModelConfigId">
            <option value="">不使用 Rerank</option>
            <option v-for="model in rerankModels" :key="model.id" :value="model.id">
              {{ model.name }}
            </option>
          </select>
        </label>

        <div class="threshold-control">
          <label>
            <input v-model="form.minimumScoreEnabled" name="minimumScoreEnabled" type="checkbox" />
            <span>启用最低相关度</span>
          </label>
          <input
            v-model.number="form.minimumRelevance"
            name="minimumScore"
            type="number"
            min="0"
            max="1"
            step="0.01"
            :disabled="!form.minimumScoreEnabled"
          />
        </div>

        <label class="retrieval-field">
          <span>引用 Token 预算 <small>1-3000</small></span>
          <input
            v-model.number="form.citationTokenBudget"
            name="citationTokenBudget"
            type="number"
            min="1"
            max="3000"
            required
          />
        </label>

        <p v-if="searchError" class="retrieval-error" role="alert">{{ searchError }}</p>
        <button
          class="retrieval-submit"
          type="submit"
          :disabled="isSearching || !activeKnowledgeBases.length"
        >
          <LoaderCircle v-if="isSearching" class="spin" :size="15" />
          <Search v-else :size="15" />
          <span>{{ isSearching ? '检索中' : '开始检索' }}</span>
        </button>
      </form>

      <section class="retrieval-results" aria-live="polite">
        <div
          v-if="result?.insufficient"
          class="retrieval-insufficient"
          data-testid="knowledge-insufficient"
          role="status"
        >
          <CircleAlert :size="20" />
          <strong>knowledge-insufficient</strong>
          <span>没有找到达到条件的可靠引用。</span>
        </div>

        <div v-else-if="result?.citations.length" class="citation-list">
          <article
            v-for="(citation, index) in result.citations"
            :key="citation.chunkId"
            class="citation-item"
          >
            <header>
              <span>{{ index + 1 }}</span>
              <div>
                <strong>{{ citation.documentName }}</strong>
                <small>{{ citation.headingPath || '无标题路径' }}</small>
              </div>
              <b>{{ finalScore(citation) }}</b>
            </header>
            <p>{{ citation.content }}</p>
            <footer>
              <span>位置 {{ citation.position }}</span>
              <span>分片 {{ citation.chunkId }}</span>
              <span>索引 v{{ citation.indexVersion }}</span>
              <span>{{ citation.tokenCount }} Tokens</span>
            </footer>
            <div class="citation-scores">
              <span v-if="citation.semanticScore != null">
                {{ stageScore('Semantic', citation.semanticScore) }}
              </span>
              <span v-if="citation.keywordScore != null">
                {{ stageScore('Keyword', citation.keywordScore) }}
              </span>
              <span v-if="citation.rrfScore != null">
                {{ stageScore('RRF', citation.rrfScore) }}
              </span>
              <span v-if="citation.rerankScore != null">
                {{ stageScore('Rerank', citation.rerankScore) }}
              </span>
            </div>
          </article>
        </div>

        <div v-else class="retrieval-empty">
          <Search :size="20" />
          <strong>等待检索</strong>
          <span>提交问题后在这里检查引用和分数。</span>
        </div>
      </section>
    </div>
  </section>
</template>

<style scoped>
.retrieval-panel {
  max-width: 1120px;
  margin: 0 auto;
}

.retrieval-heading {
  margin-bottom: 14px;
}

.retrieval-heading span {
  color: var(--color-accent-strong);
  font-size: 9px;
  font-weight: 800;
  text-transform: uppercase;
}

.retrieval-heading h2,
.retrieval-heading p {
  margin: 0;
}

.retrieval-heading h2 {
  margin-top: 4px;
  font-size: 18px;
}

.retrieval-heading p {
  margin-top: 5px;
  color: var(--color-muted);
  font-size: 10px;
}

.retrieval-layout {
  display: grid;
  grid-template-columns: minmax(260px, 340px) minmax(0, 1fr);
  gap: 14px;
  align-items: start;
}

.retrieval-form {
  display: grid;
  gap: 13px;
  padding: 15px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

.retrieval-field,
.retrieval-fieldset {
  min-width: 0;
  display: grid;
  gap: 7px;
}

.retrieval-field > span,
.retrieval-fieldset legend {
  color: #3c4947;
  font-size: 10px;
  font-weight: 700;
}

.retrieval-field small,
.retrieval-fieldset small {
  color: var(--color-muted);
  font-size: 9px;
  font-weight: 500;
}

.retrieval-field input,
.retrieval-field select,
.retrieval-field textarea,
.threshold-control > input {
  width: 100%;
  min-width: 0;
  color: var(--color-ink);
  background: #fbfcfc;
  border: 1px solid var(--color-line);
  border-radius: 5px;
  font-size: 11px;
}

.retrieval-field input,
.retrieval-field select,
.threshold-control > input {
  height: 34px;
  padding: 0 9px;
}

.retrieval-field textarea {
  padding: 8px 9px;
  resize: vertical;
  line-height: 1.5;
}

.retrieval-fieldset {
  margin: 0;
  padding: 0;
  border: 0;
}

.retrieval-fieldset > label,
.threshold-control > label {
  display: flex;
  align-items: center;
  gap: 7px;
  color: #4d5a58;
  font-size: 10px;
}

.retrieval-fieldset input,
.threshold-control input[type="checkbox"] {
  width: 14px;
  height: 14px;
  accent-color: var(--color-accent);
}

.retrieval-hint {
  color: var(--color-muted);
  font-size: 10px;
}

.mode-control {
  height: 34px;
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  padding: 3px;
  background: #f0f3f8;
  border-radius: 5px;
}

.mode-control button {
  color: #687572;
  background: transparent;
  border: 0;
  border-radius: 4px;
  font-size: 10px;
}

.mode-control__active {
  color: var(--color-accent-strong) !important;
  background: #ffffff !important;
  box-shadow: 0 1px 3px rgba(32, 57, 52, 0.09);
  font-weight: 700;
}

.threshold-control {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 84px;
  gap: 10px;
  align-items: center;
}

.threshold-control > input:disabled {
  opacity: 0.55;
}

.retrieval-error {
  margin: 0;
  color: var(--color-danger);
  font-size: 10px;
}

.retrieval-submit {
  min-height: 34px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
  border-radius: 6px;
  font-size: 12px;
  font-weight: 700;
}

.retrieval-submit:disabled {
  opacity: 0.55;
}

.retrieval-results {
  min-width: 0;
}

.retrieval-empty,
.retrieval-insufficient {
  min-height: 260px;
  display: grid;
  place-content: center;
  justify-items: center;
  gap: 8px;
  padding: 24px;
  color: var(--color-muted);
  background: #f7f9fc;
  border: 1px dashed #ced8d5;
  border-radius: 7px;
  text-align: center;
  font-size: 10px;
}

.retrieval-empty strong,
.retrieval-insufficient strong {
  color: #42504d;
  font-size: 12px;
}

.retrieval-insufficient {
  color: #9b681f;
  background: #fff9ef;
  border-color: #e7d1aa;
}

.citation-list {
  display: grid;
  gap: 10px;
}

.citation-item {
  min-width: 0;
  padding: 14px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

.citation-item header {
  display: grid;
  grid-template-columns: 24px minmax(0, 1fr) auto;
  gap: 9px;
  align-items: center;
}

.citation-item header > span {
  width: 24px;
  height: 24px;
  display: grid;
  place-items: center;
  color: #ffffff;
  background: var(--color-rail);
  border-radius: 5px;
  font-size: 9px;
  font-weight: 800;
}

.citation-item header div,
.citation-item header strong,
.citation-item header small {
  min-width: 0;
  display: block;
}

.citation-item header strong,
.citation-item header small {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.citation-item header strong {
  color: #2d3a38;
  font-size: 12px;
}

.citation-item header small {
  margin-top: 3px;
  color: var(--color-muted);
  font-size: 9px;
}

.citation-item header b {
  color: var(--color-accent-strong);
  font-size: 9px;
  white-space: nowrap;
}

.citation-item p {
  margin: 11px 0;
  overflow-wrap: anywhere;
  color: #4c5956;
  font-size: 11px;
  line-height: 1.65;
}

.citation-item footer,
.citation-scores {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.citation-item footer span,
.citation-scores span {
  padding: 3px 5px;
  color: #6f7b79;
  background: #f1f4f3;
  border-radius: 4px;
  font-size: 8px;
}

.citation-scores {
  margin-top: 7px;
}

.spin {
  animation: spin 800ms linear infinite;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

@media (max-width: 900px) {
  .retrieval-layout {
    grid-template-columns: 1fr;
  }
}

@media (prefers-reduced-motion: reduce) {
  .spin {
    animation: none;
  }
}
</style>
