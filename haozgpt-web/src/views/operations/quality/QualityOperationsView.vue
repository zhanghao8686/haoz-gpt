<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import {
  ChevronLeft,
  ChevronRight,
  CircleAlert,
  ClipboardCheck,
  FlaskConical,
  LoaderCircle,
  MessageSquareWarning,
  Plus,
  RefreshCw,
  Save,
  Trash2,
  X,
} from '@lucide/vue'
import { apiErrorMessage, apiRequest } from '../../../api'

type QualitySection = 'feedback' | 'datasets' | 'evaluations' | 'tasks'

interface FeedbackRecord {
  id: number
  messageId: number
  conversationId: number
  agentId: number
  channelId: number | null
  feedbackType: string
  category: string | null
  content: string | null
  handlingStatus: string
  handlingNote: string | null
  optimizationStatus: string
  optimizationNote: string | null
  handledByUserId: number | null
  handledAt: string | null
  createdAt: string
  updatedAt: string
}

interface EvaluationDataset {
  id: number
  name: string
  description: string | null
  currentVersion: number
  status: string
}

interface EvaluationSample {
  id: number
  datasetId: number
  question: string
  expectedAnswer: string | null
  knowledgeScope: Record<string, unknown>
  tags: string[]
  sourceFeedbackId: number | null
  enabled: boolean
}

interface EvaluationRun {
  id: number
  datasetId: number
  datasetVersion: number
  agentId: number
  publicationVersion: number
  evaluationType: string
  status: string
  totalCount: number
  completedCount: number
  failedCount: number
  aggregateScore: number | null
  errorSummary?: string | null
}

interface EvaluationResult {
  id: number
  sampleId: number
  status: string
  answerText: string | null
  ruleScore: number | null
  llmScore: number | null
  humanScore: number | null
  finalScore: number | null
  errorSummary: string | null
}

interface QualityTask {
  id: number
  title: string
  agentId: number
  knowledgeBaseId: number | null
  sourceType: string
  sourceId: number | null
  rootCause: string | null
  handlingSuggestion: string | null
  baselineScore: number | null
  retestScore: number | null
  retestEvaluationResultId: number | null
  assigneeUserId: number | null
  priority: string
  dueDate: string | null
  status: string
  acceptanceRecord: string | null
}

const props = defineProps<{
  section: QualitySection
}>()

const isLoading = ref(false)
const pageError = ref('')
const formError = ref('')
const formMessage = ref('')
const feedbackItems = ref<FeedbackRecord[]>([])
const feedbackPage = ref(1)
const feedbackTotalPages = ref(0)
const datasets = ref<EvaluationDataset[]>([])
const selectedDatasetId = ref<number>()
const samples = ref<EvaluationSample[]>([])
const currentEvaluation = ref<EvaluationRun>()
const evaluationResults = ref<EvaluationResult[]>([])
const qualityTasks = ref<QualityTask[]>([])
const qualityTaskPage = ref(1)
const qualityTaskTotalPages = ref(0)
const selectedFeedback = ref<FeedbackRecord>()
const selectedSample = ref<EvaluationSample>()
const selectedTask = ref<QualityTask>()
const sampleFormVisible = ref(false)

const feedbackForm = reactive({
  handlingStatus: 'PENDING',
  handlingNote: '',
  optimizationStatus: 'NOT_REQUIRED',
  optimizationNote: '',
  datasetId: '',
  expectedAnswer: '',
  taskTitle: '',
  taskKnowledgeBaseId: '',
})

const sampleForm = reactive({
  question: '',
  expectedAnswer: '',
  tags: '',
  sourceFeedbackId: '',
  enabled: true,
})

const evaluationForm = reactive({
  datasetId: '',
  agentId: '',
  publicationVersion: '',
  evaluationType: 'RULE',
  evaluatorModelConfigId: '',
})

const evaluationLookupId = ref('')
const humanScores = reactive<Record<number, string>>({})

const qualityForm = reactive({
  title: '',
  knowledgeBaseId: '',
  rootCause: '',
  handlingSuggestion: '',
  baselineScore: '',
  retestScore: '',
  retestEvaluationResultId: '',
  assigneeUserId: '',
  priority: 'MEDIUM',
  dueDate: '',
  status: 'PENDING',
  acceptanceRecord: '',
})

const sectionTitle = computed(() => ({
  feedback: '反馈处理',
  datasets: '评测样本集',
  evaluations: '评测运行',
  tasks: '质量优化任务',
})[props.section])

const sectionIcon = computed(() => ({
  feedback: MessageSquareWarning,
  datasets: ClipboardCheck,
  evaluations: FlaskConical,
  tasks: ClipboardCheck,
})[props.section])

/**
 * 将空输入转换为空值，非空输入转换为数字。
 *
 * @param value 表单输入
 * @return 数字或空值
 */
function optionalNumber(value: string): number | null {
  return value ? Number(value) : null
}

/**
 * 格式化反馈处理状态。
 *
 * @param status 状态编码
 * @return 中文状态
 */
function feedbackHandlingLabel(status: string): string {
  return {
    PENDING: '待处理',
    PROCESSING: '处理中',
    RESOLVED: '已处理',
    CLOSED: '已关闭',
  }[status] ?? status
}

/**
 * 格式化反馈优化状态。
 *
 * @param status 状态编码
 * @return 中文状态
 */
function feedbackOptimizationLabel(status: string): string {
  return {
    NOT_REQUIRED: '无需优化',
    PENDING: '待优化',
    IN_PROGRESS: '优化中',
    COMPLETED: '已优化',
  }[status] ?? status
}

/**
 * 格式化评测运行状态。
 *
 * @param status 状态编码
 * @return 中文状态
 */
function evaluationStatusLabel(status: string): string {
  return {
    PENDING: '排队中',
    RUNNING: '运行中',
    SUCCEEDED: '已完成',
    FAILED: '失败',
    CANCELLED: '已取消',
  }[status] ?? status
}

/**
 * 格式化质量任务状态。
 *
 * @param status 状态编码
 * @return 中文状态
 */
function qualityStatusLabel(status: string): string {
  return {
    PENDING: '待处理',
    IN_PROGRESS: '处理中',
    WAITING_RETEST: '待复测',
    COMPLETED: '已完成',
    CLOSED: '已关闭',
  }[status] ?? status
}

/**
 * 查询反馈分页。
 */
async function loadFeedback(): Promise<void> {
  const page = await apiRequest<{ items: FeedbackRecord[]; total: number }>(
    `/api/admin/v1/quality/feedback?page=${feedbackPage.value}&size=20`,
  )
  feedbackItems.value = page.items
  feedbackTotalPages.value = Math.ceil(page.total / 20)
}

/**
 * 查询样本集和当前选中样本。
 */
async function loadDatasets(): Promise<void> {
  datasets.value = await apiRequest<EvaluationDataset[]>(
    '/api/admin/v1/quality/evaluation-datasets',
  )
  if (!selectedDatasetId.value && datasets.value.length) {
    selectedDatasetId.value = datasets.value[0].id
  }
  await loadSamples()
}

/**
 * 查询当前样本集的样本。
 */
async function loadSamples(): Promise<void> {
  if (!selectedDatasetId.value) {
    samples.value = []
    return
  }
  samples.value = await apiRequest<EvaluationSample[]>(
    `/api/admin/v1/quality/evaluation-datasets/${selectedDatasetId.value}/samples`,
  )
}

/**
 * 查询质量任务分页。
 */
async function loadQualityTasks(): Promise<void> {
  const page = await apiRequest<{ items: QualityTask[]; total: number }>(
    `/api/admin/v1/quality/tasks?page=${qualityTaskPage.value}&size=20`,
  )
  qualityTasks.value = page.items
  qualityTaskTotalPages.value = Math.ceil(page.total / 20)
}

/**
 * 加载当前质量运营分区。
 */
async function loadSection(): Promise<void> {
  isLoading.value = true
  pageError.value = ''
  try {
    if (props.section === 'feedback') {
      await loadFeedback()
    } else if (props.section === 'datasets') {
      await loadDatasets()
    } else if (props.section === 'evaluations' && !datasets.value.length) {
      await loadDatasets()
    } else if (props.section === 'tasks') {
      await loadQualityTasks()
    }
  } catch (error) {
    pageError.value = apiErrorMessage(error, `无法加载${sectionTitle.value}`)
  } finally {
    isLoading.value = false
  }
}

/**
 * 切换反馈分页。
 *
 * @param page 目标页码
 */
async function changeFeedbackPage(page: number): Promise<void> {
  if (page < 1 || page > feedbackTotalPages.value) {
    return
  }
  feedbackPage.value = page
  selectedFeedback.value = undefined
  await loadSection()
}

/**
 * 切换质量任务分页。
 *
 * @param page 目标页码
 */
async function changeQualityTaskPage(page: number): Promise<void> {
  if (page < 1 || page > qualityTaskTotalPages.value) {
    return
  }
  qualityTaskPage.value = page
  selectedTask.value = undefined
  await loadSection()
}

/**
 * 打开反馈处理表单。
 *
 * @param feedback 待处理反馈
 */
function editFeedback(feedback: FeedbackRecord): void {
  selectedFeedback.value = feedback
  formError.value = ''
  formMessage.value = ''
  Object.assign(feedbackForm, {
    handlingStatus: feedback.handlingStatus,
    handlingNote: feedback.handlingNote ?? '',
    optimizationStatus: feedback.optimizationStatus,
    optimizationNote: feedback.optimizationNote ?? '',
    datasetId: '',
    expectedAnswer: '',
    taskTitle: feedback.content ? `处理反馈：${feedback.content}` : '',
    taskKnowledgeBaseId: '',
  })
}

/**
 * 保存反馈处理信息。
 */
async function saveFeedback(): Promise<void> {
  if (!selectedFeedback.value) {
    return
  }
  formError.value = ''
  try {
    const updated = await apiRequest<FeedbackRecord>(
      '/api/admin/v1/quality/feedback',
      {
        method: 'PUT',
        body: JSON.stringify({
          id: selectedFeedback.value.id,
          handlingStatus: feedbackForm.handlingStatus,
          handlingNote: feedbackForm.handlingNote || null,
          optimizationStatus: feedbackForm.optimizationStatus,
          optimizationNote: feedbackForm.optimizationNote || null,
        }),
      },
    )
    feedbackItems.value = feedbackItems.value.map(item =>
      item.id === updated.id ? updated : item)
    selectedFeedback.value = updated
    formMessage.value = '反馈处理已保存'
  } catch (error) {
    formError.value = apiErrorMessage(error, '保存反馈处理失败')
  }
}

/**
 * 将当前反馈转换为评测样本。
 */
async function convertFeedbackToSample(): Promise<void> {
  if (!selectedFeedback.value || !feedbackForm.datasetId) {
    formError.value = '请先填写目标样本集 ID'
    return
  }
  formError.value = ''
  try {
    await apiRequest(
      `/api/admin/v1/quality/feedback/${selectedFeedback.value.id}/evaluation-samples`,
      {
        method: 'POST',
        body: JSON.stringify({
          datasetId: Number(feedbackForm.datasetId),
          expectedAnswer: feedbackForm.expectedAnswer || null,
          knowledgeScope: {},
          tags: [],
        }),
      },
    )
    formMessage.value = '已转换为评测样本'
  } catch (error) {
    formError.value = apiErrorMessage(error, '反馈转评测样本失败')
  }
}

/**
 * 将当前反馈转换为质量任务。
 */
async function convertFeedbackToTask(): Promise<void> {
  if (!selectedFeedback.value) {
    return
  }
  formError.value = ''
  try {
    await apiRequest(
      `/api/admin/v1/quality/feedback/${selectedFeedback.value.id}/quality-tasks`,
      {
        method: 'POST',
        body: JSON.stringify({
          title: feedbackForm.taskTitle || null,
          knowledgeBaseId: optionalNumber(feedbackForm.taskKnowledgeBaseId),
          rootCause: null,
          handlingSuggestion: feedbackForm.optimizationNote || null,
          assigneeUserId: null,
          priority: 'MEDIUM',
          dueDate: null,
          status: 'PENDING',
          acceptanceRecord: null,
        }),
      },
    )
    formMessage.value = '已转换为质量优化任务'
  } catch (error) {
    formError.value = apiErrorMessage(error, '反馈转质量任务失败')
  }
}

/**
 * 打开新增或编辑样本表单。
 *
 * @param sample 可选现有样本
 */
function editSample(sample?: EvaluationSample): void {
  selectedSample.value = sample
  sampleFormVisible.value = true
  formError.value = ''
  Object.assign(sampleForm, {
    question: sample?.question ?? '',
    expectedAnswer: sample?.expectedAnswer ?? '',
    tags: sample?.tags.join(',') ?? '',
    sourceFeedbackId: sample?.sourceFeedbackId?.toString() ?? '',
    enabled: sample?.enabled ?? true,
  })
}

/**
 * 保存当前样本。
 */
async function saveSample(): Promise<void> {
  if (!selectedDatasetId.value) {
    formError.value = '请先选择样本集'
    return
  }
  formError.value = ''
  const payload = {
    question: sampleForm.question.trim(),
    expectedAnswer: sampleForm.expectedAnswer.trim() || null,
    knowledgeScope: {},
    tags: sampleForm.tags.split(',')
      .map(tag => tag.trim())
      .filter(Boolean),
    sourceFeedbackId: optionalNumber(sampleForm.sourceFeedbackId),
    enabled: sampleForm.enabled,
  }
  try {
    const path = selectedSample.value
      ? `/api/admin/v1/quality/evaluation-datasets/${selectedDatasetId.value}/samples/${selectedSample.value.id}`
      : `/api/admin/v1/quality/evaluation-datasets/${selectedDatasetId.value}/samples`
    const saved = await apiRequest<EvaluationSample>(path, {
      method: selectedSample.value ? 'PUT' : 'POST',
      body: JSON.stringify(payload),
    })
    samples.value = selectedSample.value
      ? samples.value.map(item => item.id === saved.id ? saved : item)
      : [...samples.value, saved]
    sampleFormVisible.value = false
  } catch (error) {
    formError.value = apiErrorMessage(error, '保存评测样本失败')
  }
}

/**
 * 删除一条评测样本。
 *
 * @param sample 待删除样本
 */
async function deleteSample(sample: EvaluationSample): Promise<void> {
  if (!selectedDatasetId.value || !window.confirm('确认删除该评测样本？')) {
    return
  }
  try {
    await apiRequest<void>(
      `/api/admin/v1/quality/evaluation-datasets/${selectedDatasetId.value}/samples/${sample.id}`,
      { method: 'DELETE' },
    )
    samples.value = samples.value.filter(item => item.id !== sample.id)
  } catch (error) {
    pageError.value = apiErrorMessage(error, '删除评测样本失败')
  }
}

/**
 * 启动一次批量评测。
 */
async function startEvaluation(): Promise<void> {
  formError.value = ''
  try {
    currentEvaluation.value = await apiRequest<EvaluationRun>(
      '/api/admin/v1/quality/evaluation-runs',
      {
        method: 'POST',
        body: JSON.stringify({
          datasetId: Number(evaluationForm.datasetId),
          agentId: Number(evaluationForm.agentId),
          publicationVersion: Number(evaluationForm.publicationVersion),
          evaluationType: evaluationForm.evaluationType,
          evaluatorModelConfigId:
            optionalNumber(evaluationForm.evaluatorModelConfigId),
          evaluationConfig: {},
        }),
      },
    )
    evaluationLookupId.value = String(currentEvaluation.value.id)
    evaluationResults.value = []
  } catch (error) {
    formError.value = apiErrorMessage(error, '启动批量评测失败')
  }
}

/**
 * 刷新指定评测运行和逐样本结果。
 */
async function refreshEvaluation(): Promise<void> {
  const runId = Number(evaluationLookupId.value || currentEvaluation.value?.id)
  if (!runId) {
    formError.value = '请填写评测运行 ID'
    return
  }
  formError.value = ''
  try {
    [currentEvaluation.value, evaluationResults.value] = await Promise.all([
      apiRequest<EvaluationRun>(`/api/admin/v1/quality/evaluation-runs/${runId}`),
      apiRequest<EvaluationResult[]>(
        `/api/admin/v1/quality/evaluation-runs/${runId}/results`,
      ),
    ])
  } catch (error) {
    formError.value = apiErrorMessage(error, '刷新评测运行失败')
  }
}

/**
 * 取消当前评测运行。
 */
async function cancelEvaluation(): Promise<void> {
  if (!currentEvaluation.value || !window.confirm('确认取消当前评测运行？')) {
    return
  }
  try {
    currentEvaluation.value = await apiRequest<EvaluationRun>(
      `/api/admin/v1/quality/evaluation-runs/${currentEvaluation.value.id}/cancel`,
      { method: 'POST' },
    )
  } catch (error) {
    formError.value = apiErrorMessage(error, '取消评测运行失败')
  }
}

/**
 * 保存一条评测结果的人工评分。
 *
 * @param result 评测结果
 */
async function saveHumanScore(result: EvaluationResult): Promise<void> {
  const value = humanScores[result.id]
  if (!value) {
    return
  }
  try {
    const updated = await apiRequest<EvaluationResult>(
      `/api/admin/v1/quality/evaluation-results/${result.id}/human-score`,
      {
        method: 'PUT',
        body: JSON.stringify({ humanScore: Number(value) }),
      },
    )
    evaluationResults.value = evaluationResults.value.map(item =>
      item.id === updated.id ? updated : item)
  } catch (error) {
    formError.value = apiErrorMessage(error, '保存人工评分失败')
  }
}

/**
 * 打开质量任务编辑表单。
 *
 * @param task 待编辑任务
 */
function editQualityTask(task: QualityTask): void {
  selectedTask.value = task
  formError.value = ''
  Object.assign(qualityForm, {
    title: task.title,
    knowledgeBaseId: task.knowledgeBaseId?.toString() ?? '',
    rootCause: task.rootCause ?? '',
    handlingSuggestion: task.handlingSuggestion ?? '',
    baselineScore: task.baselineScore?.toString() ?? '',
    retestScore: task.retestScore?.toString() ?? '',
    retestEvaluationResultId: task.retestEvaluationResultId?.toString() ?? '',
    assigneeUserId: task.assigneeUserId?.toString() ?? '',
    priority: task.priority,
    dueDate: task.dueDate ?? '',
    status: task.status,
    acceptanceRecord: task.acceptanceRecord ?? '',
  })
}

/**
 * 保存质量任务处理和复测结果。
 */
async function saveQualityTask(): Promise<void> {
  if (!selectedTask.value) {
    return
  }
  formError.value = ''
  try {
    const updated = await apiRequest<QualityTask>(
      `/api/admin/v1/quality/tasks/${selectedTask.value.id}`,
      {
        method: 'PUT',
        body: JSON.stringify({
          title: qualityForm.title.trim(),
          knowledgeBaseId: optionalNumber(qualityForm.knowledgeBaseId),
          rootCause: qualityForm.rootCause.trim() || null,
          handlingSuggestion: qualityForm.handlingSuggestion.trim() || null,
          baselineScore: optionalNumber(qualityForm.baselineScore),
          retestScore: optionalNumber(qualityForm.retestScore),
          retestEvaluationResultId:
            optionalNumber(qualityForm.retestEvaluationResultId),
          assigneeUserId: optionalNumber(qualityForm.assigneeUserId),
          priority: qualityForm.priority,
          dueDate: qualityForm.dueDate || null,
          status: qualityForm.status,
          acceptanceRecord: qualityForm.acceptanceRecord.trim() || null,
        }),
      },
    )
    qualityTasks.value = qualityTasks.value.map(item =>
      item.id === updated.id ? updated : item)
    selectedTask.value = updated
  } catch (error) {
    formError.value = apiErrorMessage(error, '保存质量任务失败')
  }
}

watch(() => props.section, loadSection, { immediate: true })
</script>

<template>
  <section class="quality-page">
    <header class="quality-page__header">
      <div>
        <component :is="sectionIcon" :size="19" />
        <h1>{{ sectionTitle }}</h1>
      </div>
      <button
        v-if="section !== 'evaluations'"
        type="button"
        title="刷新"
        aria-label="刷新"
        :disabled="isLoading"
        @click="loadSection"
      >
        <RefreshCw :class="{ spin: isLoading }" :size="16" />
      </button>
    </header>

    <p v-if="pageError" class="quality-page__error" role="alert">
      <CircleAlert :size="16" />
      {{ pageError }}
    </p>
    <div v-if="isLoading" class="quality-page__state">
      <LoaderCircle class="spin" :size="20" />
      正在加载
    </div>

    <template v-else-if="section === 'feedback'">
      <div v-if="!feedbackItems.length" class="quality-page__empty">暂无反馈</div>
      <table v-else class="quality-table">
        <thead>
          <tr>
            <th>反馈</th>
            <th>问题</th>
            <th>处理</th>
            <th>优化</th>
            <th>更新时间</th>
            <th><span class="sr-only">操作</span></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="feedback in feedbackItems" :key="feedback.id">
            <td>{{ feedback.feedbackType === 'LIKE' ? '点赞' : '点踩' }}</td>
            <td>{{ feedback.content || feedback.category || '-' }}</td>
            <td>{{ feedbackHandlingLabel(feedback.handlingStatus) }}</td>
            <td>{{ feedbackOptimizationLabel(feedback.optimizationStatus) }}</td>
            <td>{{ feedback.updatedAt }}</td>
            <td>
              <button
                type="button"
                :data-testid="`handle-feedback-${feedback.id}`"
                @click="editFeedback(feedback)"
              >
                处理
              </button>
            </td>
          </tr>
        </tbody>
      </table>
      <footer v-if="feedbackTotalPages > 1" class="quality-pagination">
        <span>第 {{ feedbackPage }} / {{ feedbackTotalPages }} 页</span>
        <button
          type="button"
          title="上一页反馈"
          aria-label="上一页反馈"
          :disabled="feedbackPage <= 1"
          @click="changeFeedbackPage(feedbackPage - 1)"
        >
          <ChevronLeft :size="15" />
        </button>
        <button
          type="button"
          data-testid="feedback-next"
          title="下一页反馈"
          aria-label="下一页反馈"
          :disabled="feedbackPage >= feedbackTotalPages"
          @click="changeFeedbackPage(feedbackPage + 1)"
        >
          <ChevronRight :size="15" />
        </button>
      </footer>

      <form
        v-if="selectedFeedback"
        class="quality-form"
        data-testid="feedback-handling-form"
        @submit.prevent="saveFeedback"
      >
        <header>
          <strong>处理反馈 #{{ selectedFeedback.id }}</strong>
          <button
            type="button"
            title="关闭"
            aria-label="关闭"
            @click="selectedFeedback = undefined"
          >
            <X :size="15" />
          </button>
        </header>
        <label>
          处理状态
          <select v-model="feedbackForm.handlingStatus" name="feedbackHandlingStatus">
            <option value="PENDING">待处理</option>
            <option value="PROCESSING">处理中</option>
            <option value="RESOLVED">已处理</option>
            <option value="CLOSED">已关闭</option>
          </select>
        </label>
        <label class="quality-form__wide">
          处理备注
          <textarea
            v-model="feedbackForm.handlingNote"
            name="feedbackHandlingNote"
            rows="3"
          />
        </label>
        <label>
          优化状态
          <select
            v-model="feedbackForm.optimizationStatus"
            name="feedbackOptimizationStatus"
          >
            <option value="NOT_REQUIRED">无需优化</option>
            <option value="PENDING">待优化</option>
            <option value="IN_PROGRESS">优化中</option>
            <option value="COMPLETED">已优化</option>
          </select>
        </label>
        <label class="quality-form__wide">
          优化备注
          <textarea
            v-model="feedbackForm.optimizationNote"
            name="feedbackOptimizationNote"
            rows="3"
          />
        </label>
        <div class="quality-form__actions quality-form__wide">
          <button type="submit"><Save :size="15" />保存处理</button>
        </div>
        <div class="quality-form__divider quality-form__wide">转入质量闭环</div>
        <label>
          目标样本集 ID
          <input v-model="feedbackForm.datasetId" type="number" min="1">
        </label>
        <label>
          期望答案
          <input v-model="feedbackForm.expectedAnswer">
        </label>
        <button type="button" @click="convertFeedbackToSample">转评测样本</button>
        <label>
          质量任务标题
          <input v-model="feedbackForm.taskTitle" maxlength="200">
        </label>
        <label>
          知识库 ID
          <input v-model="feedbackForm.taskKnowledgeBaseId" type="number" min="1">
        </label>
        <button type="button" @click="convertFeedbackToTask">转质量任务</button>
        <p v-if="formError" class="quality-form__error quality-form__wide" role="alert">
          {{ formError }}
        </p>
        <p v-if="formMessage" class="quality-form__message quality-form__wide">
          {{ formMessage }}
        </p>
      </form>
    </template>

    <template v-else-if="section === 'datasets'">
      <div class="dataset-toolbar">
        <label>
          样本集
          <select v-model="selectedDatasetId" @change="loadSamples">
            <option v-for="dataset in datasets" :key="dataset.id" :value="dataset.id">
              {{ dataset.name }} · v{{ dataset.currentVersion }}
            </option>
          </select>
        </label>
        <button
          type="button"
          data-testid="create-evaluation-sample"
          :disabled="!selectedDatasetId"
          @click="editSample()"
        >
          <Plus :size="15" />
          新增样本
        </button>
      </div>
      <div v-if="!datasets.length" class="quality-page__empty">暂无评测样本集</div>
      <table v-else class="quality-table">
        <thead>
          <tr>
            <th>问题</th>
            <th>期望答案</th>
            <th>标签</th>
            <th>状态</th>
            <th><span class="sr-only">操作</span></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="sample in samples" :key="sample.id">
            <td>{{ sample.question }}</td>
            <td>{{ sample.expectedAnswer || '-' }}</td>
            <td>{{ sample.tags.join('、') || '-' }}</td>
            <td>{{ sample.enabled ? '启用' : '停用' }}</td>
            <td class="quality-table__actions">
              <button type="button" @click="editSample(sample)">编辑</button>
              <button
                type="button"
                title="删除样本"
                aria-label="删除样本"
                @click="deleteSample(sample)"
              >
                <Trash2 :size="14" />
              </button>
            </td>
          </tr>
        </tbody>
      </table>
      <form
        v-if="sampleFormVisible"
        class="quality-form"
        data-testid="evaluation-sample-form"
        @submit.prevent="saveSample"
      >
        <header>
          <strong>{{ selectedSample ? '编辑样本' : '新增样本' }}</strong>
          <button
            type="button"
            title="关闭"
            aria-label="关闭"
            @click="sampleFormVisible = false"
          >
            <X :size="15" />
          </button>
        </header>
        <label class="quality-form__wide">
          问题
          <textarea v-model="sampleForm.question" name="sampleQuestion" rows="3" required />
        </label>
        <label class="quality-form__wide">
          期望答案
          <textarea
            v-model="sampleForm.expectedAnswer"
            name="sampleExpectedAnswer"
            rows="3"
          />
        </label>
        <label>
          标签
          <input v-model="sampleForm.tags" name="sampleTags" placeholder="逗号分隔">
        </label>
        <label>
          来源反馈 ID
          <input v-model="sampleForm.sourceFeedbackId" type="number" min="1">
        </label>
        <label class="quality-form__check">
          <input v-model="sampleForm.enabled" type="checkbox">
          启用样本
        </label>
        <div class="quality-form__actions">
          <button type="submit"><Save :size="15" />保存样本</button>
        </div>
        <p v-if="formError" class="quality-form__error quality-form__wide" role="alert">
          {{ formError }}
        </p>
      </form>
    </template>

    <template v-else-if="section === 'evaluations'">
      <form
        class="quality-form quality-form--always"
        data-testid="evaluation-run-form"
        @submit.prevent="startEvaluation"
      >
        <label>
          样本集
          <select v-model="evaluationForm.datasetId" name="evaluationDatasetId" required>
            <option value="" disabled>请选择样本集</option>
            <option v-for="dataset in datasets" :key="dataset.id" :value="dataset.id">
              {{ dataset.name }} · v{{ dataset.currentVersion }}
            </option>
          </select>
        </label>
        <label>
          Agent ID
          <input v-model="evaluationForm.agentId" name="evaluationAgentId" type="number" min="1" required>
        </label>
        <label>
          发布版本
          <input
            v-model="evaluationForm.publicationVersion"
            name="evaluationPublicationVersion"
            type="number"
            min="1"
            required
          >
        </label>
        <label>
          评测方式
          <select v-model="evaluationForm.evaluationType" name="evaluationType">
            <option value="RULE">规则评测</option>
            <option value="LLM">LLM 评测</option>
            <option value="HUMAN">人工评测</option>
          </select>
        </label>
        <label v-if="evaluationForm.evaluationType === 'LLM'">
          评测模型 ID
          <input v-model="evaluationForm.evaluatorModelConfigId" type="number" min="1">
        </label>
        <div class="quality-form__actions">
          <button type="submit"><FlaskConical :size="15" />启动评测</button>
        </div>
      </form>

      <div class="evaluation-lookup">
        <label>
          评测运行 ID
          <input v-model="evaluationLookupId" type="number" min="1">
        </label>
        <button type="button" @click="refreshEvaluation">
          <RefreshCw :size="15" />
          刷新进度
        </button>
      </div>

      <section v-if="currentEvaluation" class="evaluation-progress">
        <header>
          <strong>评测 #{{ currentEvaluation.id }}</strong>
          <span>{{ evaluationStatusLabel(currentEvaluation.status) }}</span>
          <button
            v-if="['PENDING', 'RUNNING'].includes(currentEvaluation.status)"
            type="button"
            :data-testid="`cancel-evaluation-${currentEvaluation.id}`"
            @click="cancelEvaluation"
          >
            取消
          </button>
        </header>
        <div class="evaluation-progress__bar">
          <span
            :style="{
              width: `${currentEvaluation.totalCount
                ? (currentEvaluation.completedCount + currentEvaluation.failedCount)
                  / currentEvaluation.totalCount * 100
                : 0}%`,
            }"
          />
        </div>
        <p>
          {{ currentEvaluation.completedCount }} / {{ currentEvaluation.totalCount }}
          <span v-if="currentEvaluation.failedCount">
            · 失败 {{ currentEvaluation.failedCount }}
          </span>
        </p>
      </section>

      <table v-if="evaluationResults.length" class="quality-table">
        <thead>
          <tr>
            <th>样本</th>
            <th>状态</th>
            <th>最终分</th>
            <th>人工分</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="result in evaluationResults" :key="result.id">
            <td>#{{ result.sampleId }}</td>
            <td>{{ evaluationStatusLabel(result.status) }}</td>
            <td>{{ result.finalScore ?? '-' }}</td>
            <td class="human-score">
              <input
                v-model="humanScores[result.id]"
                type="number"
                min="0"
                max="1"
                step="0.01"
              >
              <button type="button" @click="saveHumanScore(result)">保存</button>
            </td>
          </tr>
        </tbody>
      </table>
      <p v-if="formError" class="quality-page__error" role="alert">{{ formError }}</p>
    </template>

    <template v-else>
      <div v-if="!qualityTasks.length" class="quality-page__empty">暂无质量任务</div>
      <table v-else class="quality-table">
        <thead>
          <tr>
            <th>任务</th>
            <th>来源</th>
            <th>优先级</th>
            <th>状态</th>
            <th>复测</th>
            <th><span class="sr-only">操作</span></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="task in qualityTasks" :key="task.id">
            <td>
              <strong>{{ task.title }}</strong>
              <small v-if="task.acceptanceRecord">{{ task.acceptanceRecord }}</small>
            </td>
            <td>{{ task.sourceType }} #{{ task.sourceId ?? '-' }}</td>
            <td>{{ task.priority }}</td>
            <td>{{ qualityStatusLabel(task.status) }}</td>
            <td>{{ task.retestScore ?? '-' }}</td>
            <td>
              <button
                type="button"
                :data-testid="`edit-quality-task-${task.id}`"
                @click="editQualityTask(task)"
              >
                编辑
              </button>
            </td>
          </tr>
        </tbody>
      </table>
      <footer v-if="qualityTaskTotalPages > 1" class="quality-pagination">
        <span>第 {{ qualityTaskPage }} / {{ qualityTaskTotalPages }} 页</span>
        <button
          type="button"
          title="上一页质量任务"
          aria-label="上一页质量任务"
          :disabled="qualityTaskPage <= 1"
          @click="changeQualityTaskPage(qualityTaskPage - 1)"
        >
          <ChevronLeft :size="15" />
        </button>
        <button
          type="button"
          data-testid="quality-tasks-next"
          title="下一页质量任务"
          aria-label="下一页质量任务"
          :disabled="qualityTaskPage >= qualityTaskTotalPages"
          @click="changeQualityTaskPage(qualityTaskPage + 1)"
        >
          <ChevronRight :size="15" />
        </button>
      </footer>

      <form
        v-if="selectedTask"
        class="quality-form"
        data-testid="quality-task-form"
        @submit.prevent="saveQualityTask"
      >
        <header>
          <strong>编辑质量任务 #{{ selectedTask.id }}</strong>
          <button
            type="button"
            title="关闭"
            aria-label="关闭"
            @click="selectedTask = undefined"
          >
            <X :size="15" />
          </button>
        </header>
        <label class="quality-form__wide">
          标题
          <input v-model="qualityForm.title" required maxlength="200">
        </label>
        <label>
          知识库 ID
          <input v-model="qualityForm.knowledgeBaseId" type="number" min="1">
        </label>
        <label>
          负责人 ID
          <input v-model="qualityForm.assigneeUserId" type="number" min="1">
        </label>
        <label>
          优先级
          <select v-model="qualityForm.priority">
            <option value="LOW">低</option>
            <option value="MEDIUM">中</option>
            <option value="HIGH">高</option>
            <option value="URGENT">紧急</option>
          </select>
        </label>
        <label>
          截止日期
          <input v-model="qualityForm.dueDate" type="date">
        </label>
        <label class="quality-form__wide">
          问题归因
          <textarea v-model="qualityForm.rootCause" rows="2" />
        </label>
        <label class="quality-form__wide">
          处理建议
          <textarea v-model="qualityForm.handlingSuggestion" rows="2" />
        </label>
        <label>
          基线分
          <input
            v-model="qualityForm.baselineScore"
            name="qualityBaselineScore"
            type="number"
            min="0"
            max="1"
            step="0.01"
          >
        </label>
        <label>
          复测分
          <input
            v-model="qualityForm.retestScore"
            name="qualityRetestScore"
            type="number"
            min="0"
            max="1"
            step="0.01"
          >
        </label>
        <label>
          复测结果 ID
          <input
            v-model="qualityForm.retestEvaluationResultId"
            name="qualityRetestResultId"
            type="number"
            min="1"
          >
        </label>
        <label>
          状态
          <select v-model="qualityForm.status" name="qualityTaskStatus">
            <option value="PENDING">待处理</option>
            <option value="IN_PROGRESS">处理中</option>
            <option value="WAITING_RETEST">待复测</option>
            <option value="COMPLETED">已完成</option>
            <option value="CLOSED">已关闭</option>
          </select>
        </label>
        <label class="quality-form__wide">
          验收记录
          <textarea
            v-model="qualityForm.acceptanceRecord"
            name="qualityAcceptanceRecord"
            rows="3"
          />
        </label>
        <div class="quality-form__actions quality-form__wide">
          <button type="submit"><Save :size="15" />保存任务</button>
        </div>
        <p v-if="formError" class="quality-form__error quality-form__wide" role="alert">
          {{ formError }}
        </p>
      </form>
    </template>
  </section>
</template>

<style scoped>
.quality-page {
  max-width: 1180px;
  min-width: 0;
  margin: 0 auto;
  padding: 22px;
}

.quality-page__header,
.quality-page__header > div {
  display: flex;
  align-items: center;
}

.quality-page__header {
  justify-content: space-between;
  margin-bottom: 16px;
}

.quality-page__header > div {
  gap: 8px;
  color: #526174;
}

.quality-page__header h1 {
  margin: 0;
  color: var(--color-ink);
  font-size: 18px;
}

.quality-page__header > button,
.quality-form header button {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  color: #596579;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 6px;
}

.quality-page__state,
.quality-page__empty,
.quality-page__error {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 88px;
  color: #667085;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
  font-size: 10px;
}

.quality-page__error {
  min-height: auto;
  justify-content: flex-start;
  margin-bottom: 12px;
  padding: 11px;
  color: #8e2e27;
  background: #fff7f5;
  border-color: #f0d4cf;
}

.quality-table {
  width: 100%;
  overflow: hidden;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-collapse: separate;
  border-spacing: 0;
  border-radius: 7px;
  font-size: 10px;
}

.quality-table th,
.quality-table td {
  padding: 10px 11px;
  text-align: left;
  vertical-align: top;
  border-bottom: 1px solid #edf0f5;
}

.quality-table th {
  color: #667085;
  background: #fafbfc;
  font-size: 9px;
}

.quality-table tr:last-child td {
  border-bottom: 0;
}

.quality-table td strong,
.quality-table td small {
  display: block;
}

.quality-table td small {
  margin-top: 4px;
  color: #667085;
}

.quality-table button,
.dataset-toolbar button,
.evaluation-lookup button,
.evaluation-progress button,
.human-score button,
.quality-form button {
  min-height: 30px;
  padding: 0 10px;
  color: #255fd6;
  background: #eef3ff;
  border: 1px solid #d9e4ff;
  border-radius: 5px;
  font-size: 9px;
  font-weight: 700;
}

.quality-table__actions,
.human-score {
  display: flex;
  gap: 6px;
}

.quality-pagination {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 7px;
  margin-top: 10px;
  color: #667085;
  font-size: 9px;
}

.quality-pagination button {
  width: 31px;
  height: 31px;
  display: grid;
  place-items: center;
  padding: 0;
  color: #657286;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 5px;
}

.quality-form {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  margin-top: 14px;
  padding: 14px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

.quality-form--always {
  margin-top: 0;
}

.quality-form header {
  grid-column: 1 / -1;
  display: flex;
  align-items: center;
  justify-content: space-between;
  color: var(--color-ink);
  font-size: 11px;
}

.quality-form label,
.dataset-toolbar label,
.evaluation-lookup label {
  display: grid;
  gap: 5px;
  color: #667085;
  font-size: 9px;
  font-weight: 700;
}

.quality-form input,
.quality-form select,
.quality-form textarea,
.dataset-toolbar select,
.evaluation-lookup input,
.human-score input {
  min-width: 0;
  padding: 7px 9px;
  color: var(--color-ink);
  background: #ffffff;
  border: 1px solid #d9e0ea;
  border-radius: 5px;
  font: inherit;
}

.quality-form textarea {
  resize: vertical;
}

.quality-form__wide {
  grid-column: 1 / -1;
}

.quality-form__check {
  display: flex !important;
  align-items: center;
}

.quality-form__check input {
  width: 16px;
  height: 16px;
}

.quality-form__actions {
  display: flex;
  justify-content: flex-end;
}

.quality-form__actions button,
.quality-form > button {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
}

.quality-form__divider {
  padding-top: 10px;
  color: #667085;
  border-top: 1px solid #edf0f5;
  font-size: 9px;
  font-weight: 800;
}

.quality-form__error,
.quality-form__message {
  margin: 0;
  padding: 9px;
  border-radius: 5px;
  font-size: 9px;
}

.quality-form__error {
  color: #8e2e27;
  background: #fff7f5;
}

.quality-form__message {
  color: #17685f;
  background: #e9f7f3;
}

.dataset-toolbar,
.evaluation-lookup {
  display: flex;
  align-items: end;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 12px;
}

.dataset-toolbar select {
  min-width: 240px;
}

.dataset-toolbar button,
.evaluation-lookup button {
  display: flex;
  align-items: center;
  gap: 6px;
}

.evaluation-lookup {
  justify-content: flex-start;
  margin-top: 12px;
  padding: 12px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

.evaluation-progress {
  margin-top: 12px;
  padding: 14px;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 7px;
}

.evaluation-progress header {
  display: flex;
  align-items: center;
  gap: 10px;
  color: #667085;
  font-size: 10px;
}

.evaluation-progress header strong {
  color: var(--color-ink);
}

.evaluation-progress header button {
  margin-left: auto;
}

.evaluation-progress__bar {
  height: 7px;
  margin-top: 12px;
  overflow: hidden;
  background: #edf0f5;
  border-radius: 4px;
}

.evaluation-progress__bar span {
  display: block;
  height: 100%;
  background: #2c8c7f;
}

.evaluation-progress p {
  margin: 8px 0 0;
  color: #667085;
  font-size: 9px;
}

.human-score input {
  width: 76px;
}

.sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
}

@media (max-width: 720px) {
  .quality-page {
    padding: 14px;
  }

  .quality-table {
    display: block;
    overflow-x: auto;
  }

  .quality-form {
    grid-template-columns: 1fr;
  }

  .quality-form__wide,
  .quality-form header {
    grid-column: 1;
  }

  .dataset-toolbar,
  .evaluation-lookup {
    align-items: stretch;
    flex-direction: column;
  }

  .dataset-toolbar select {
    min-width: 0;
  }
}
</style>
