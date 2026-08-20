<script setup lang="ts">
import { computed, provide, ref, watch } from 'vue'
import {
  ArrowLeft,
  Check,
  Database,
  LoaderCircle,
  Trash2,
} from '@lucide/vue'
import {
  onBeforeRouteLeave,
  useRoute,
  useRouter,
  type RouteLocationRaw,
} from 'vue-router'
import { apiErrorMessage, apiRequest } from '../../../api'
import {
  knowledgeImportContextKey,
  type KnowledgeImportBatch,
} from './knowledgeImportContext'
import './knowledgeImport.css'

const route = useRoute()
const router = useRouter()
const batch = ref<KnowledgeImportBatch>()
const isLoading = ref(true)
const isAbandoning = ref(false)
const pageError = ref('')
let requestSequence = 0
let creatingBatch = false
let routeLeaveAllowed = false

const knowledgeId = computed(() => Number(route.params.knowledgeId))
const batchId = computed(() => {
  const value = Number(route.params.batchId)
  return Number.isSafeInteger(value) && value > 0 ? value : undefined
})

const steps = [
  { key: 'files', label: '上传文件', routeName: 'knowledge-import-files' },
  { key: 'parameters', label: '参数设置', routeName: 'knowledge-import-parameters' },
  { key: 'preview', label: '数据预览', routeName: 'knowledge-import-preview' },
  { key: 'confirm', label: '确认上传', routeName: 'knowledge-import-confirm' },
] as const

const currentStepIndex = computed(() => {
  const currentName = String(route.name ?? '')
  const index = steps.findIndex(step => step.routeName === currentName)
  return Math.max(0, index)
})

const mutableBatch = computed(() =>
  batch.value && !['CONFIRMED', 'ABANDONED', 'EXPIRED'].includes(batch.value.status),
)

/**
 * 使用接口响应替换当前批次。
 *
 * @param value 最新批次
 */
function replaceBatch(value: KnowledgeImportBatch): void {
  batch.value = value
  pageError.value = ''
}

/**
 * 查询当前路由批次。
 *
 * @return 最新批次
 */
async function reloadBatch(): Promise<KnowledgeImportBatch | undefined> {
  if (!batchId.value) {
    return batch.value
  }
  const sequence = ++requestSequence
  try {
    const response = await apiRequest<KnowledgeImportBatch>(
      `/api/admin/v1/knowledge-import-batches/${batchId.value}`,
    )
    if (sequence !== requestSequence) {
      return batch.value
    }
    if (response.knowledgeBaseId !== knowledgeId.value) {
      pageError.value = '导入批次不属于当前知识库'
      batch.value = undefined
      return undefined
    }
    replaceBatch(response)
    return response
  } catch (error) {
    if (sequence === requestSequence) {
      pageError.value = apiErrorMessage(error, '无法恢复知识导入批次')
      batch.value = undefined
    }
    return undefined
  }
}

/**
 * 创建导入批次并进入文件步骤。
 */
async function createBatch(): Promise<void> {
  if (creatingBatch) {
    return
  }
  creatingBatch = true
  isLoading.value = true
  pageError.value = ''
  try {
    const created = await apiRequest<KnowledgeImportBatch>(
      `/api/admin/v1/knowledge-bases/${knowledgeId.value}/import-batches`,
      { method: 'POST' },
    )
    replaceBatch(created)
    await router.replace({
      name: 'knowledge-import-files',
      params: {
        knowledgeId: String(knowledgeId.value),
        batchId: String(created.id),
      },
    })
  } catch (error) {
    pageError.value = apiErrorMessage(error, '无法创建知识导入批次')
  } finally {
    creatingBatch = false
    isLoading.value = false
  }
}

/**
 * 根据路由创建或恢复导入批次。
 */
async function synchronizeRoute(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  if (!batchId.value) {
    batch.value = undefined
    await createBatch()
    return
  }
  if (batch.value?.id !== batchId.value
    || batch.value.knowledgeBaseId !== knowledgeId.value) {
    batch.value = undefined
    await reloadBatch()
  }
  await restoreAccessibleRoute()
  isLoading.value = false
}

/**
 * 判断指定步骤当前是否可以进入。
 *
 * @param index 步骤下标
 * @return 是否允许进入
 */
function canOpenStep(index: number): boolean {
  const current = batch.value
  if (!current) {
    return false
  }
  if (index === 0) {
    return true
  }
  if (index === 1) {
    return current.files.length > 0
  }
  if (index === 2) {
    return current.previewGeneration > 0
      || ['CONFIGURED', 'PREVIEWING', 'READY', 'PREVIEW_FAILED', 'CONFIRMED']
        .includes(current.status)
  }
  return ['READY', 'CONFIRMED'].includes(current.status)
}

/**
 * 返回步骤路由。
 *
 * @param routeName 步骤路由名称
 * @return 路由位置
 */
function stepRoute(routeName: string): RouteLocationRaw {
  return {
    name: routeName,
    params: {
      knowledgeId: String(knowledgeId.value),
      batchId: String(batch.value?.id ?? batchId.value),
    },
  }
}

/**
 * 将不可访问的深层地址恢复到当前批次最近可用的步骤。
 */
async function restoreAccessibleRoute(): Promise<void> {
  const current = batch.value
  if (!current) {
    return
  }
  if (['CONFIRMED', 'ABANDONED', 'EXPIRED'].includes(current.status)) {
    await backToDatasets()
    return
  }
  const currentIndex = steps.findIndex(step => step.routeName === route.name)
  if (currentIndex < 0 || canOpenStep(currentIndex)) {
    return
  }
  let targetIndex = 0
  for (let index = steps.length - 1; index >= 0; index--) {
    if (canOpenStep(index)) {
      targetIndex = index
      break
    }
  }
  await router.replace(stepRoute(steps[Math.max(0, targetIndex)].routeName))
}

/**
 * 进入已经可用的步骤。
 *
 * @param index 步骤下标
 * @param routeName 路由名称
 */
async function openStep(index: number, routeName: string): Promise<void> {
  if (canOpenStep(index)) {
    await router.push(stepRoute(routeName))
  }
}

/**
 * 允许下一次离开向导不再弹出确认。
 */
function allowRouteLeave(): void {
  routeLeaveAllowed = true
}

/**
 * 返回当前知识库数据集。
 */
async function backToDatasets(): Promise<void> {
  await router.push({
    name: 'knowledge-datasets',
    params: { knowledgeId: String(knowledgeId.value) },
  })
}

/**
 * 确认后放弃当前批次并返回数据集。
 */
async function abandonBatch(): Promise<void> {
  const current = batch.value
  if (!current || isAbandoning.value || !confirm(
    '放弃本次导入？暂存文件和预览数据将被删除。',
  )) {
    return
  }
  isAbandoning.value = true
  pageError.value = ''
  try {
    await apiRequest<void>(
      `/api/admin/v1/knowledge-import-batches/${current.id}`,
      { method: 'DELETE' },
    )
    allowRouteLeave()
    await backToDatasets()
  } catch (error) {
    pageError.value = apiErrorMessage(error, '放弃知识导入失败')
  } finally {
    isAbandoning.value = false
  }
}

provide(knowledgeImportContextKey, {
  batch,
  isLoading,
  pageError,
  replaceBatch,
  reloadBatch,
  allowRouteLeave,
})

watch(
  () => [route.params.knowledgeId, route.params.batchId],
  () => {
    void synchronizeRoute()
  },
  { immediate: true },
)

onBeforeRouteLeave(to => {
  if (routeLeaveAllowed
    || String(to.name ?? '').startsWith('knowledge-import-')
    || !mutableBatch.value) {
    return true
  }
  return confirm('离开导入向导？当前批次会保留，可通过当前地址继续。')
})
</script>

<template>
  <section class="knowledge-import-wizard" data-testid="knowledge-import-wizard">
    <header class="knowledge-import-wizard__header">
      <div class="knowledge-import-wizard__title">
        <button
          type="button"
          title="返回数据集"
          aria-label="返回数据集"
          @click="backToDatasets"
        >
          <ArrowLeft :size="16" />
        </button>
        <span><Database :size="18" /></span>
        <div>
          <strong>导入知识数据</strong>
          <small>
            知识库 #{{ knowledgeId }}
            <template v-if="batch"> · 批次 #{{ batch.id }}</template>
          </small>
        </div>
      </div>
      <div class="knowledge-import-wizard__header-actions">
        <button
          v-if="mutableBatch"
          type="button"
          data-testid="abandon-import-button"
          :disabled="isAbandoning"
          @click="abandonBatch"
        >
          <LoaderCircle v-if="isAbandoning" class="spin" :size="14" />
          <Trash2 v-else :size="14" />
          <span>{{ isAbandoning ? '放弃中' : '放弃导入' }}</span>
        </button>
      </div>
    </header>

    <nav class="knowledge-import-wizard__steps" aria-label="知识导入步骤">
      <button
        v-for="(step, index) in steps"
        :key="step.key"
        type="button"
        class="knowledge-import-wizard__step"
        :class="{
          'knowledge-import-wizard__step--active': currentStepIndex === index,
          'knowledge-import-wizard__step--done': currentStepIndex > index,
          'knowledge-import-wizard__step--disabled': !canOpenStep(index),
        }"
        :disabled="!canOpenStep(index)"
        @click="openStep(index, step.routeName)"
      >
        <span>
          <Check v-if="currentStepIndex > index" :size="13" />
          <template v-else>{{ index + 1 }}</template>
        </span>
        <strong>{{ step.label }}</strong>
      </button>
    </nav>

    <main class="knowledge-import-wizard__content">
      <div v-if="isLoading && !batch" class="knowledge-import-wizard__state">
        <LoaderCircle class="spin" :size="22" />
        正在准备导入批次
      </div>
      <div v-else-if="pageError && !batch" class="knowledge-import-wizard__state" role="alert">
        <Database :size="24" />
        <strong>导入批次不可用</strong>
        <span>{{ pageError }}</span>
        <button class="import-button" type="button" @click="synchronizeRoute">重新加载</button>
      </div>
      <template v-else>
        <p v-if="pageError" class="import-step__error" role="alert">{{ pageError }}</p>
        <RouterView />
      </template>
    </main>
  </section>
</template>
