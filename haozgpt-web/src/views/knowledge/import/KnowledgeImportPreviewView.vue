<script setup lang="ts">
import { computed, inject, onUnmounted, ref, watch } from 'vue'
import {
  ArrowLeft,
  ArrowRight,
  ChevronLeft,
  ChevronRight,
  CircleAlert,
  FileText,
  LoaderCircle,
  RefreshCw,
} from '@lucide/vue'
import { useRouter } from 'vue-router'
import { apiErrorMessage, apiRequest } from '../../../api'
import {
  knowledgeImportContextKey,
  type KnowledgeImportBatch,
  type KnowledgePreviewPage,
} from './knowledgeImportContext'

const providedImportContext = inject(knowledgeImportContextKey)
if (!providedImportContext) {
  throw new Error('知识导入预览步骤缺少批次上下文')
}
const importContext = providedImportContext

const router = useRouter()
const preview = ref<KnowledgePreviewPage>()
const selectedFileId = ref<number>()
const currentPage = ref(1)
const pageSize = 20
const isLoadingPreview = ref(false)
const isRetrying = ref(false)
const actionError = ref('')
let previewRequestSequence = 0
let pollTimer: ReturnType<typeof setTimeout> | undefined

const batch = computed(() => importContext.batch.value)
const totalPages = computed(() =>
  Math.max(1, Math.ceil((preview.value?.total ?? 0) / pageSize)),
)
const parserSummary = computed(() => {
  const current = batch.value
  if (!current || current.parserType !== 'MINERU') {
    return '本地解析'
  }
  return current.parserFallbackPolicy === 'LOCAL'
    ? 'MinerU · 失败时回退本地解析'
    : 'MinerU · 失败时终止处理'
})

/**
 * 清除预览状态轮询。
 */
function clearPoll(): void {
  if (pollTimer !== undefined) {
    clearTimeout(pollTimer)
    pollTimer = undefined
  }
}

/**
 * 在预览任务执行期间刷新批次状态。
 */
function schedulePoll(): void {
  clearPoll()
  if (batch.value?.status !== 'PREVIEWING') {
    return
  }
  pollTimer = setTimeout(async () => {
    const updated = await importContext.reloadBatch()
    if (updated?.status === 'PREVIEWING') {
      schedulePoll()
    }
  }, 1500)
}

/**
 * 读取当前文件的预览分页。
 */
async function loadPreview(): Promise<void> {
  const current = batch.value
  if (!current
    || current.previewGeneration <= 0
    || !selectedFileId.value
    || current.status === 'PREVIEWING') {
    return
  }
  const sequence = ++previewRequestSequence
  isLoadingPreview.value = true
  actionError.value = ''
  try {
    const result = await apiRequest<KnowledgePreviewPage>(
      `/api/admin/v1/knowledge-import-batches/${current.id}/preview`
      + `?fileId=${selectedFileId.value}&page=${currentPage.value}&size=${pageSize}`,
    )
    if (sequence === previewRequestSequence) {
      preview.value = result
    }
  } catch (error) {
    if (sequence === previewRequestSequence) {
      actionError.value = apiErrorMessage(error, '无法加载知识预览')
      preview.value = undefined
    }
  } finally {
    if (sequence === previewRequestSequence) {
      isLoadingPreview.value = false
    }
  }
}

/**
 * 响应批次状态变化并恢复文件选择。
 *
 * @param current 最新批次
 */
function synchronizeBatch(current?: KnowledgeImportBatch): void {
  if (!current) {
    return
  }
  if (!current.files.some(file => file.id === selectedFileId.value)) {
    selectedFileId.value = current.files[0]?.id
    currentPage.value = 1
  }
  if (current.status === 'PREVIEWING') {
    preview.value = undefined
    schedulePoll()
    return
  }
  clearPoll()
  if (['READY', 'PREVIEW_FAILED'].includes(current.status)) {
    void loadPreview()
  }
}

/**
 * 选择一份文件并读取第一页预览。
 *
 * @param fileId 文件主键
 */
function selectFile(fileId: number): void {
  if (selectedFileId.value === fileId) {
    return
  }
  selectedFileId.value = fileId
  currentPage.value = 1
  void loadPreview()
}

/**
 * 切换预览分页。
 *
 * @param page 目标页码
 */
function changePage(page: number): void {
  if (page < 1 || page > totalPages.value || page === currentPage.value) {
    return
  }
  currentPage.value = page
  void loadPreview()
}

/**
 * 重试当前代次的失败预览。
 */
async function retryPreview(): Promise<void> {
  const current = batch.value
  if (!current || isRetrying.value) {
    return
  }
  isRetrying.value = true
  actionError.value = ''
  try {
    const updated = await apiRequest<KnowledgeImportBatch>(
      `/api/admin/v1/knowledge-import-batches/${current.id}/preview`,
      { method: 'POST' },
    )
    importContext.replaceBatch(updated)
    schedulePoll()
  } catch (error) {
    actionError.value = apiErrorMessage(error, '重试知识预览失败')
  } finally {
    isRetrying.value = false
  }
}

/**
 * 返回参数步骤修改设置。
 */
async function backToParameters(): Promise<void> {
  const current = batch.value
  if (!current) {
    return
  }
  await router.push({
    name: 'knowledge-import-parameters',
    params: {
      knowledgeId: String(current.knowledgeBaseId),
      batchId: String(current.id),
    },
  })
}

/**
 * 进入确认上传步骤。
 */
async function continueToConfirm(): Promise<void> {
  const current = batch.value
  if (!current || current.status !== 'READY') {
    return
  }
  await router.push({
    name: 'knowledge-import-confirm',
    params: {
      knowledgeId: String(current.knowledgeBaseId),
      batchId: String(current.id),
    },
  })
}

/**
 * 返回预览项的来源位置。
 *
 * @param pageNumber PDF 页码
 * @param chunkNumber 分片序号
 * @return 来源位置
 */
function sourceLocation(pageNumber: number | undefined, chunkNumber: number): string {
  return [
    pageNumber ? `第 ${pageNumber} 页` : '',
    `分片 ${chunkNumber}`,
  ].filter(Boolean).join(' · ')
}

watch(batch, synchronizeBatch, { immediate: true })
onUnmounted(clearPoll)
</script>

<template>
  <section class="import-step import-preview-step">
    <header class="import-step__heading">
      <div>
        <h1>数据预览</h1>
        <p>核对分片或问答对及其原文来源。返回修改参数后会生成新的预览代次。</p>
        <small class="preview-parser">{{ parserSummary }}</small>
      </div>
      <button
        v-if="batch?.status === 'PREVIEW_FAILED'"
        type="button"
        class="import-button"
        data-testid="retry-preview-button"
        :disabled="isRetrying"
        @click="retryPreview"
      >
        <LoaderCircle v-if="isRetrying" class="spin" :size="14" />
        <RefreshCw v-else :size="14" />
        重试
      </button>
    </header>

    <div
      v-if="batch?.status === 'PREVIEWING'"
      class="preview-processing"
      role="status"
    >
      <LoaderCircle class="spin" :size="22" />
      <strong>正在生成预览</strong>
      <span>服务端正在解析文件、生成分片并准备来源信息。</span>
    </div>

    <div
      v-else-if="batch?.status === 'PREVIEW_FAILED'"
      class="preview-processing preview-processing--failed"
      role="alert"
    >
      <CircleAlert :size="22" />
      <strong>部分文件预览失败</strong>
      <span>{{ batch.errorSummary || '检查文件后重试，或返回参数设置进行修改。' }}</span>
    </div>

    <div v-if="batch && batch.status !== 'PREVIEWING'" class="preview-workspace">
      <aside class="preview-files" aria-label="预览文件">
        <button
          v-for="file in batch.files"
          :key="file.id"
          type="button"
          :class="{ 'preview-files__item--active': selectedFileId === file.id }"
          :data-testid="`preview-file-${file.id}`"
          @click="selectFile(file.id)"
        >
          <FileText :size="15" />
          <span>
            <strong>{{ file.fileName }}</strong>
            <small>
              <template v-if="file.previewStatus === 'FAILED'">预览失败</template>
              <template v-else>
                {{ file.previewItemCount }} 项
                <template v-if="file.qaPairCount"> · {{ file.qaPairCount }} 个问答</template>
              </template>
            </small>
            <small
              v-if="file.errorSummary"
              class="preview-files__error"
              role="alert"
            >
              {{ file.errorSummary }}
            </small>
          </span>
        </button>
      </aside>

      <section class="preview-content">
        <div v-if="isLoadingPreview" class="preview-content__state">
          <LoaderCircle class="spin" :size="20" />
          正在加载预览
        </div>
        <div v-else-if="!preview?.items.length" class="preview-content__state">
          <FileText :size="22" />
          当前文件没有可展示的预览数据
        </div>
        <ol v-else class="preview-items">
          <li
            v-for="item in preview.items"
            :key="item.id"
            :class="{ 'preview-item--failed': item.validationStatus === 'FAILED' }"
          >
            <header>
              <strong>
                {{ item.itemType === 'QA' ? `问答 ${item.itemNumber}` : `分片 ${item.itemNumber}` }}
              </strong>
              <span>
                {{ sourceLocation(item.pageNumber, item.sourceChunkNumber) }}
                <template v-if="item.tokenCount"> · {{ item.tokenCount }} Tokens</template>
              </span>
            </header>
            <p v-if="item.headingPath" class="preview-item__path">
              {{ item.headingPath }}
            </p>
            <template v-if="item.itemType === 'QA'">
              <dl class="preview-qa">
                <div>
                  <dt>问题</dt>
                  <dd>{{ item.question }}</dd>
                </div>
                <div>
                  <dt>答案</dt>
                  <dd>{{ item.answer }}</dd>
                </div>
                <div>
                  <dt>原文来源</dt>
                  <dd>{{ item.sourceExcerpt || item.content }}</dd>
                </div>
              </dl>
            </template>
            <p v-else class="preview-item__content">{{ item.content }}</p>
            <p v-if="item.errorSummary" class="import-step__error">{{ item.errorSummary }}</p>
          </li>
        </ol>

        <footer v-if="preview && preview.total > pageSize" class="preview-pagination">
          <button
            type="button"
            title="上一页"
            aria-label="上一页"
            :disabled="currentPage <= 1"
            @click="changePage(currentPage - 1)"
          >
            <ChevronLeft :size="15" />
          </button>
          <span>第 {{ currentPage }} / {{ totalPages }} 页</span>
          <button
            type="button"
            title="下一页"
            aria-label="下一页"
            :disabled="currentPage >= totalPages"
            @click="changePage(currentPage + 1)"
          >
            <ChevronRight :size="15" />
          </button>
        </footer>
      </section>
    </div>

    <p v-if="actionError" class="import-step__error" role="alert">{{ actionError }}</p>

    <footer class="import-step__actions">
      <button type="button" class="import-button" @click="backToParameters">
        <ArrowLeft :size="15" />
        返回修改
      </button>
      <button
        type="button"
        class="import-button import-button--primary"
        data-testid="preview-next-button"
        :disabled="batch?.status !== 'READY'"
        @click="continueToConfirm"
      >
        确认信息
        <ArrowRight :size="15" />
      </button>
    </footer>
  </section>
</template>

<style scoped>
.preview-parser {
  display: block;
  width: fit-content;
  margin-top: 7px;
  padding: 3px 7px;
  color: #285b55;
  background: #e6f3f0;
  border-radius: 4px;
  font-size: 9px;
}
</style>

<style scoped>
.preview-processing {
  min-height: 180px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 7px;
  color: #17685f;
}

.preview-processing strong {
  color: var(--color-ink);
  font-size: 12px;
}

.preview-processing span {
  color: var(--color-muted);
  font-size: 9px;
}

.preview-processing--failed {
  color: #b42318;
}

.preview-workspace {
  min-height: 460px;
  display: grid;
  grid-template-columns: 230px minmax(0, 1fr);
  margin-top: 18px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
  overflow: hidden;
}

.preview-files {
  min-width: 0;
  padding: 8px;
  background: #f8fafc;
  border-right: 1px solid var(--color-line);
}

.preview-files button {
  width: 100%;
  min-width: 0;
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 10px;
  color: #5b6679;
  background: transparent;
  border: 0;
  border-radius: 6px;
  text-align: left;
}

.preview-files button.preview-files__item--active {
  color: var(--color-accent-strong);
  background: #eaf0ff;
}

.preview-files span {
  min-width: 0;
}

.preview-files strong,
.preview-files small {
  display: block;
}

.preview-files strong {
  overflow: hidden;
  font-size: 10px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.preview-files small {
  margin-top: 4px;
  font-size: 8px;
}

.preview-files .preview-files__error {
  overflow-wrap: anywhere;
  color: var(--color-danger);
  line-height: 1.45;
}

.preview-content {
  min-width: 0;
  display: grid;
  grid-template-rows: minmax(0, 1fr) auto;
}

.preview-content__state {
  min-height: 360px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 7px;
  color: var(--color-muted);
  font-size: 9px;
}

.preview-items {
  min-width: 0;
  margin: 0;
  padding: 8px 18px 22px;
  list-style: none;
}

.preview-items li {
  padding: 15px 0;
  border-bottom: 1px solid var(--color-line-soft);
}

.preview-items li:last-child {
  border-bottom: 0;
}

.preview-items header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.preview-items header strong {
  font-size: 10px;
}

.preview-items header span {
  color: var(--color-subtle);
  font-size: 8px;
}

.preview-item__path,
.preview-item__content {
  margin: 9px 0 0;
  font-size: 10px;
  line-height: 1.65;
  white-space: pre-wrap;
}

.preview-item__path {
  color: var(--color-accent-strong);
  font-size: 9px;
}

.preview-qa {
  margin: 8px 0 0;
}

.preview-qa > div {
  display: grid;
  grid-template-columns: 72px minmax(0, 1fr);
  gap: 10px;
  padding: 7px 0;
}

.preview-qa dt {
  color: var(--color-subtle);
  font-size: 8px;
}

.preview-qa dd {
  margin: 0;
  font-size: 10px;
  line-height: 1.6;
  white-space: pre-wrap;
}

.preview-item--failed {
  color: #b42318;
}

.preview-pagination {
  min-height: 48px;
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 9px;
  padding: 0 16px;
  border-top: 1px solid var(--color-line);
  color: var(--color-muted);
  font-size: 9px;
}

.preview-pagination button {
  width: 30px;
  height: 30px;
  display: grid;
  place-items: center;
  color: #536076;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

@media (max-width: 760px) {
  .preview-workspace {
    grid-template-columns: 1fr;
  }

  .preview-files {
    display: flex;
    overflow-x: auto;
    border-right: 0;
    border-bottom: 1px solid var(--color-line);
  }

  .preview-files button {
    width: 180px;
    flex: 0 0 auto;
  }

  .preview-qa > div {
    grid-template-columns: 1fr;
    gap: 4px;
  }
}
</style>
