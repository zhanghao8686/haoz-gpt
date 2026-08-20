<script setup lang="ts">
import { computed, inject, ref } from 'vue'
import {
  ArrowRight,
  FileText,
  LoaderCircle,
  Trash2,
  Upload,
} from '@lucide/vue'
import { useRouter } from 'vue-router'
import { apiErrorMessage, apiRequest } from '../../../api'
import {
  knowledgeImportContextKey,
  type KnowledgeImportBatch,
  type KnowledgeImportFile,
} from './knowledgeImportContext'

const providedImportContext = inject(knowledgeImportContextKey)
if (!providedImportContext) {
  throw new Error('知识导入文件步骤缺少批次上下文')
}
const importContext = providedImportContext

const router = useRouter()
const selectedFiles = ref<File[]>([])
const fileInput = ref<HTMLInputElement>()
const isUploading = ref(false)
const removingFileIds = ref(new Set<number>())
const actionError = ref('')

const batch = computed(() => importContext.batch.value)
const canContinue = computed(() =>
  Boolean(batch.value?.files.length) && !isUploading.value && removingFileIds.value.size === 0,
)

/**
 * 保存本次选择的多份文件。
 *
 * @param event 文件输入事件
 */
function selectFiles(event: Event): void {
  selectedFiles.value = Array.from((event.target as HTMLInputElement).files ?? [])
  actionError.value = ''
}

/**
 * 上传当前选择的多份暂存文件。
 */
async function uploadFiles(): Promise<void> {
  const current = batch.value
  if (!current || !selectedFiles.value.length || isUploading.value) {
    return
  }
  isUploading.value = true
  actionError.value = ''
  const body = new FormData()
  selectedFiles.value.forEach(file => body.append('files', file))
  try {
    const updated = await apiRequest<KnowledgeImportBatch>(
      `/api/admin/v1/knowledge-import-batches/${current.id}/files`,
      { method: 'POST', body },
    )
    importContext.replaceBatch(updated)
    selectedFiles.value = []
    if (fileInput.value) {
      fileInput.value.value = ''
    }
  } catch (error) {
    actionError.value = apiErrorMessage(error, '上传暂存文件失败')
  } finally {
    isUploading.value = false
  }
}

/**
 * 移除一份已经暂存的文件。
 *
 * @param file 暂存文件
 */
async function removeFile(file: KnowledgeImportFile): Promise<void> {
  const current = batch.value
  if (!current || removingFileIds.value.size > 0) {
    return
  }
  removingFileIds.value = new Set([file.id])
  actionError.value = ''
  try {
    await apiRequest<void>(
      `/api/admin/v1/knowledge-import-batches/${current.id}/files/${file.id}`,
      { method: 'DELETE' },
    )
    importContext.replaceBatch({
      ...current,
      files: current.files.filter(candidate => candidate.id !== file.id),
    })
  } catch (error) {
    actionError.value = apiErrorMessage(error, `移除 ${file.fileName} 失败`)
  } finally {
    removingFileIds.value = new Set()
  }
}

/**
 * 进入参数设置步骤。
 */
async function continueToParameters(): Promise<void> {
  const current = batch.value
  if (!current || !canContinue.value) {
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
 * 将字节数格式化为文件大小。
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
</script>

<template>
  <section class="import-step">
    <header class="import-step__heading">
      <div>
        <h1>上传文件</h1>
        <p>选择一份或多份资料，文件会先暂存，确认导入前不会进入正式检索。</p>
      </div>
    </header>

    <div class="import-step__section">
      <label class="import-file-picker">
        <Upload :size="22" />
        <span>
          <strong>选择知识文件</strong>
          <small>支持 Markdown、TXT、PDF、DOCX，可同时选择多份文件</small>
        </span>
        <input
          ref="fileInput"
          data-testid="knowledge-import-file-input"
          type="file"
          name="knowledgeImportFiles"
          multiple
          accept=".md,.txt,.pdf,.docx,text/markdown,text/plain,application/pdf,application/vnd.openxmlformats-officedocument.wordprocessingml.document"
          @change="selectFiles"
        />
      </label>

      <div v-if="selectedFiles.length" class="import-selected-files">
        <span>{{ selectedFiles.length }} 份文件待上传</span>
        <strong>{{ selectedFiles.map(file => file.name).join('、') }}</strong>
      </div>

      <div class="import-upload-actions">
        <button
          type="button"
          class="import-button import-button--primary"
          data-testid="upload-import-files"
          :disabled="!selectedFiles.length || isUploading"
          @click="uploadFiles"
        >
          <LoaderCircle v-if="isUploading" class="spin" :size="15" />
          <Upload v-else :size="15" />
          {{ isUploading ? '上传中' : '上传所选文件' }}
        </button>
      </div>
      <p v-if="actionError" class="import-step__error" role="alert">{{ actionError }}</p>
    </div>

    <div class="import-step__section">
      <h2>已暂存文件</h2>
      <p>移除文件后，本批次的旧预览会失效，需要重新生成。</p>

      <div v-if="!batch?.files.length" class="import-files-empty">
        <FileText :size="22" />
        <strong>还没有暂存文件</strong>
        <span>选择文件并上传后继续设置处理参数。</span>
      </div>

      <div v-else class="import-file-table-wrap">
        <table>
          <thead>
            <tr>
              <th>文件</th>
              <th>大小</th>
              <th>校验</th>
              <th aria-label="操作" />
            </tr>
          </thead>
          <tbody>
            <tr v-for="file in batch.files" :key="file.id">
              <td>
                <strong>{{ file.fileName }}</strong>
                <small>{{ file.contentType }}</small>
              </td>
              <td>{{ formatFileSize(file.contentSize) }}</td>
              <td>{{ file.validationStatus === 'VALID' ? '已通过' : '待校验' }}</td>
              <td>
                <button
                  type="button"
                  class="import-file-remove"
                  :data-testid="`remove-import-file-${file.id}`"
                  :disabled="removingFileIds.size > 0"
                  :title="`移除 ${file.fileName}`"
                  :aria-label="`移除 ${file.fileName}`"
                  @click="removeFile(file)"
                >
                  <LoaderCircle
                    v-if="removingFileIds.has(file.id)"
                    class="spin"
                    :size="14"
                  />
                  <Trash2 v-else :size="14" />
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <footer class="import-step__actions">
      <button
        type="button"
        class="import-button import-button--primary"
        data-testid="files-next-button"
        :disabled="!canContinue"
        @click="continueToParameters"
      >
        参数设置
        <ArrowRight :size="15" />
      </button>
    </footer>
  </section>
</template>

<style scoped>
.import-file-picker {
  min-height: 112px;
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 20px;
  color: var(--color-accent-strong);
  background: #ffffff;
  border: 1px dashed #9fb0c8;
  border-radius: 7px;
  cursor: pointer;
}

.import-file-picker span {
  min-width: 0;
  flex: 1;
}

.import-file-picker strong,
.import-file-picker small {
  display: block;
}

.import-file-picker strong {
  color: var(--color-ink);
  font-size: 12px;
}

.import-file-picker small {
  margin-top: 5px;
  color: var(--color-muted);
  font-size: 9px;
}

.import-file-picker input {
  width: 1px;
  height: 1px;
  overflow: hidden;
  opacity: 0;
}

.import-selected-files {
  min-width: 0;
  display: flex;
  gap: 10px;
  margin-top: 10px;
  color: var(--color-muted);
  font-size: 9px;
}

.import-selected-files strong {
  min-width: 0;
  overflow: hidden;
  color: var(--color-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.import-upload-actions {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
}

.import-files-empty {
  min-height: 160px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 7px;
  color: var(--color-muted);
  font-size: 9px;
}

.import-files-empty strong {
  color: var(--color-ink);
  font-size: 11px;
}

.import-file-table-wrap {
  overflow-x: auto;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

table {
  width: 100%;
  min-width: 620px;
  border-collapse: collapse;
}

th,
td {
  padding: 11px 12px;
  border-bottom: 1px solid var(--color-line-soft);
  text-align: left;
  font-size: 9px;
}

th {
  color: var(--color-subtle);
  background: #fafbfc;
}

tbody tr:last-child td {
  border-bottom: 0;
}

td strong,
td small {
  display: block;
}

td strong {
  max-width: 360px;
  overflow: hidden;
  font-size: 10px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

td small {
  margin-top: 3px;
  color: var(--color-subtle);
}

td:last-child {
  text-align: right;
}

.import-file-remove {
  width: 30px;
  height: 30px;
  display: inline-grid;
  place-items: center;
  color: #b42318;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}
</style>
