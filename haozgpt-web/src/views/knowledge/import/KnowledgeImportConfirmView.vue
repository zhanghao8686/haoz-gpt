<script setup lang="ts">
import { computed, inject, ref } from 'vue'
import {
  ArrowLeft,
  CheckCircle2,
  FileText,
  LoaderCircle,
  Upload,
} from '@lucide/vue'
import { useRouter } from 'vue-router'
import { apiErrorMessage, apiRequest } from '../../../api'
import {
  knowledgeImportContextKey,
  type KnowledgeImportBatch,
} from './knowledgeImportContext'

interface ConfirmationResult {
  batchId: number
  knowledgeBaseId: number
  status: 'CONFIRMED'
  targetIndexVersion: number
  documentIds: number[]
  confirmedAt: string
}

const providedImportContext = inject(knowledgeImportContextKey)
if (!providedImportContext) {
  throw new Error('知识导入确认步骤缺少批次上下文')
}
const importContext = providedImportContext

const router = useRouter()
const isConfirming = ref(false)
const actionError = ref('')
const batch = computed(() => importContext.batch.value)

const totalItems = computed(() =>
  batch.value?.files.reduce((sum, file) => sum + file.previewItemCount, 0) ?? 0,
)
const totalQaPairs = computed(() =>
  batch.value?.files.reduce((sum, file) => sum + file.qaPairCount, 0) ?? 0,
)

/**
 * 返回处理方式中文名称。
 *
 * @param current 当前批次
 * @return 处理方式
 */
function processingModeLabel(current: KnowledgeImportBatch): string {
  return current.processingMode === 'QA' ? '问答与提取' : '分块存储'
}

/**
 * 返回分块策略中文名称。
 *
 * @param current 当前批次
 * @return 分块策略
 */
function chunkStrategyLabel(current: KnowledgeImportBatch): string {
  return {
    PARAGRAPH: '段落分块',
    LENGTH: '按长度分块',
    DELIMITER: '按指定分隔符分块',
  }[current.chunkStrategy]
}

/**
 * 返回固定解析器和失败策略名称。
 *
 * @param current 当前批次
 * @return 解析器摘要
 */
function parserLabel(current: KnowledgeImportBatch): string {
  if (current.parserType !== 'MINERU') {
    return '本地解析'
  }
  return current.parserFallbackPolicy === 'LOCAL'
    ? 'MinerU · 失败时回退本地解析'
    : 'MinerU · 失败时终止处理'
}

/**
 * 读取或生成当前批次的稳定确认幂等键。
 *
 * @param batchId 批次主键
 * @return UUID 幂等键
 */
function confirmationKey(batchId: number): string {
  const storageKey = `haozgpt:knowledge-import:${batchId}:confirm-key`
  const existing = sessionStorage.getItem(storageKey)
  if (existing) {
    return existing
  }
  const created = crypto.randomUUID()
  sessionStorage.setItem(storageKey, created)
  return created
}

/**
 * 幂等确认批次并返回数据集页面。
 */
async function confirmImport(): Promise<void> {
  const current = batch.value
  if (!current || current.status !== 'READY' || isConfirming.value) {
    return
  }
  isConfirming.value = true
  actionError.value = ''
  const storageKey = `haozgpt:knowledge-import:${current.id}:confirm-key`
  try {
    await apiRequest<ConfirmationResult>(
      `/api/admin/v1/knowledge-import-batches/${current.id}/confirm`,
      {
        method: 'POST',
        headers: { 'Idempotency-Key': confirmationKey(current.id) },
      },
    )
    sessionStorage.removeItem(storageKey)
    importContext.allowRouteLeave()
    await router.push({
      name: 'knowledge-datasets',
      params: { knowledgeId: String(current.knowledgeBaseId) },
      query: { imported: '1' },
    })
  } catch (error) {
    actionError.value = apiErrorMessage(error, '确认知识导入失败')
  } finally {
    isConfirming.value = false
  }
}

/**
 * 返回数据预览步骤。
 */
async function backToPreview(): Promise<void> {
  const current = batch.value
  if (!current) {
    return
  }
  await router.push({
    name: 'knowledge-import-preview',
    params: {
      knowledgeId: String(current.knowledgeBaseId),
      batchId: String(current.id),
    },
  })
}
</script>

<template>
  <section class="import-step">
    <header class="import-step__heading">
      <div>
        <h1>确认上传</h1>
        <p>确认后会创建正式文档并异步构建统一索引版本，构建成功前继续使用旧活动索引。</p>
      </div>
      <CheckCircle2 :size="20" />
    </header>

    <div v-if="batch" class="import-step__section">
      <h2>导入汇总</h2>
      <dl class="import-summary-list">
        <div>
          <dt>文件</dt>
          <dd>{{ batch.files.length }} 份</dd>
        </div>
        <div>
          <dt>处理方式</dt>
          <dd>{{ processingModeLabel(batch) }}</dd>
        </div>
        <div>
          <dt>分块策略</dt>
          <dd>{{ chunkStrategyLabel(batch) }}</dd>
        </div>
        <div>
          <dt>文档解析器</dt>
          <dd>{{ parserLabel(batch) }}</dd>
        </div>
        <div>
          <dt>分块参数</dt>
          <dd>最大 {{ batch.maxTokens }} Tokens，重叠 {{ batch.overlapTokens }} Tokens</dd>
        </div>
        <div v-if="batch.chunkStrategy === 'DELIMITER'">
          <dt>自定义分隔符</dt>
          <dd>{{ batch.delimiters.join('、') }}</dd>
        </div>
        <div>
          <dt>预览结果</dt>
          <dd>
            {{ totalItems }} 项
            <template v-if="batch.processingMode === 'QA'">
              ，其中 {{ totalQaPairs }} 个问答对
            </template>
          </dd>
        </div>
        <div>
          <dt>预览代次</dt>
          <dd>第 {{ batch.previewGeneration }} 代</dd>
        </div>
      </dl>
    </div>

    <div v-if="batch" class="import-step__section">
      <h2>文件明细</h2>
      <ul class="confirm-file-list">
        <li v-for="file in batch.files" :key="file.id">
          <FileText :size="15" />
          <span>
            <strong>{{ file.fileName }}</strong>
            <small>
              {{ file.previewItemCount }} 项
              <template v-if="file.qaPairCount"> · {{ file.qaPairCount }} 个问答对</template>
            </small>
          </span>
        </li>
      </ul>
      <p v-if="batch.status !== 'READY'" class="import-step__error" role="alert">
        当前批次尚未达到可确认状态，请返回预览步骤刷新状态。
      </p>
      <p v-if="actionError" class="import-step__error" role="alert">{{ actionError }}</p>
    </div>

    <footer class="import-step__actions">
      <button type="button" class="import-button" @click="backToPreview">
        <ArrowLeft :size="15" />
        返回预览
      </button>
      <button
        type="button"
        class="import-button import-button--primary"
        data-testid="confirm-import-button"
        :disabled="batch?.status !== 'READY' || isConfirming"
        @click="confirmImport"
      >
        <LoaderCircle v-if="isConfirming" class="spin" :size="15" />
        <Upload v-else :size="15" />
        {{ isConfirming ? '确认中' : '确认上传' }}
      </button>
    </footer>
  </section>
</template>

<style scoped>
.confirm-file-list {
  display: grid;
  gap: 0;
  margin: 0;
  padding: 0;
  list-style: none;
}

.confirm-file-list li {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 10px 0;
  border-bottom: 1px solid var(--color-line-soft);
  color: #536076;
}

.confirm-file-list li:last-child {
  border-bottom: 0;
}

.confirm-file-list span {
  min-width: 0;
}

.confirm-file-list strong,
.confirm-file-list small {
  display: block;
}

.confirm-file-list strong {
  overflow: hidden;
  color: var(--color-ink);
  font-size: 10px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.confirm-file-list small {
  margin-top: 3px;
  color: var(--color-subtle);
  font-size: 8px;
}
</style>
