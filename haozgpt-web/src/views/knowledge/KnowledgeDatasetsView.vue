<script setup lang="ts">
import { computed, inject, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import {
  CircleAlert,
  FileText,
  LoaderCircle,
  RefreshCw,
  RotateCcw,
  Trash2,
  Upload,
} from '@lucide/vue'
import { useRoute } from 'vue-router'
import { apiErrorMessage, apiRequest } from '../../api'
import { knowledgeContextKey } from './knowledgeContext'

type DocumentStatus =
  | 'UPLOADING'
  | 'PENDING'
  | 'PARSING'
  | 'CHUNKING'
  | 'INDEXING'
  | 'AVAILABLE'
  | 'FAILED'
  | 'DELETING'
  | 'DELETE_FAILED'

interface KnowledgeDocument {
  id: number
  knowledgeBaseId: number
  fileName: string
  contentType: string
  contentSize: number
  processingStatus: DocumentStatus
  failedStage?: string
  errorSummary?: string
  retryable: boolean
  activeIndexVersion?: number
  chunkCount: number
  attemptCount?: number
  maxAttempts?: number
  updatedAt?: string
}

const STATUS_LABELS: Record<DocumentStatus, string> = {
  UPLOADING: '上传中',
  PENDING: '待处理',
  PARSING: '解析中',
  CHUNKING: '分片中',
  INDEXING: '索引中',
  AVAILABLE: '可用',
  FAILED: '处理失败',
  DELETING: '删除中',
  DELETE_FAILED: '删除失败',
}

const STAGE_LABELS: Record<string, string> = {
  UPLOAD: '上传',
  PARSING: '解析',
  CHUNKING: '分片',
  INDEXING: '索引',
  CLEANING_VECTOR: '清理向量',
  CLEANING_OBJECT: '清理原文件',
  CLEANING_DATABASE: '清理数据库',
}

const POLLING_STATUSES = new Set<DocumentStatus>([
  'UPLOADING',
  'PENDING',
  'PARSING',
  'CHUNKING',
  'INDEXING',
  'DELETING',
])

const route = useRoute()
const knowledgeContext = inject(knowledgeContextKey)
const documents = ref<KnowledgeDocument[]>([])
const selectedFile = ref<File>()
const fileInput = ref<HTMLInputElement>()
const isLoading = ref(true)
const isRefreshing = ref(false)
const isUploading = ref(false)
const retryingDocumentIds = reactive(new Set<number>())
const deletingDocumentIds = reactive(new Set<number>())
const actionErrors = reactive<Record<number, string>>({})
const pageError = ref('')
const uploadError = ref('')
let pollTimer: ReturnType<typeof setTimeout> | undefined
let loadSequence = 0

const knowledgeId = computed(() => Number(route.params.knowledgeId))
const canUpload = computed(() => knowledgeContext?.knowledge.value?.status !== 'ARCHIVED')

/**
 * 清除下一次文档状态轮询。
 */
function clearPoll(): void {
  if (pollTimer !== undefined) {
    clearTimeout(pollTimer)
    pollTimer = undefined
  }
}

/**
 * 在存在处理中任务时安排下一次刷新。
 */
function schedulePoll(): void {
  clearPoll()
  if (!documents.value.some(document => POLLING_STATUSES.has(document.processingStatus))) {
    return
  }
  pollTimer = setTimeout(() => {
    void loadDocuments(false)
  }, 3000)
}

/**
 * 查询当前知识库的文档状态。
 *
 * @param showLoading 是否展示首次加载状态
 */
async function loadDocuments(showLoading = true): Promise<void> {
  const requestSequence = ++loadSequence
  const requestedKnowledgeId = knowledgeId.value
  if (showLoading) {
    isLoading.value = true
  }
  pageError.value = ''
  try {
    const response = await apiRequest<KnowledgeDocument[]>(
      `/api/admin/v1/knowledge-bases/${requestedKnowledgeId}/documents`,
    )
    if (requestSequence === loadSequence && requestedKnowledgeId === knowledgeId.value) {
      documents.value = response
      schedulePoll()
    }
  } catch (error) {
    if (requestSequence === loadSequence) {
      pageError.value = apiErrorMessage(error, '无法加载文档列表')
      clearPoll()
    }
  } finally {
    if (showLoading && requestSequence === loadSequence) {
      isLoading.value = false
    }
  }
}

/**
 * 手动刷新文档处理状态。
 */
async function refreshDocuments(): Promise<void> {
  if (isRefreshing.value) {
    return
  }
  isRefreshing.value = true
  try {
    await loadDocuments(false)
  } finally {
    isRefreshing.value = false
  }
}

/**
 * 保存用户选择的上传文件。
 *
 * @param event 文件输入事件
 */
function selectFile(event: Event): void {
  selectedFile.value = (event.target as HTMLInputElement).files?.[0]
  uploadError.value = ''
}

/**
 * 上传一份知识文档。
 */
async function uploadDocument(): Promise<void> {
  if (!selectedFile.value || isUploading.value || !canUpload.value) {
    return
  }
  isUploading.value = true
  uploadError.value = ''
  const body = new FormData()
  body.append('file', selectedFile.value)
  try {
    const created = await apiRequest<KnowledgeDocument>(
      `/api/admin/v1/knowledge-bases/${knowledgeId.value}/documents`,
      { method: 'POST', body },
    )
    documents.value.push(created)
    selectedFile.value = undefined
    if (fileInput.value) {
      fileInput.value.value = ''
    }
    schedulePoll()
  } catch (error) {
    uploadError.value = apiErrorMessage(error, '上传文档失败')
  } finally {
    isUploading.value = false
  }
}

/**
 * 使用接口返回值替换一条文档状态。
 *
 * @param updated 最新文档
 */
function replaceDocument(updated: KnowledgeDocument): void {
  const index = documents.value.findIndex(document => document.id === updated.id)
  if (index >= 0) {
    documents.value[index] = updated
  }
  schedulePoll()
}

/**
 * 重试处理失败或删除失败的文档。
 *
 * @param document 失败文档
 */
async function retryDocument(document: KnowledgeDocument): Promise<void> {
  if (retryingDocumentIds.size || deletingDocumentIds.size) {
    return
  }
  retryingDocumentIds.add(document.id)
  delete actionErrors[document.id]
  try {
    const updated = await apiRequest<KnowledgeDocument>(
      `/api/admin/v1/knowledge-documents/${document.id}/retry`,
      { method: 'POST' },
    )
    replaceDocument(updated)
  } catch (error) {
    actionErrors[document.id] = apiErrorMessage(error, '重试文档失败')
  } finally {
    retryingDocumentIds.delete(document.id)
  }
}

/**
 * 二次确认后发起文档异步删除。
 *
 * @param document 待删除文档
 */
async function deleteDocument(document: KnowledgeDocument): Promise<void> {
  if (retryingDocumentIds.size || deletingDocumentIds.size || !confirm(
    `删除文档“${document.fileName}”？文档会立即退出检索，并异步清理原文件、分片和向量数据。`,
  )) {
    return
  }
  deletingDocumentIds.add(document.id)
  delete actionErrors[document.id]
  try {
    const updated = await apiRequest<KnowledgeDocument>(
      `/api/admin/v1/knowledge-documents/${document.id}`,
      { method: 'DELETE' },
    )
    replaceDocument(updated)
  } catch (error) {
    actionErrors[document.id] = apiErrorMessage(error, '删除文档失败')
  } finally {
    deletingDocumentIds.delete(document.id)
  }
}

/**
 * 返回文档状态中文名称。
 *
 * @param status 文档状态
 * @return 中文状态
 */
function statusLabel(status: DocumentStatus): string {
  return STATUS_LABELS[status]
}

/**
 * 返回失败阶段中文名称。
 *
 * @param stage 失败阶段
 * @return 中文阶段
 */
function stageLabel(stage?: string): string {
  return stage ? (STAGE_LABELS[stage] ?? stage) : '未知'
}

/**
 * 将字节数格式化为紧凑文件大小。
 *
 * @param size 字节数
 * @return 文件大小
 */
function formatFileSize(size: number): string {
  if (size < 1024) {
    return `${size} B`
  }
  if (size < 1024 * 1024) {
    return `${(size / 1024).toFixed(1)} KB`
  }
  return `${(size / 1024 / 1024).toFixed(1)} MB`
}

/**
 * 格式化文档更新时间。
 *
 * @param value ISO 时间
 * @return 本地时间
 */
function formatUpdatedAt(value?: string): string {
  return value
    ? new Intl.DateTimeFormat('zh-CN', {
        dateStyle: 'short',
        timeStyle: 'short',
      }).format(new Date(value))
    : '-'
}

onMounted(() => loadDocuments())
onUnmounted(clearPoll)
watch(knowledgeId, () => loadDocuments())
</script>

<template>
  <section class="datasets-page">
    <header class="datasets-page__header">
      <div>
        <span>DATASETS</span>
        <h1>数据集</h1>
        <p>上传资料并观察解析、分片和索引处理状态。</p>
      </div>
      <button
        type="button"
        data-testid="refresh-knowledge-button"
        title="刷新文档状态"
        aria-label="刷新文档状态"
        :disabled="isRefreshing"
        @click="refreshDocuments"
      >
        <RefreshCw :class="{ spin: isRefreshing }" :size="15" />
        刷新
      </button>
    </header>

    <div
      v-if="knowledgeContext?.knowledge.value?.embeddingRebuildStatus !== 'IDLE'"
      class="rebuild-status"
      :class="{
        'rebuild-status--failed':
          knowledgeContext?.knowledge.value?.embeddingRebuildStatus === 'FAILED',
      }"
      data-testid="embedding-rebuild-status"
      role="status"
    >
      <CircleAlert
        v-if="knowledgeContext?.knowledge.value?.embeddingRebuildStatus === 'FAILED'"
        :size="16"
      />
      <LoaderCircle v-else class="spin" :size="16" />
      <span>
        <strong>
          {{ knowledgeContext?.knowledge.value?.embeddingRebuildStatus === 'FAILED'
            ? '索引重建失败'
            : '索引重建中' }}
        </strong>
        <small>
          {{ knowledgeContext?.knowledge.value?.embeddingRebuildErrorSummary
            || '新索引可用前继续使用当前活动版本。' }}
        </small>
      </span>
    </div>

    <form class="upload-form" data-testid="upload-form" @submit.prevent="uploadDocument">
      <label>
        <FileText :size="18" />
        <span>
          <strong>{{ selectedFile?.name ?? '选择文档' }}</strong>
          <small>支持 MD、TXT、PDF、DOCX</small>
        </span>
        <input
          ref="fileInput"
          name="documentFile"
          type="file"
          accept=".md,.txt,.pdf,.docx,text/markdown,text/plain,application/pdf,application/vnd.openxmlformats-officedocument.wordprocessingml.document"
          required
          :disabled="!canUpload"
          @change="selectFile"
        />
      </label>
      <button type="submit" :disabled="isUploading || !selectedFile || !canUpload">
        <LoaderCircle v-if="isUploading" class="spin" :size="15" />
        <Upload v-else :size="15" />
        {{ isUploading ? '上传中' : '上传文档' }}
      </button>
      <p v-if="!canUpload" class="upload-form__hint">已归档知识库不能继续上传文档。</p>
      <p v-if="uploadError" class="datasets-page__error" role="alert">{{ uploadError }}</p>
    </form>

    <p v-if="pageError" class="datasets-page__error" role="alert">{{ pageError }}</p>

    <div v-if="isLoading" class="datasets-page__state" aria-live="polite">
      <LoaderCircle class="spin" :size="20" />
      正在加载文档
    </div>

    <div v-else-if="!documents.length" class="datasets-page__state">
      <FileText :size="24" />
      <strong>还没有文档</strong>
      <span>上传文档后可以在这里观察处理阶段。</span>
    </div>

    <div v-else class="document-table-wrap">
      <table>
        <thead>
          <tr>
            <th>文档</th>
            <th>大小</th>
            <th>处理状态</th>
            <th>分片</th>
            <th>索引版本</th>
            <th>更新时间</th>
            <th aria-label="操作" />
          </tr>
        </thead>
        <tbody>
          <tr v-for="document in documents" :key="document.id">
            <td>
              <strong>{{ document.fileName }}</strong>
              <small>{{ document.contentType }}</small>
            </td>
            <td>{{ formatFileSize(document.contentSize) }}</td>
            <td>
              <div
                class="document-status"
                :class="`document-status--${document.processingStatus.toLowerCase()}`"
                :data-testid="`document-status-${document.id}`"
                :role="['FAILED', 'DELETE_FAILED'].includes(document.processingStatus)
                  ? 'alert'
                  : 'status'"
              >
                <CircleAlert
                  v-if="['FAILED', 'DELETE_FAILED'].includes(document.processingStatus)"
                  :size="14"
                />
                <LoaderCircle
                  v-else-if="POLLING_STATUSES.has(document.processingStatus)"
                  class="spin"
                  :size="14"
                />
                <span>
                  <strong>{{ statusLabel(document.processingStatus) }}</strong>
                  <small v-if="document.failedStage || document.errorSummary">
                    <template v-if="document.failedStage">
                      {{ stageLabel(document.failedStage) }}
                    </template>
                    <template v-if="document.errorSummary">
                      · {{ document.errorSummary }}
                    </template>
                  </small>
                  <small
                    v-if="['FAILED', 'DELETE_FAILED'].includes(document.processingStatus)
                      && document.maxAttempts"
                  >
                    已尝试 {{ document.attemptCount ?? 0 }}/{{ document.maxAttempts }} 次
                  </small>
                  <small v-if="actionErrors[document.id]">{{ actionErrors[document.id] }}</small>
                </span>
              </div>
            </td>
            <td>{{ document.chunkCount }}</td>
            <td>{{ document.activeIndexVersion ? `v${document.activeIndexVersion}` : '-' }}</td>
            <td>{{ formatUpdatedAt(document.updatedAt) }}</td>
            <td class="row-actions">
              <button
                v-if="document.retryable"
                type="button"
                :data-testid="`retry-document-${document.id}`"
                :title="`重试 ${document.fileName}`"
                :aria-label="`重试 ${document.fileName}`"
                :disabled="retryingDocumentIds.size > 0 || deletingDocumentIds.size > 0"
                @click="retryDocument(document)"
              >
                <LoaderCircle
                  v-if="retryingDocumentIds.has(document.id)"
                  class="spin"
                  :size="14"
                />
                <RotateCcw v-else :size="14" />
                <span>重试</span>
              </button>
              <button
                v-if="['AVAILABLE', 'FAILED'].includes(document.processingStatus)"
                type="button"
                :data-testid="`delete-document-${document.id}`"
                :title="`删除 ${document.fileName}`"
                :aria-label="`删除 ${document.fileName}`"
                :disabled="retryingDocumentIds.size > 0 || deletingDocumentIds.size > 0"
                @click="deleteDocument(document)"
              >
                <LoaderCircle
                  v-if="deletingDocumentIds.has(document.id)"
                  class="spin"
                  :size="14"
                />
                <Trash2 v-else :size="14" />
                <span>删除</span>
              </button>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </section>
</template>

<style scoped>
.datasets-page {
  height: 100%;
  overflow: auto;
  padding: 24px 28px 44px;
  color: var(--color-ink);
}

.datasets-page__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 18px;
  padding-bottom: 18px;
  border-bottom: 1px solid var(--color-line);
}

.datasets-page__header > div > span {
  color: var(--color-accent-strong);
  font-size: 9px;
  font-weight: 800;
}

.datasets-page__header h1 {
  margin: 5px 0 0;
  font-size: 20px;
}

.datasets-page__header p {
  margin: 6px 0 0;
  color: var(--color-muted);
  font-size: 10px;
}

.datasets-page__header button,
.upload-form > button,
.row-actions button {
  min-height: 34px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 0 10px;
  color: #4f5b6d;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
  font-size: 9px;
  font-weight: 750;
}

.rebuild-status {
  display: flex;
  align-items: center;
  gap: 9px;
  margin-top: 14px;
  padding: 10px 12px;
  color: #17685f;
  background: #eaf7f4;
  border-left: 3px solid #35a58f;
}

.rebuild-status--failed {
  color: #b42318;
  background: #fff0ed;
  border-left-color: #d92d20;
}

.rebuild-status strong,
.rebuild-status small {
  display: block;
}

.rebuild-status strong {
  font-size: 10px;
}

.rebuild-status small {
  margin-top: 2px;
  font-size: 9px;
}

.upload-form {
  display: grid;
  grid-template-columns: minmax(260px, 1fr) auto;
  gap: 10px;
  margin: 16px 0;
}

.upload-form > label {
  min-height: 50px;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 12px;
  color: var(--color-muted);
  background: #ffffff;
  border: 1px dashed #b8c2d1;
  border-radius: 6px;
  cursor: pointer;
}

.upload-form label > span {
  min-width: 0;
  flex: 1;
}

.upload-form strong,
.upload-form small {
  display: block;
}

.upload-form strong {
  overflow: hidden;
  color: var(--color-ink);
  font-size: 10px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.upload-form small {
  margin-top: 3px;
  font-size: 9px;
}

.upload-form input {
  width: 1px;
  height: 1px;
  overflow: hidden;
  opacity: 0;
}

.upload-form > button {
  align-self: stretch;
  color: #ffffff;
  background: var(--color-accent-strong);
  border-color: var(--color-accent-strong);
}

.upload-form__hint,
.datasets-page__error {
  grid-column: 1 / -1;
  margin: 0;
  color: var(--color-muted);
  font-size: 9px;
}

.datasets-page__error {
  color: var(--color-danger);
}

.document-table-wrap {
  overflow-x: auto;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

table {
  width: 100%;
  min-width: 900px;
  border-collapse: collapse;
}

th,
td {
  padding: 11px 12px;
  border-bottom: 1px solid var(--color-line);
  text-align: left;
  vertical-align: middle;
  font-size: 9px;
}

th {
  color: var(--color-subtle);
  background: #fafbfc;
  font-weight: 750;
}

tbody tr:last-child td {
  border-bottom: 0;
}

td > strong,
td > small {
  display: block;
}

td > strong {
  max-width: 260px;
  overflow: hidden;
  font-size: 10px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

td > small {
  margin-top: 3px;
  color: var(--color-subtle);
}

.document-status {
  min-width: 140px;
  display: flex;
  align-items: flex-start;
  gap: 6px;
  color: #17685f;
}

.document-status--failed,
.document-status--delete_failed {
  color: #b42318;
}

.document-status strong,
.document-status small {
  display: block;
}

.document-status small {
  max-width: 260px;
  margin-top: 3px;
  font-size: 8px;
  line-height: 1.45;
}

.row-actions {
  display: flex;
  justify-content: flex-end;
  gap: 6px;
}

.row-actions button:last-child {
  color: #b42318;
}

.datasets-page__state {
  min-height: 260px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--color-muted);
  font-size: 10px;
}

.datasets-page__state strong {
  color: var(--color-ink);
  font-size: 13px;
}

@media (max-width: 760px) {
  .datasets-page {
    padding: 18px 14px 36px;
  }

  .datasets-page__header p {
    display: none;
  }

  .upload-form {
    grid-template-columns: 1fr;
  }
}
</style>
