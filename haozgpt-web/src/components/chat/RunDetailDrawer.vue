<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { CircleAlert, LoaderCircle, X } from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../api'
import type { RunProjection, RunStep } from '../../composables/useAgentRun'

interface RunDetailStep {
  sequenceNo: number
  nodeId: string
  nodeType: string
  status: string
  durationMs?: number
  inputSummary?: unknown
  outputSummary?: unknown
  errorType?: string
  errorSummary?: string
}

interface RunDetail {
  id: number
  agentId: number
  agentType: string
  source: string
  definitionVersion: number
  workflowVersion: number
  status: string
  durationMs?: number
  requestId?: string
  errorSummary?: string
  steps: RunDetailStep[]
}

const props = defineProps<{
  open?: boolean
  runId?: number
  endpoint?: string
  run: RunProjection
}>()

const emit = defineEmits<{
  close: []
}>()

const detail = ref<RunDetail>()
const selectedSequence = ref<number>()
const isLoading = ref(false)
const errorMessage = ref('')

const selectedStep = computed(() =>
  detail.value?.steps.find(step => step.sequenceNo === selectedSequence.value),
)

/**
 * 将运行摘要步骤转换为详情抽屉可展示的最小步骤。
 *
 * @param step 运行摘要步骤
 * @param index 步骤序号
 * @return 详情步骤
 */
function projectionStep(step: RunStep, index: number): RunDetailStep {
  return {
    sequenceNo: index + 1,
    nodeId: step.nodeId,
    nodeType: step.nodeType,
    status: step.status,
    durationMs: step.durationMs,
    outputSummary: step.summary,
  }
}

/**
 * 格式化 JSON 摘要，便于在详情中查看。
 *
 * @param value 摘要值
 * @return 格式化文本
 */
function stringify(value: unknown): string {
  if (value === undefined || value === null || value === '') {
    return ''
  }
  return typeof value === 'string' ? value : JSON.stringify(value, null, 2)
}

/**
 * 格式化毫秒耗时。
 *
 * @param value 毫秒
 * @return 可读耗时
 */
function duration(value?: number): string {
  if (value === undefined) {
    return ''
  }
  return value >= 1000 ? `${(value / 1000).toFixed(1)} s` : `${value} ms`
}

/**
 * 加载管理员可见的完整运行详情；公开调用无详情接口时使用 SSE 投影。
 */
async function loadDetail(): Promise<void> {
  if (!props.open) {
    return
  }
  errorMessage.value = ''
  detail.value = undefined
  selectedSequence.value = undefined
  if (!props.endpoint || !props.runId) {
    detail.value = {
      id: props.run.runId ?? 0,
      agentId: 0,
      agentType: props.run.agentType ?? '',
      source: '',
      definitionVersion: props.run.definitionVersion ?? 0,
      workflowVersion: props.run.workflowVersion ?? 0,
      status: props.run.status,
      durationMs: props.run.durationMs,
      requestId: props.run.requestId,
      errorSummary: props.run.error,
      steps: props.run.steps.map(projectionStep),
    }
    selectedSequence.value = detail.value.steps[0]?.sequenceNo
    return
  }
  isLoading.value = true
  try {
    detail.value = await apiRequest<RunDetail>(props.endpoint)
    selectedSequence.value = detail.value.steps[0]?.sequenceNo
  } catch (error) {
    errorMessage.value = apiErrorMessage(error, '无法加载完整运行详情')
  } finally {
    isLoading.value = false
  }
}

watch(
  () => [props.open, props.runId, props.endpoint] as const,
  loadDetail,
  { immediate: true },
)
</script>

<template>
  <aside
    v-if="open"
    class="run-detail-drawer"
    data-testid="run-detail-drawer"
    aria-label="完整运行详情"
  >
    <header class="run-detail-drawer__header">
      <div>
        <span>运行详情</span>
        <strong>完整执行记录</strong>
      </div>
      <button type="button" title="关闭运行详情" aria-label="关闭运行详情" @click="emit('close')">
        <X :size="17" />
      </button>
    </header>

    <div v-if="isLoading" class="run-detail-drawer__state" aria-live="polite">
      <LoaderCircle class="spin" :size="18" />
      正在加载详情
    </div>
    <div v-else-if="errorMessage" class="run-detail-drawer__state" role="alert">
      <CircleAlert :size="18" />
      {{ errorMessage }}
    </div>
    <div v-else-if="detail" class="run-detail-drawer__workspace">
      <nav class="run-detail-drawer__steps" aria-label="运行步骤">
        <button
          v-for="step in detail.steps"
          :key="step.sequenceNo"
          type="button"
          :class="{ active: selectedSequence === step.sequenceNo }"
          @click="selectedSequence = step.sequenceNo"
        >
          <span>{{ step.sequenceNo }}</span>
          <strong>{{ step.nodeType }}</strong>
          <small>
            {{ step.status }}
            <template v-if="step.durationMs !== undefined"> · {{ duration(step.durationMs) }}</template>
          </small>
        </button>
        <p v-if="!detail.steps.length">当前运行没有节点详情。</p>
      </nav>

      <section class="run-detail-drawer__content">
        <template v-if="selectedStep">
          <h2>{{ selectedStep.nodeType }}</h2>
          <dl>
            <dt>节点标识</dt>
            <dd>{{ selectedStep.nodeId }}</dd>
            <dt>状态</dt>
            <dd>{{ selectedStep.status }}</dd>
            <dt v-if="selectedStep.durationMs !== undefined">耗时</dt>
            <dd v-if="selectedStep.durationMs !== undefined">{{ duration(selectedStep.durationMs) }}</dd>
          </dl>
          <h3 v-if="stringify(selectedStep.inputSummary)">输入摘要</h3>
          <pre v-if="stringify(selectedStep.inputSummary)">{{ stringify(selectedStep.inputSummary) }}</pre>
          <h3 v-if="stringify(selectedStep.outputSummary)">输出摘要</h3>
          <pre v-if="stringify(selectedStep.outputSummary)">{{ stringify(selectedStep.outputSummary) }}</pre>
          <p v-if="selectedStep.errorSummary" class="run-detail-drawer__error">
            {{ selectedStep.errorSummary }}
          </p>
        </template>
        <p v-else class="run-detail-drawer__empty">选择左侧步骤查看安全摘要。</p>
      </section>
    </div>
  </aside>
</template>

<style scoped>
.run-detail-drawer {
  position: absolute;
  inset: 0;
  z-index: 65;
  display: grid;
  grid-template-rows: 64px minmax(0, 1fr);
  overflow: hidden;
  background: #ffffff;
  box-shadow: 0 0 34px rgba(26, 38, 58, 0.2);
}

.run-detail-drawer__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 0 20px;
  border-bottom: 1px solid var(--color-line);
}

.run-detail-drawer__header span,
.run-detail-drawer__header strong {
  display: block;
}

.run-detail-drawer__header span {
  color: var(--color-subtle);
  font-size: 9px;
}

.run-detail-drawer__header strong {
  margin-top: 4px;
  color: var(--color-ink);
  font-size: 13px;
}

.run-detail-drawer__header button {
  width: 30px;
  height: 30px;
  display: grid;
  place-items: center;
  color: var(--color-muted);
  background: transparent;
  border: 0;
  border-radius: 5px;
}

.run-detail-drawer__workspace {
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-columns: 260px minmax(0, 1fr);
}

.run-detail-drawer__steps {
  min-width: 0;
  overflow: auto;
  padding: 10px;
  background: #f7f9fc;
  border-right: 1px solid var(--color-line);
}

.run-detail-drawer__steps button {
  width: 100%;
  display: grid;
  grid-template-columns: 24px minmax(0, 1fr);
  gap: 2px 8px;
  padding: 10px;
  color: #617082;
  text-align: left;
  background: transparent;
  border: 1px solid transparent;
  border-radius: 6px;
}

.run-detail-drawer__steps button.active {
  color: var(--color-ink);
  background: #ffffff;
  border-color: var(--color-line);
}

.run-detail-drawer__steps button > span {
  grid-row: 1 / span 2;
  width: 24px;
  height: 24px;
  display: grid;
  place-items: center;
  color: #17685f;
  background: #e2f3ef;
  border-radius: 50%;
  font-size: 10px;
  font-weight: 800;
}

.run-detail-drawer__steps strong,
.run-detail-drawer__steps small {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.run-detail-drawer__steps strong {
  font-size: 10px;
}

.run-detail-drawer__steps small {
  font-size: 9px;
}

.run-detail-drawer__content {
  min-width: 0;
  overflow: auto;
  padding: 24px;
}

.run-detail-drawer__content h2 {
  margin: 0;
  color: var(--color-ink);
  font-size: 17px;
}

.run-detail-drawer__content h3 {
  margin: 22px 0 7px;
  color: #4c596a;
  font-size: 10px;
}

.run-detail-drawer__content dl {
  display: grid;
  grid-template-columns: 90px minmax(0, 1fr);
  gap: 7px 12px;
  margin: 18px 0 0;
  color: #657184;
  font-size: 10px;
}

.run-detail-drawer__content dt {
  color: #8a94a3;
}

.run-detail-drawer__content dd {
  margin: 0;
  overflow-wrap: anywhere;
}

.run-detail-drawer__content pre {
  max-width: 100%;
  margin: 0;
  padding: 12px;
  overflow: auto;
  color: #354255;
  background: #f7f9fc;
  border: 1px solid var(--color-line-soft);
  border-radius: 5px;
  font-size: 10px;
  line-height: 1.6;
  white-space: pre-wrap;
}

.run-detail-drawer__state,
.run-detail-drawer__empty,
.run-detail-drawer__steps p {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--color-muted);
  font-size: 10px;
}

.run-detail-drawer__error {
  color: #963b35;
  font-size: 10px;
}

@media (max-width: 720px) {
  .run-detail-drawer__workspace {
    grid-template-columns: 150px minmax(0, 1fr);
  }

  .run-detail-drawer__content {
    padding: 16px;
  }
}
</style>
