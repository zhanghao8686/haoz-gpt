<script setup lang="ts">
import {
  computed,
  markRaw,
  nextTick,
  onBeforeUnmount,
  onMounted,
  ref,
  watch,
  type Component,
} from 'vue'
import { storeToRefs } from 'pinia'
import {
  VueFlow,
  useVueFlow,
  type Connection,
  type EdgeMouseEvent,
  type NodeDragEvent,
  type NodeMouseEvent,
} from '@vue-flow/core'
import {
  Bot,
  BookOpen,
  Braces,
  ChevronDown,
  CircleStop,
  GitBranch,
  Globe,
  LoaderCircle,
  Maximize2,
  PanelRightClose,
  PanelRightOpen,
  Play,
  Save,
  Search,
  Workflow,
  Wrench,
  ZoomIn,
  ZoomOut,
} from '@lucide/vue'
import { ApiError, apiErrorMessage, apiRequest } from '../../api'
import {
  useWorkflowStore,
  type WorkflowDraft,
  type WorkflowNodeConfig,
  type WorkflowNodeKind,
} from '../../stores/workflow'
import type { AgentDraft } from '../workbench/agentContext'
import WorkflowNode from './components/WorkflowNode.vue'

interface NodeLibraryItem {
  kind: WorkflowNodeKind
  label: string
  icon: Component
  tone: 'default' | 'model' | 'data' | 'logic' | 'tool'
}

interface NodeLibraryGroup {
  label: string
  items: NodeLibraryItem[]
}

interface ModelSummary {
  id: number
  name: string
  capability: 'CHAT' | 'EMBEDDING' | 'RERANK'
  status: 'ENABLED' | 'DISABLED'
}

interface ProviderSummary {
  models: ModelSummary[]
}

interface KnowledgeBaseSummary {
  id: number
  name: string
  status: 'ACTIVE' | 'ARCHIVED'
}

interface WorkflowDraftResponse {
  version: number
  schemaVersion: number
  workflow: WorkflowDraft
}

const props = defineProps<{
  agent: AgentDraft
  focusNodeId?: string
  workflowIssue?: string
}>()

const workflowStore = useWorkflowStore()
const { nodes, edges, selectedNode, selectedNodeId, isDirty } = storeToRefs(workflowStore)
const {
  screenToFlowCoordinate,
  zoomIn,
  zoomOut,
  fitView,
} = useVueFlow('haozgpt-workflow')

const canvasElement = ref<HTMLElement>()
const searchQuery = ref('')
const inspectorTab = ref<'config' | 'input' | 'output'>('config')
const inspectorCollapsed = ref(false)
const mobileWorkflowPanel = ref<'library' | 'canvas' | 'inspector'>('canvas')
const chatModels = ref<ModelSummary[]>([])
const knowledgeBases = ref<KnowledgeBaseSummary[]>([])
const workflowVersion = ref(0)
const isLoadingWorkflow = ref(false)
const isSavingDraft = ref(false)
const workbenchError = ref('')
let catalogLoadSequence = 0
let workflowLoadSequence = 0
let saveSequence = 0
let isUnmounted = false

const nodeTypes = {
  workflow: markRaw(WorkflowNode),
}

const nodeIcons: Record<WorkflowNodeKind, Component> = {
  start: markRaw(Play),
  knowledge: markRaw(BookOpen),
  llm: markRaw(Bot),
  condition: markRaw(GitBranch),
  http: markRaw(Globe),
  end: markRaw(CircleStop),
}

const libraryGroups: NodeLibraryGroup[] = [
  {
    label: '输入与生成',
    items: [
      { kind: 'start', label: '流程开始', icon: nodeIcons.start, tone: 'default' },
      { kind: 'llm', label: '大模型对话', icon: nodeIcons.llm, tone: 'model' },
      { kind: 'end', label: '文本输出', icon: nodeIcons.end, tone: 'default' },
    ],
  },
  {
    label: '知识与数据',
    items: [
      { kind: 'knowledge', label: '知识库检索', icon: nodeIcons.knowledge, tone: 'data' },
      { kind: 'http', label: 'HTTP 请求', icon: nodeIcons.http, tone: 'tool' },
    ],
  },
  {
    label: '逻辑与扩展',
    items: [
      { kind: 'condition', label: '条件分支', icon: nodeIcons.condition, tone: 'logic' },
      { kind: 'http', label: '工具调用', icon: markRaw(Wrench), tone: 'tool' },
      { kind: 'condition', label: '变量处理', icon: markRaw(Braces), tone: 'logic' },
    ],
  },
]

const filteredGroups = computed(() => {
  const query = searchQuery.value.trim().toLocaleLowerCase()
  if (!query) {
    return libraryGroups
  }
  return libraryGroups
    .map(group => ({
      ...group,
      items: group.items.filter(item => item.label.toLocaleLowerCase().includes(query)),
    }))
    .filter(group => group.items.length > 0)
})
const selectedConfig = computed(() => selectedNode.value?.data.config)
const selectedRows = computed(() => selectedNode.value?.data.rows ?? [])
const selectedNodeIcon = computed(() =>
  selectedNode.value ? nodeIcons[selectedNode.value.data.kind] : Bot,
)
const agentKnowledgeBases = computed(() =>
  knowledgeBases.value.filter(({ id }) => props.agent.knowledgeBaseIds.includes(id)),
)
const workflowIssueMessage = computed(() =>
  props.workflowIssue === 'workflow-invalid'
    ? '工作流校验失败，请检查节点连接和整体结构。'
    : '',
)

/**
 * 选中调试失败节点并把画布视口移动到该节点。
 */
async function focusRequestedNode(): Promise<void> {
  const nodeId = props.focusNodeId?.trim()
  if (!nodeId || !nodes.value.some(node => node.id === nodeId)) {
    return
  }
  workflowStore.selectNode(nodeId)
  inspectorTab.value = 'config'
  inspectorCollapsed.value = false
  mobileWorkflowPanel.value = 'inspector'
  await nextTick()
  if (!isUnmounted && props.focusNodeId?.trim() === nodeId) {
    void fitView({
      nodes: [nodeId],
      padding: 0.45,
      duration: 200,
    })
  }
}

/**
 * 将未知错误转为界面可读信息。
 *
 * @param error 捕获到的错误
 * @return 错误说明
 */
function errorDetail(error: unknown): string {
  return apiErrorMessage(error, '请求失败，请稍后重试')
}

/**
 * 查询工作流节点配置需要的聊天模型和知识库目录。
 */
async function loadCatalogs(): Promise<void> {
  const loadSequence = ++catalogLoadSequence
  try {
    const [providers, knowledgeResponse] = await Promise.all([
      apiRequest<ProviderSummary[]>('/api/admin/v1/model-providers'),
      apiRequest<KnowledgeBaseSummary[]>('/api/admin/v1/knowledge-bases'),
    ])
    if (isUnmounted || loadSequence !== catalogLoadSequence) {
      return
    }
    chatModels.value = providers.flatMap(({ models }) =>
      models.filter(({ capability, status }) => capability === 'CHAT' && status === 'ENABLED'),
    )
    knowledgeBases.value = knowledgeResponse.filter(({ status }) => status === 'ACTIVE')
  } catch (error) {
    if (!isUnmounted && loadSequence === catalogLoadSequence) {
      workbenchError.value = errorDetail(error)
    }
  }
}

/**
 * 查询指定 Agent 的最新工作流；首次使用时生成最小本地草稿。
 *
 * @param agent 当前 Agent
 */
async function loadWorkflowDraft(agent: AgentDraft): Promise<void> {
  const loadSequence = ++workflowLoadSequence
  const agentId = agent.id
  isLoadingWorkflow.value = true
  workbenchError.value = ''
  try {
    const response = await apiRequest<WorkflowDraftResponse>(
      `/api/admin/v1/agents/${agentId}/workflow-draft`,
    )
    if (
      isUnmounted
      || loadSequence !== workflowLoadSequence
      || props.agent.id !== agentId
    ) {
      return
    }
    workflowStore.loadDraft(response.workflow)
    workflowVersion.value = response.version
    await focusRequestedNode()
  } catch (error) {
    if (
      isUnmounted
      || loadSequence !== workflowLoadSequence
      || props.agent.id !== agentId
    ) {
      return
    }
    if (error instanceof ApiError && error.status === 404) {
      workflowStore.createStarterDraft(agent.modelConfigId)
      workflowVersion.value = 0
      await focusRequestedNode()
    } else {
      workbenchError.value = errorDetail(error)
    }
  } finally {
    if (!isUnmounted && loadSequence === workflowLoadSequence) {
      isLoadingWorkflow.value = false
    }
  }
}

/**
 * 并行加载节点目录和当前 Agent 草稿。
 */
async function loadWorkbench(): Promise<void> {
  await Promise.all([
    loadCatalogs(),
    loadWorkflowDraft(props.agent),
  ])
}

/**
 * 将节点库条目写入拖拽数据。
 *
 * @param event 拖拽事件
 * @param kind 节点类型
 */
function startNodeDrag(event: DragEvent, kind: WorkflowNodeKind): void {
  if (!event.dataTransfer) {
    return
  }
  event.dataTransfer.setData('application/haozgpt-node', kind)
  event.dataTransfer.effectAllowed = 'copy'
}

/**
 * 允许节点条目放入画布。
 *
 * @param event 拖拽事件
 */
function allowCanvasDrop(event: DragEvent): void {
  event.preventDefault()
  if (event.dataTransfer) {
    event.dataTransfer.dropEffect = 'copy'
  }
}

/**
 * 新增节点，并为大模型节点补齐首个可用聊天模型。
 *
 * @param kind 节点类型
 * @param position 节点位置
 */
function addWorkbenchNode(
  kind: WorkflowNodeKind,
  position: { x: number; y: number },
): void {
  const node = workflowStore.addNode(kind, position)
  const defaultModel = chatModels.value[0]
  if (kind === 'llm' && defaultModel) {
    workflowStore.updateNodeConfig(node.id, {
      modelConfigId: defaultModel.id,
      model: defaultModel.name,
    })
  }
}

/**
 * 在拖拽释放位置新增节点。
 *
 * @param event 拖拽事件
 */
function dropNode(event: DragEvent): void {
  event.preventDefault()
  const kind = event.dataTransfer?.getData('application/haozgpt-node') as WorkflowNodeKind
  if (!kind) {
    return
  }
  addWorkbenchNode(kind, screenToFlowCoordinate({
    x: event.clientX,
    y: event.clientY,
  }))
}

/**
 * 通过点击把节点添加到当前画布中心附近。
 *
 * @param kind 节点类型
 */
function addNodeFromLibrary(kind: WorkflowNodeKind): void {
  const bounds = canvasElement.value?.getBoundingClientRect()
  const screenPosition = bounds && bounds.width > 0 && bounds.height > 0
    ? {
        x: bounds.left + bounds.width / 2,
        y: bounds.top + bounds.height / 2,
      }
    : { x: 640, y: 420 }
  const position = screenToFlowCoordinate(screenPosition)
  const offset = nodes.value.length * 8
  addWorkbenchNode(kind, {
    x: position.x - 105 + offset,
    y: position.y - 60 + offset,
  })
  mobileWorkflowPanel.value = 'canvas'
}

/**
 * 记录用户在画布中创建的连线。
 *
 * @param connection Vue Flow 连线数据
 */
function connectNodes(connection: Connection): void {
  workflowStore.connectNodes(connection)
}

/**
 * 同步画布节点选择状态。
 *
 * @param event 节点点击事件
 */
function selectCanvasNode(event: NodeMouseEvent): void {
  workflowStore.selectNode(event.node.id)
  inspectorCollapsed.value = false
}

/**
 * 同步画布连线选择状态。
 *
 * @param event 连线点击事件
 */
function selectCanvasEdge(event: EdgeMouseEvent): void {
  workflowStore.selectEdge(event.edge.id)
}

/**
 * 判断键盘事件是否来自文本编辑控件。
 *
 * @param target 键盘事件目标
 * @return 是否正在编辑文本
 */
function isEditableTarget(target: EventTarget | null): boolean {
  return target instanceof HTMLElement
    && (target.isContentEditable || ['INPUT', 'TEXTAREA', 'SELECT'].includes(target.tagName))
}

/**
 * 使用删除键移除当前选中的普通节点或连线。
 *
 * @param event 键盘事件
 */
function deleteSelectedElement(event: KeyboardEvent): void {
  if (!['Backspace', 'Delete'].includes(event.key) || isEditableTarget(event.target)) {
    return
  }
  if (workflowStore.removeSelectedElement()) {
    event.preventDefault()
  }
}

/**
 * 节点拖动结束后保存新位置。
 *
 * @param event 节点拖动事件
 */
function persistNodePosition(event: NodeDragEvent): void {
  workflowStore.updateNodePosition(event.node.id, event.node.position)
}

/**
 * 更新当前节点的配置。
 *
 * @param config 修改字段
 */
function updateSelectedConfig(config: Partial<WorkflowNodeConfig>): void {
  if (selectedNodeId.value) {
    workflowStore.updateNodeConfig(selectedNodeId.value, config)
  }
}

/**
 * 从输入事件中读取文本值。
 *
 * @param event 输入事件
 * @return 文本值
 */
function inputValue(event: Event): string {
  return (event.target as HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement).value
}

/**
 * 从输入事件中读取数值。
 *
 * @param event 输入事件
 * @return 数值
 */
function numericValue(event: Event): number {
  return Number(inputValue(event))
}

/**
 * 同步当前大模型节点的模型主键和名称。
 *
 * @param event 模型选择事件
 */
function updateSelectedModel(event: Event): void {
  const modelConfigId = numericValue(event)
  const model = chatModels.value.find(({ id }) => id === modelConfigId)
  updateSelectedConfig({
    modelConfigId,
    model: model?.name,
  })
}

/**
 * 切换知识节点绑定的知识库。
 *
 * @param knowledgeBaseId 知识库主键
 * @param checked 是否选中
 */
function toggleKnowledgeBase(knowledgeBaseId: number, checked: boolean): void {
  const selectedIds = selectedConfig.value?.knowledgeBaseIds ?? []
  updateSelectedConfig({
    knowledgeBaseIds: checked
      ? [...selectedIds, knowledgeBaseId]
      : selectedIds.filter(id => id !== knowledgeBaseId),
  })
}

/**
 * 切换布尔节点配置。
 *
 * @param key 配置键
 */
function toggleConfig(key: 'stream' | 'showReferences' | 'queryOptimization'): void {
  updateSelectedConfig({
    [key]: !selectedConfig.value?.[key],
  })
}

/**
 * 调用画布放大方法。
 */
function zoomCanvasIn(): void {
  void zoomIn()
}

/**
 * 调用画布缩小方法。
 */
function zoomCanvasOut(): void {
  void zoomOut()
}

/**
 * 将全部节点适配到当前画布。
 */
function fitCanvas(): void {
  void fitView({ padding: 0.2 })
}

/**
 * 切换右侧配置面板。
 */
function toggleInspector(): void {
  inspectorCollapsed.value = !inspectorCollapsed.value
  if (inspectorCollapsed.value && mobileWorkflowPanel.value === 'inspector') {
    mobileWorkflowPanel.value = 'canvas'
  }
}

/**
 * 切换移动端工作流面板。
 *
 * @param panel 目标面板
 */
function showMobileWorkflowPanel(panel: 'library' | 'canvas' | 'inspector'): void {
  mobileWorkflowPanel.value = panel
  if (panel === 'inspector') {
    inspectorCollapsed.value = false
  }
}

/**
 * 保存当前 Agent 的新工作流草稿版本。
 */
async function saveDraft(): Promise<void> {
  if (isSavingDraft.value) {
    return
  }
  const agentId = props.agent.id
  const draft = workflowStore.toDraft()
  const serializedDraft = JSON.stringify(draft)
  const requestSequence = ++saveSequence
  isSavingDraft.value = true
  workbenchError.value = ''
  try {
    const response = await apiRequest<WorkflowDraftResponse>(
      `/api/admin/v1/agents/${agentId}/workflow-drafts`,
      {
        method: 'POST',
        body: JSON.stringify({ workflow: draft }),
      },
    )
    if (
      isUnmounted
      || requestSequence !== saveSequence
      || props.agent.id !== agentId
    ) {
      return
    }
    workflowVersion.value = response.version
    if (JSON.stringify(workflowStore.toDraft()) === serializedDraft) {
      workflowStore.markSaved()
    }
  } catch (error) {
    if (!isUnmounted && requestSequence === saveSequence) {
      workbenchError.value = errorDetail(error)
    }
  } finally {
    if (!isUnmounted && requestSequence === saveSequence) {
      isSavingDraft.value = false
    }
  }
}

onMounted(() => {
  window.addEventListener('keydown', deleteSelectedElement)
  void loadWorkbench()
})
watch(
  () => props.agent.id,
  () => {
    saveSequence += 1
    isSavingDraft.value = false
    void loadWorkflowDraft(props.agent)
  },
)
watch(
  () => props.focusNodeId,
  () => {
    void focusRequestedNode()
  },
)
onBeforeUnmount(() => {
  isUnmounted = true
  catalogLoadSequence += 1
  workflowLoadSequence += 1
  saveSequence += 1
  window.removeEventListener('keydown', deleteSelectedElement)
})
</script>

<template>
  <main class="workbench-shell">
    <header class="workbench-header">
      <div class="workbench-title">
        <span class="workbench-app-icon"><Workflow :size="18" /></span>
        <div class="workbench-title__copy">
          <strong>{{ props.agent.name }}</strong>
          <span>Agent 工作流 · 草稿 v{{ workflowVersion }}</span>
        </div>
      </div>

      <div
        class="save-status"
        :class="{
          'save-status--dirty': isDirty,
          'save-status--saving': isSavingDraft,
        }"
      >
        {{ isSavingDraft ? '正在保存' : isDirty ? '有未保存更改' : '所有更改已保存' }}
      </div>

      <button
        class="primary-button"
        type="button"
        data-testid="save-workflow-button"
        title="保存草稿"
        aria-label="保存草稿"
        :disabled="!isDirty || isLoadingWorkflow || isSavingDraft"
        @click="saveDraft"
      >
        <LoaderCircle v-if="isSavingDraft" class="spin" :size="15" />
        <Save v-else :size="15" />
        <span>{{ isSavingDraft ? '保存中' : '保存草稿' }}</span>
      </button>
    </header>

    <div
      class="workbench-grid"
      :class="{ 'workbench-grid--inspector-collapsed': inspectorCollapsed }"
    >
      <nav class="mobile-workflow-toolbar" aria-label="移动端工作流面板">
        <button
          type="button"
          data-testid="mobile-workflow-panel-library"
          :class="{ 'mobile-workflow-toolbar__button--active': mobileWorkflowPanel === 'library' }"
          :aria-pressed="mobileWorkflowPanel === 'library'"
          @click="showMobileWorkflowPanel('library')"
        >
          <Braces :size="14" />
          <span>节点库</span>
        </button>
        <button
          type="button"
          data-testid="mobile-workflow-panel-canvas"
          :class="{ 'mobile-workflow-toolbar__button--active': mobileWorkflowPanel === 'canvas' }"
          :aria-pressed="mobileWorkflowPanel === 'canvas'"
          @click="showMobileWorkflowPanel('canvas')"
        >
          <Workflow :size="14" />
          <span>画布</span>
        </button>
        <button
          type="button"
          data-testid="mobile-workflow-panel-inspector"
          :class="{ 'mobile-workflow-toolbar__button--active': mobileWorkflowPanel === 'inspector' }"
          :aria-pressed="mobileWorkflowPanel === 'inspector'"
          @click="showMobileWorkflowPanel('inspector')"
        >
          <PanelRightOpen :size="14" />
          <span>节点配置</span>
        </button>
      </nav>

      <aside
        class="node-library"
        :class="{ 'mobile-workflow-panel--active': mobileWorkflowPanel === 'library' }"
        aria-label="工作流节点库"
      >
        <div class="panel-heading">
          <strong>节点库</strong>
          <span>拖拽至画布</span>
        </div>

        <label class="node-search">
          <Search :size="14" />
          <input
            v-model="searchQuery"
            type="search"
            aria-label="搜索节点或工具"
            placeholder="搜索节点或工具"
          />
        </label>

        <div class="node-library__groups">
          <section v-for="group in filteredGroups" :key="group.label" class="node-group">
            <div class="node-group__heading">
              <span>{{ group.label }}</span>
              <span>{{ group.items.length }}</span>
            </div>
            <button
              v-for="item in group.items"
              :key="`${group.label}-${item.label}`"
              class="node-library-item"
              :class="`node-library-item--${item.tone}`"
              type="button"
              draggable="true"
              @dragstart="startNodeDrag($event, item.kind)"
              @click="addNodeFromLibrary(item.kind)"
            >
              <component :is="item.icon" :size="16" />
              <span>{{ item.label }}</span>
            </button>
          </section>
        </div>

        <div v-if="filteredGroups.length === 0" class="node-library__empty">
          没有匹配节点
        </div>
      </aside>

      <section
        ref="canvasElement"
        class="workflow-canvas"
        :class="{ 'mobile-workflow-panel--active': mobileWorkflowPanel === 'canvas' }"
        aria-label="工作流画布"
        @dragover="allowCanvasDrop"
        @drop="dropNode"
      >
        <p
          v-if="workflowIssueMessage && !isLoadingWorkflow && !workbenchError"
          class="workflow-issue"
          data-testid="workflow-issue"
          role="alert"
        >
          {{ workflowIssueMessage }}
        </p>
        <p v-if="workbenchError" class="workbench-error" role="alert">
          {{ workbenchError }}
        </p>
        <div v-if="isLoadingWorkflow" class="workflow-loading" aria-live="polite">
          <LoaderCircle class="spin" :size="16" />
          <span>正在加载工作流草稿</span>
        </div>
        <div class="canvas-breadcrumb">
          <Workflow :size="12" />
          <span>主流程</span>
          <span>/</span>
          <strong>{{ props.agent.name }}</strong>
        </div>

        <VueFlow
          id="haozgpt-workflow"
          v-model:nodes="nodes"
          v-model:edges="edges"
          :node-types="nodeTypes"
          :default-viewport="{ x: 10, y: 20, zoom: 0.82 }"
          :min-zoom="0.45"
          :max-zoom="1.5"
          :snap-to-grid="true"
          :snap-grid="[18, 18]"
          :default-edge-options="{ type: 'smoothstep' }"
          :connection-line-style="{ stroke: '#54a99c', strokeWidth: 2 }"
          :delete-key-code="null"
          fit-view-on-init
          @connect="connectNodes"
          @node-click="selectCanvasNode"
          @edge-click="selectCanvasEdge"
          @node-drag-stop="persistNodePosition"
        />

        <button
          v-if="inspectorCollapsed"
          class="inspector-open-button"
          type="button"
          title="展开配置"
          aria-label="展开配置"
          @click="toggleInspector"
        >
          <PanelRightOpen :size="16" />
        </button>

        <div class="canvas-tools" aria-label="画布缩放">
          <button class="icon-button" type="button" title="缩小" @click="zoomCanvasOut">
            <ZoomOut :size="15" />
          </button>
          <button class="icon-button" type="button" title="放大" @click="zoomCanvasIn">
            <ZoomIn :size="15" />
          </button>
          <button class="icon-button" type="button" title="适应画布" @click="fitCanvas">
            <Maximize2 :size="15" />
          </button>
        </div>
      </section>

      <aside
        v-if="!inspectorCollapsed"
        class="node-inspector"
        :class="{ 'mobile-workflow-panel--active': mobileWorkflowPanel === 'inspector' }"
        aria-label="节点配置"
      >
        <div class="inspector-header">
          <span class="inspector-header__icon">
            <component :is="selectedNodeIcon" :size="16" />
          </span>
          <div>
            <strong>{{ selectedNode?.data.title ?? '节点配置' }}</strong>
            <span>{{ selectedNode?.data.subtitle ?? '选择画布节点' }}</span>
          </div>
          <button
            class="icon-button"
            type="button"
            title="收起配置"
            aria-label="收起配置"
            @click="toggleInspector"
          >
            <PanelRightClose :size="16" />
          </button>
        </div>

        <div class="inspector-tabs" role="tablist">
          <button
            v-for="tab in [
              { id: 'config', label: '配置' },
              { id: 'input', label: '输入' },
              { id: 'output', label: '输出' },
            ] as const"
            :key="tab.id"
            class="inspector-tab"
            :class="{ 'inspector-tab--active': inspectorTab === tab.id }"
            type="button"
            role="tab"
            :aria-selected="inspectorTab === tab.id"
            @click="inspectorTab = tab.id"
          >
            {{ tab.label }}
          </button>
        </div>

        <div v-if="selectedNode && inspectorTab === 'config'" class="inspector-content">
          <template v-if="selectedNode.data.kind === 'llm'">
            <section class="form-section">
              <div class="form-section__heading">
                <strong>模型设置</strong>
                <span>节点级覆盖</span>
              </div>
              <label class="field">
                <span class="field__label">模型 <small>必填</small></span>
                <span class="select-control">
                  <select
                    :value="selectedConfig?.modelConfigId"
                    @change="updateSelectedModel"
                  >
                    <option v-for="model in chatModels" :key="model.id" :value="model.id">
                      {{ model.name }}
                    </option>
                  </select>
                  <ChevronDown :size="14" />
                </span>
              </label>
              <label class="field">
                <span class="field__label">
                  温度
                  <small>{{ Number(selectedConfig?.temperature ?? 0.3).toFixed(1) }}</small>
                </span>
                <input
                  class="range-control"
                  type="range"
                  min="0"
                  max="1"
                  step="0.1"
                  :value="selectedConfig?.temperature"
                  @input="updateSelectedConfig({ temperature: numericValue($event) })"
                />
              </label>
            </section>

            <section class="form-section">
              <div class="form-section__heading">
                <strong>提示词</strong>
                <span>支持变量</span>
              </div>
              <label class="field">
                <span class="field__label">系统提示词</span>
                <textarea
                  class="textarea-control"
                  :value="selectedConfig?.prompt"
                  @input="updateSelectedConfig({ prompt: inputValue($event) })"
                />
              </label>
              <span class="variable-chip">知识检索.结果引用</span>
            </section>

            <section class="form-section">
              <div class="form-section__heading">
                <strong>响应设置</strong>
              </div>
              <button
                class="toggle-row"
                type="button"
                :aria-pressed="Boolean(selectedConfig?.stream)"
                @click="toggleConfig('stream')"
              >
                <span>流式输出</span>
                <span class="toggle" :class="{ 'toggle--on': selectedConfig?.stream }" />
              </button>
              <button
                class="toggle-row"
                type="button"
                :aria-pressed="Boolean(selectedConfig?.showReferences)"
                @click="toggleConfig('showReferences')"
              >
                <span>展示引用来源</span>
                <span class="toggle" :class="{ 'toggle--on': selectedConfig?.showReferences }" />
              </button>
            </section>
          </template>

          <template v-else-if="selectedNode.data.kind === 'knowledge'">
            <section class="form-section">
              <div class="form-section__heading">
                <strong>检索设置</strong>
              </div>
              <label class="field">
                <span class="field__label">知识库 <small>可多选</small></span>
                <span class="checkbox-list">
                  <label v-for="knowledgeBase in agentKnowledgeBases" :key="knowledgeBase.id">
                    <input
                      type="checkbox"
                      :value="knowledgeBase.id"
                      :checked="selectedConfig?.knowledgeBaseIds?.includes(knowledgeBase.id)"
                      @change="toggleKnowledgeBase(
                        knowledgeBase.id,
                        ($event.target as HTMLInputElement).checked,
                      )"
                    />
                    <span>{{ knowledgeBase.name }}</span>
                  </label>
                  <span v-if="!agentKnowledgeBases.length">当前 Agent 未绑定知识库</span>
                </span>
              </label>
              <label class="field">
                <span class="field__label">检索模式</span>
                <span class="select-control">
                  <select
                    :value="selectedConfig?.retrievalMode ?? 'HYBRID'"
                    @change="updateSelectedConfig({
                      retrievalMode: inputValue($event) as 'SEMANTIC' | 'KEYWORD' | 'HYBRID',
                    })"
                  >
                    <option value="SEMANTIC">语义</option>
                    <option value="KEYWORD">关键词</option>
                    <option value="HYBRID">混合</option>
                  </select>
                  <ChevronDown :size="14" />
                </span>
              </label>
              <button
                class="toggle-row"
                type="button"
                data-testid="query-optimization-toggle"
                :aria-pressed="Boolean(selectedConfig?.queryOptimization)"
                @click="toggleConfig('queryOptimization')"
              >
                <span>问题优化</span>
                <span
                  class="toggle"
                  :class="{ 'toggle--on': selectedConfig?.queryOptimization }"
                />
              </button>
              <label class="field">
                <span class="field__label">
                  引用预算
                  <small>{{ selectedConfig?.citationTokenBudget ?? 3000 }} Tokens</small>
                </span>
                <input
                  class="range-control"
                  type="range"
                  min="100"
                  max="3000"
                  step="100"
                  :value="selectedConfig?.citationTokenBudget ?? 3000"
                  @input="updateSelectedConfig({ citationTokenBudget: numericValue($event) })"
                />
              </label>
            </section>
          </template>

          <template v-else>
            <section class="form-section">
              <div class="form-section__heading">
                <strong>节点信息</strong>
              </div>
              <div class="read-only-field">
                <span>节点类型</span>
                <strong>{{ selectedNode.data.title }}</strong>
              </div>
              <div class="read-only-field">
                <span>节点说明</span>
                <strong>{{ selectedNode.data.subtitle }}</strong>
              </div>
            </section>
          </template>
        </div>

        <div v-else-if="selectedNode" class="inspector-content">
          <section class="form-section">
            <div class="form-section__heading">
              <strong>{{ inspectorTab === 'input' ? '输入字段' : '输出字段' }}</strong>
              <span>{{ selectedRows.length }}</span>
            </div>
            <div v-for="row in selectedRows" :key="row.label" class="schema-row">
              <span>{{ row.label }}</span>
              <strong>{{ row.value }}</strong>
            </div>
          </section>
        </div>

        <div v-else class="inspector-empty">选择一个节点查看配置</div>
      </aside>
    </div>
  </main>
</template>

<style scoped>
.workbench-shell {
  width: 100%;
  height: 100%;
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-rows: 54px minmax(0, 1fr);
  overflow: hidden;
  background: var(--color-canvas);
}

.workbench-header {
  position: relative;
  z-index: 20;
  min-width: 0;
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto auto;
  align-items: center;
  gap: 16px;
  padding: 0 14px;
  background: #ffffff;
  border-bottom: 1px solid var(--color-line);
}

.workbench-title {
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 10px;
}

.workbench-app-icon {
  width: 32px;
  height: 32px;
  flex: 0 0 auto;
  display: grid;
  place-items: center;
  color: var(--color-accent-strong);
  background: var(--color-accent-soft);
  border-radius: 6px;
}

.workbench-title__copy {
  min-width: 0;
}

.workbench-title__copy strong,
.workbench-title__copy span {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.workbench-title__copy strong {
  color: var(--color-ink);
  font-size: 13px;
}

.workbench-title__copy span {
  margin-top: 3px;
  color: var(--color-subtle);
  font-size: 9px;
}

.save-status {
  display: flex;
  align-items: center;
  gap: 7px;
  color: #64716f;
  font-size: 10px;
  white-space: nowrap;
}

.save-status::before {
  content: "";
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #2caf7d;
  box-shadow: 0 0 0 3px #e3f5ee;
}

.save-status--dirty {
  color: #9b681f;
}

.save-status--dirty::before,
.save-status--saving::before {
  background: #d38a28;
  box-shadow: 0 0 0 3px #fff1d9;
}

.primary-button {
  height: 34px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  padding: 0 13px;
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
  border-radius: 6px;
  font-size: 11px;
  font-weight: 700;
}

.primary-button:disabled {
  color: #73817e;
  background: #e5eae8;
  border-color: #d8dfdd;
}

.workbench-grid {
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-columns: 220px minmax(0, 1fr) 300px;
  transition: grid-template-columns 160ms ease;
}

.workbench-grid--inspector-collapsed {
  grid-template-columns: 220px minmax(0, 1fr);
}

.mobile-workflow-toolbar {
  display: none;
}

.node-library {
  min-width: 0;
  min-height: 0;
  display: grid;
  grid-template-rows: auto auto minmax(0, 1fr);
  padding: 15px 12px;
  background: #f8fafc;
  border-right: 1px solid var(--color-line);
  overflow: hidden;
}

.panel-heading,
.node-group__heading,
.form-section__heading,
.field__label {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.panel-heading {
  margin-bottom: 12px;
}

.panel-heading strong {
  color: #263330;
  font-size: 13px;
}

.panel-heading span,
.node-group__heading,
.form-section__heading span {
  color: #899592;
  font-size: 10px;
}

.node-search {
  height: 34px;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 10px;
  margin-bottom: 14px;
  color: #96a29f;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 5px;
}

.node-search:focus-within {
  border-color: rgba(51, 112, 255, 0.65);
  box-shadow: 0 0 0 2px rgba(51, 112, 255, 0.09);
}

.node-search input {
  min-width: 0;
  width: 100%;
  color: #384542;
  background: transparent;
  border: 0;
  font-size: 11px;
}

.node-library__groups {
  min-height: 0;
  overflow: auto;
  scrollbar-width: thin;
}

.node-group {
  margin-bottom: 17px;
}

.node-group__heading {
  padding: 0 3px 7px;
  font-weight: 700;
}

.node-library-item {
  width: 100%;
  height: 38px;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 9px;
  margin-bottom: 3px;
  color: #44514f;
  background: transparent;
  border: 1px solid transparent;
  border-radius: 5px;
  font-size: 12px;
  text-align: left;
}

.node-library-item:hover {
  background: var(--color-accent-soft);
  border-color: #dce5f3;
}

.node-library-item svg {
  flex: 0 0 auto;
  color: #697976;
}

.node-library-item--model svg {
  color: var(--color-accent);
}

.node-library-item--data svg {
  color: #4079a3;
}

.node-library-item--logic svg {
  color: #bd8128;
}

.node-library-item--tool svg {
  color: #805aaa;
}

.node-library__empty,
.inspector-empty {
  color: #8a9693;
  font-size: 11px;
  text-align: center;
}

.node-library__empty {
  padding: 28px 8px;
}

.workflow-canvas {
  position: relative;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  background-color: var(--color-canvas);
  background-image: radial-gradient(circle, #bcc8c5 0.7px, transparent 0.8px);
  background-size: 18px 18px;
}

.workflow-canvas :deep(.vue-flow) {
  background: transparent;
}

.workflow-canvas :deep(.vue-flow__pane) {
  cursor: grab;
}

.workflow-canvas :deep(.vue-flow__pane.dragging) {
  cursor: grabbing;
}

.workflow-canvas :deep(.vue-flow__edge-path) {
  stroke: #54a99c;
  stroke-width: 2;
}

.workflow-canvas :deep(.vue-flow__edge.selected .vue-flow__edge-path) {
  stroke: var(--color-accent-strong);
}

.canvas-breadcrumb,
.workflow-loading,
.workbench-error,
.workflow-issue {
  position: absolute;
  left: 16px;
  z-index: 9;
}

.canvas-breadcrumb {
  top: 14px;
  display: flex;
  align-items: center;
  gap: 7px;
  max-width: calc(100% - 74px);
  padding: 7px 9px;
  color: #6e7c79;
  background: rgba(255, 255, 255, 0.94);
  border: 1px solid #dbe3e1;
  border-radius: 5px;
  box-shadow: 0 2px 8px rgba(35, 61, 57, 0.05);
  font-size: 10px;
  pointer-events: none;
}

.canvas-breadcrumb strong {
  min-width: 0;
  overflow: hidden;
  color: #394744;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.workflow-loading,
.workbench-error,
.workflow-issue {
  top: 54px;
  max-width: min(420px, calc(100% - 32px));
  padding: 8px 10px;
  border-radius: 5px;
  font-size: 10px;
}

.workflow-loading {
  display: flex;
  align-items: center;
  gap: 7px;
  color: #526078;
  background: #ffffff;
  border: 1px solid #d8e0ea;
}

.workbench-error {
  color: #9f342d;
  background: #fff1ef;
  border: 1px solid #f0cbc7;
}

.workflow-issue {
  color: #963b35;
  background: #fff4f2;
  border: 1px solid #efcfcb;
}

.canvas-tools {
  position: absolute;
  right: 14px;
  bottom: 14px;
  z-index: 12;
  display: flex;
  align-items: center;
  gap: 2px;
  padding: 3px;
  background: #ffffff;
  border: 1px solid #d8e0ea;
  border-radius: 6px;
  box-shadow: 0 3px 10px rgba(30, 52, 48, 0.08);
}

.icon-button,
.inspector-open-button {
  width: 32px;
  height: 32px;
  display: grid;
  place-items: center;
  padding: 0;
  color: #586663;
  background: transparent;
  border: 1px solid transparent;
  border-radius: 6px;
}

.icon-button:hover,
.inspector-open-button:hover {
  color: #23312f;
  background: var(--color-accent-soft);
}

.canvas-tools .icon-button {
  width: 29px;
  height: 29px;
}

.inspector-open-button {
  position: absolute;
  top: 14px;
  right: 14px;
  z-index: 12;
  background: #ffffff;
  border-color: #d8e0ea;
  box-shadow: 0 3px 10px rgba(30, 52, 48, 0.08);
}

.node-inspector {
  min-width: 0;
  min-height: 0;
  padding: 14px;
  background: #fbfcfc;
  border-left: 1px solid var(--color-line);
  overflow: auto;
  scrollbar-width: thin;
}

.inspector-header {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding-bottom: 13px;
  border-bottom: 1px solid #e3e9e7;
}

.inspector-header__icon {
  width: 30px;
  height: 30px;
  flex: 0 0 auto;
  display: grid;
  place-items: center;
  color: var(--color-accent-strong);
  background: var(--color-accent-soft);
  border-radius: 5px;
}

.inspector-header > div {
  min-width: 0;
  flex: 1;
}

.inspector-header strong,
.inspector-header span {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.inspector-header strong {
  color: #2d3a38;
  font-size: 13px;
}

.inspector-header span {
  margin-top: 4px;
  color: #899693;
  font-size: 10px;
}

.inspector-tabs {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  margin: 12px 0 15px;
  border-bottom: 1px solid #e1e7e5;
}

.inspector-tab {
  position: relative;
  height: 31px;
  color: #798683;
  background: transparent;
  border: 0;
  font-size: 11px;
}

.inspector-tab--active {
  color: var(--color-accent-strong);
  font-weight: 700;
}

.inspector-tab--active::after {
  content: "";
  position: absolute;
  left: 20%;
  right: 20%;
  bottom: -1px;
  height: 2px;
  background: var(--color-accent);
}

.form-section {
  margin-bottom: 18px;
}

.form-section__heading {
  margin-bottom: 10px;
}

.form-section__heading strong {
  color: #2f3c3a;
  font-size: 11px;
}

.field {
  display: block;
  margin-bottom: 12px;
}

.field__label {
  margin-bottom: 6px;
  color: #4c5b59;
  font-size: 11px;
  font-weight: 650;
}

.field__label small {
  color: #98a4a2;
  font-size: 9px;
  font-weight: 500;
}

.select-control {
  min-height: 36px;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 0 9px;
  background: #ffffff;
  border: 1px solid #dfe5e4;
  border-radius: 5px;
}

.select-control:focus-within {
  border-color: rgba(51, 112, 255, 0.65);
  box-shadow: 0 0 0 2px rgba(51, 112, 255, 0.09);
}

.select-control select {
  min-width: 0;
  width: 100%;
  color: #344054;
  background: transparent;
  border: 0;
  appearance: none;
  font-size: 11px;
}

.select-control svg {
  color: #8c9997;
  pointer-events: none;
}

.checkbox-list {
  display: grid;
  gap: 7px;
  padding: 9px;
  background: #ffffff;
  border: 1px solid #dfe5e4;
  border-radius: 5px;
}

.checkbox-list label {
  display: flex;
  align-items: center;
  gap: 7px;
  color: #4d5a58;
  font-size: 10px;
}

.checkbox-list input {
  width: 14px;
  height: 14px;
  accent-color: var(--color-accent);
}

.checkbox-list > span {
  color: #899693;
  font-size: 10px;
}

.textarea-control {
  width: 100%;
  height: 104px;
  display: block;
  resize: vertical;
  padding: 9px 10px;
  color: #526078;
  background: #ffffff;
  border: 1px solid #dfe5e4;
  border-radius: 5px;
  font-size: 11px;
  line-height: 1.55;
}

.textarea-control:focus {
  border-color: rgba(51, 112, 255, 0.65);
  box-shadow: 0 0 0 2px rgba(51, 112, 255, 0.09);
}

.range-control {
  width: 100%;
  height: 4px;
  accent-color: var(--color-accent);
}

.variable-chip {
  display: inline-flex;
  align-items: center;
  padding: 4px 6px;
  color: var(--color-accent-strong);
  background: var(--color-accent-soft);
  border: 1px solid #ceeae4;
  border-radius: 4px;
  font-size: 9px;
}

.toggle-row {
  width: 100%;
  height: 38px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0;
  color: #4b5957;
  background: transparent;
  border: 0;
  border-top: 1px solid #e8eceb;
  font-size: 11px;
  text-align: left;
}

.toggle {
  width: 28px;
  height: 16px;
  position: relative;
  flex: 0 0 auto;
  border-radius: 10px;
  background: #cad3d1;
  transition: background 140ms ease;
}

.toggle::after {
  content: "";
  position: absolute;
  top: 2px;
  left: 2px;
  width: 12px;
  height: 12px;
  border-radius: 50%;
  background: #ffffff;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.12);
  transition: transform 140ms ease;
}

.toggle--on {
  background: var(--color-accent);
}

.toggle--on::after {
  transform: translateX(12px);
}

.read-only-field,
.schema-row {
  min-height: 42px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  color: #6a7774;
  border-bottom: 1px solid #e9eeec;
  font-size: 10px;
}

.read-only-field strong,
.schema-row strong {
  overflow: hidden;
  color: #394744;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.inspector-empty {
  padding: 32px 12px;
}

.spin {
  animation: spin 800ms linear infinite;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

@media (max-width: 1024px) {
  .workbench-grid {
    grid-template-columns: 190px minmax(0, 1fr) 260px;
  }

  .workbench-grid--inspector-collapsed {
    grid-template-columns: 190px minmax(0, 1fr);
  }
}

@media (max-width: 820px) {
  .workbench-shell {
    grid-template-rows: 54px minmax(0, 1fr);
  }

  .save-status {
    display: none;
  }

  .workbench-grid,
  .workbench-grid--inspector-collapsed {
    grid-template-columns: minmax(0, 1fr);
    grid-template-rows: 42px minmax(0, 1fr);
  }

  .mobile-workflow-toolbar {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 4px;
    padding: 5px 8px;
    background: #f7f9fc;
    border-bottom: 1px solid var(--color-line);
  }

  .mobile-workflow-toolbar button {
    min-width: 0;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    gap: 5px;
    color: #667085;
    background: transparent;
    border: 1px solid transparent;
    border-radius: 5px;
    font-size: 10px;
  }

  .mobile-workflow-toolbar .mobile-workflow-toolbar__button--active {
    color: var(--color-accent-strong);
    background: #ffffff;
    border-color: #d9e2f0;
  }

  .node-library,
  .workflow-canvas,
  .node-inspector {
    display: none;
    grid-row: 2;
  }

  .node-library.mobile-workflow-panel--active {
    display: grid;
  }

  .workflow-canvas.mobile-workflow-panel--active,
  .node-inspector.mobile-workflow-panel--active {
    display: block;
  }

  .inspector-open-button {
    display: none;
  }
}

@media (max-width: 520px) {
  .workbench-header {
    grid-template-columns: minmax(0, 1fr) auto;
    gap: 8px;
    padding-inline: 10px;
  }

  .workbench-title__copy span,
  .primary-button span {
    display: none;
  }

  .primary-button {
    width: 34px;
    padding: 0;
  }
}

@media (prefers-reduced-motion: reduce) {
  .workbench-grid,
  .toggle,
  .toggle::after {
    transition: none;
  }

  .spin {
    animation: none;
  }
}
</style>
