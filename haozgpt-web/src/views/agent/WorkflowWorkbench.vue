<script setup lang="ts">
import { computed, markRaw, ref, type Component } from 'vue'
import { storeToRefs } from 'pinia'
import {
  VueFlow,
  useVueFlow,
  type Connection,
  type NodeDragEvent,
  type NodeMouseEvent,
} from '@vue-flow/core'
import {
  ArrowLeft,
  Bot,
  BookOpen,
  Braces,
  ChevronDown,
  ChevronUp,
  CircleStop,
  Database,
  FlaskConical,
  GitBranch,
  Globe,
  History,
  LayoutDashboard,
  Maximize2,
  PanelRightClose,
  PanelRightOpen,
  Play,
  Rocket,
  Save,
  Search,
  Settings,
  Sparkles,
  TerminalSquare,
  Wrench,
  Workflow,
  ZoomIn,
  ZoomOut,
} from '@lucide/vue'
import WorkflowNode from './components/WorkflowNode.vue'
import {
  useWorkflowStore,
  type WorkflowNodeConfig,
  type WorkflowNodeKind,
} from '../../stores/workflow'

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
const debugExpanded = ref(false)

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
    .map((group) => ({
      ...group,
      items: group.items.filter((item) => item.label.toLocaleLowerCase().includes(query)),
    }))
    .filter((group) => group.items.length > 0)
})

const selectedConfig = computed(() => selectedNode.value?.data.config)
const selectedRows = computed(() => selectedNode.value?.data.rows ?? [])
const selectedNodeIcon = computed(() =>
  selectedNode.value ? nodeIcons[selectedNode.value.data.kind] : Bot,
)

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

  const position = screenToFlowCoordinate({
    x: event.clientX,
    y: event.clientY,
  })
  workflowStore.addNode(kind, position)
}

/**
 * 通过点击把节点添加到当前画布中心附近。
 *
 * @param kind 节点类型
 */
function addNodeFromLibrary(kind: WorkflowNodeKind): void {
  const bounds = canvasElement.value?.getBoundingClientRect()
  const screenPosition = bounds
    ? {
        x: bounds.left + bounds.width / 2,
        y: bounds.top + bounds.height / 2,
      }
    : { x: 640, y: 420 }
  const position = screenToFlowCoordinate(screenPosition)
  const offset = nodes.value.length * 8
  workflowStore.addNode(kind, {
    x: position.x - 105 + offset,
    y: position.y - 60 + offset,
  })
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
 * 切换布尔节点配置。
 *
 * @param key 配置键
 */
function toggleConfig(key: 'stream' | 'showReferences'): void {
  updateSelectedConfig({
    [key]: !selectedConfig.value?.[key],
  })
}

/**
 * 调用画布缩放方法并忽略动画返回值。
 */
function zoomCanvasIn(): void {
  void zoomIn()
}

/**
 * 调用画布缩小方法并忽略动画返回值。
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
}

/**
 * 切换底部调试台展开状态。
 */
function toggleDebug(): void {
  debugExpanded.value = !debugExpanded.value
}

/**
 * 提交当前本地草稿状态。
 */
function saveDraft(): void {
  workflowStore.markSaved()
}
</script>

<template>
  <main class="workbench-shell">
    <header class="workbench-header">
      <div class="workbench-title">
        <button class="icon-button icon-button--bordered" type="button" title="返回应用列表">
          <ArrowLeft :size="16" />
        </button>
        <div class="workbench-title__copy">
          <strong>智能客服助手</strong>
          <span>Agent 工作流 · 草稿 v1</span>
        </div>
      </div>

      <div class="save-status" :class="{ 'save-status--dirty': isDirty }">
        {{ isDirty ? '有未保存更改' : '所有更改已保存' }}
      </div>

      <div class="workbench-actions">
        <button class="icon-button icon-button--bordered" type="button" title="版本历史" disabled>
          <History :size="16" />
        </button>
        <button class="secondary-button" type="button" @click="toggleDebug">
          <FlaskConical :size="15" />
          <span>调试</span>
        </button>
        <button class="primary-button" type="button" :disabled="!isDirty" @click="saveDraft">
          <Save :size="15" />
          <span>保存草稿</span>
        </button>
        <button class="publish-button" type="button" title="发布" disabled>
          <Rocket :size="15" />
        </button>
      </div>
    </header>

    <div
      class="workbench-grid"
      :class="{
        'workbench-grid--inspector-collapsed': inspectorCollapsed,
      }"
    >
      <aside class="feature-rail" aria-label="全局功能">
        <div class="feature-rail__logo" title="HaozGPT">
          <Sparkles :size="18" />
        </div>
        <button class="rail-button" type="button" title="应用" disabled>
          <LayoutDashboard :size="18" />
        </button>
        <button class="rail-button" type="button" title="知识库" disabled>
          <Database :size="18" />
        </button>
        <button class="rail-button rail-button--active" type="button" title="工作流">
          <Workflow :size="18" />
        </button>
        <button class="rail-button" type="button" title="工具" disabled>
          <Wrench :size="18" />
        </button>
        <button class="rail-button" type="button" title="运行记录" disabled>
          <History :size="18" />
        </button>
        <div class="feature-rail__spacer" />
        <button class="rail-button" type="button" title="设置" disabled>
          <Settings :size="18" />
        </button>
        <div class="feature-rail__avatar">ZH</div>
      </aside>

      <aside class="node-library">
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

        <div v-if="filteredGroups.length === 0" class="node-library__empty">没有匹配节点</div>
      </aside>

      <section
        ref="canvasElement"
        class="workflow-canvas"
        @dragover="allowCanvasDrop"
        @drop="dropNode"
      >
        <div class="canvas-breadcrumb">
          <Workflow :size="12" />
          <span>主流程</span>
          <span>/</span>
          <strong>客服知识问答</strong>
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
          fit-view-on-init
          @connect="connectNodes"
          @node-click="selectCanvasNode"
          @node-drag-stop="persistNodePosition"
        />

        <button
          v-if="inspectorCollapsed"
          class="inspector-open-button"
          type="button"
          title="展开配置"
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

        <section class="debug-dock" :class="{ 'debug-dock--expanded': debugExpanded }">
          <button class="debug-dock__toggle" type="button" @click="toggleDebug">
            <TerminalSquare :size="15" />
            <strong>调试台</strong>
            <span class="debug-dock__summary">当前草稿暂无运行记录</span>
            <span class="debug-dock__state">等待运行</span>
            <ChevronDown v-if="debugExpanded" :size="15" />
            <ChevronUp v-else :size="15" />
          </button>
          <div v-if="debugExpanded" class="debug-dock__body">
            <div class="debug-empty">
              <FlaskConical :size="20" />
              <strong>暂无调试记录</strong>
              <span>当前草稿还没有运行记录</span>
            </div>
          </div>
        </section>
      </section>

      <aside v-if="!inspectorCollapsed" class="node-inspector">
        <div class="inspector-header">
          <span class="inspector-header__icon">
            <component :is="selectedNodeIcon" :size="16" />
          </span>
          <div>
            <strong>{{ selectedNode?.data.title ?? '节点配置' }}</strong>
            <span>{{ selectedNode?.data.subtitle ?? '选择画布节点' }}</span>
          </div>
          <button class="icon-button" type="button" title="收起配置" @click="toggleInspector">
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
                    :value="selectedConfig?.model"
                    @change="updateSelectedConfig({ model: inputValue($event) })"
                  >
                    <option>Qwen3-32B</option>
                    <option>GPT-5</option>
                    <option>DeepSeek-V3</option>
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
                <span class="field__label">知识库</span>
                <span class="select-control">
                  <select
                    :value="selectedConfig?.knowledgeBase"
                    @change="updateSelectedConfig({ knowledgeBase: inputValue($event) })"
                  >
                    <option>HaozGPT 产品文档</option>
                    <option>研发规范知识库</option>
                  </select>
                  <ChevronDown :size="14" />
                </span>
              </label>
              <label class="field">
                <span class="field__label">召回数量 <small>{{ selectedConfig?.topK ?? 6 }}</small></span>
                <input
                  class="range-control"
                  type="range"
                  min="1"
                  max="12"
                  step="1"
                  :value="selectedConfig?.topK"
                  @input="updateSelectedConfig({ topK: numericValue($event) })"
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
  width: 100vw;
  height: 100vh;
  min-height: 640px;
  display: grid;
  grid-template-rows: 52px minmax(0, 1fr);
  overflow: hidden;
  background: var(--color-canvas);
}

.workbench-header {
  position: relative;
  z-index: 30;
  display: grid;
  grid-template-columns: minmax(248px, 1fr) auto minmax(340px, 1fr);
  align-items: center;
  gap: 16px;
  padding: 0 16px 0 14px;
  background: #fbfcfc;
  border-bottom: 1px solid var(--color-line);
}

.workbench-title,
.workbench-actions {
  display: flex;
  align-items: center;
}

.workbench-title {
  min-width: 0;
  gap: 10px;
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
  color: #1c2826;
  font-size: 14px;
  line-height: 1.1;
}

.workbench-title__copy span {
  margin-top: 4px;
  color: #83908e;
  font-size: 10px;
}

.save-status {
  display: flex;
  align-items: center;
  gap: 7px;
  color: #64716f;
  font-size: 11px;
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

.save-status--dirty::before {
  background: #d38a28;
  box-shadow: 0 0 0 3px #fff1d9;
}

.workbench-actions {
  justify-content: flex-end;
  gap: 7px;
}

.icon-button,
.rail-button {
  display: grid;
  place-items: center;
  border: 1px solid transparent;
  background: transparent;
}

.icon-button {
  width: 32px;
  height: 32px;
  color: #586663;
  border-radius: 6px;
}

.icon-button:hover:not(:disabled) {
  color: #23312f;
  background: #edf3f1;
}

.icon-button--bordered {
  color: #52615f;
  background: #ffffff;
  border-color: #d9e1df;
}

.icon-button:disabled,
.publish-button:disabled {
  opacity: 0.48;
}

.primary-button,
.secondary-button,
.publish-button {
  height: 34px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 650;
}

.primary-button,
.secondary-button {
  padding: 0 13px;
}

.secondary-button {
  color: #2d3a38;
  background: #ffffff;
  border: 1px solid #d8e0de;
}

.primary-button {
  color: #ffffff;
  background: var(--color-accent-strong);
  border: 1px solid var(--color-accent-strong);
}

.primary-button:disabled {
  color: #73817e;
  background: #e5eae8;
  border-color: #d8dfdd;
}

.publish-button {
  width: 34px;
  color: #ffffff;
  background: var(--color-accent);
  border: 1px solid var(--color-accent);
}

.workbench-grid {
  min-height: 0;
  display: grid;
  grid-template-columns: 62px 246px minmax(0, 1fr) 324px;
  transition: grid-template-columns 160ms ease;
}

.workbench-grid--inspector-collapsed {
  grid-template-columns: 62px 246px minmax(0, 1fr);
}

.feature-rail {
  min-height: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 12px 0;
  color: #93a29f;
  background: var(--color-rail);
  border-right: 1px solid #29413e;
}

.feature-rail__logo {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  margin-bottom: 9px;
  color: #153c38;
  background: #9ce8d8;
  border-radius: 7px;
}

.rail-button {
  width: 34px;
  height: 34px;
  color: #89a09c;
  border-radius: 6px;
}

.rail-button:hover:not(:disabled),
.rail-button--active {
  color: #b4f1e4;
  background: #24423e;
  border-color: #36524f;
}

.rail-button:disabled {
  opacity: 0.7;
}

.feature-rail__spacer {
  flex: 1;
}

.feature-rail__avatar {
  width: 31px;
  height: 31px;
  display: grid;
  place-items: center;
  color: #d4e3e0;
  background: #34514d;
  border: 1px solid #47645f;
  border-radius: 50%;
  font-size: 11px;
  font-weight: 700;
}

.node-library {
  min-width: 0;
  min-height: 0;
  padding: 15px 12px;
  background: #f8faf9;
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
  margin-bottom: 16px;
  color: #96a29f;
  background: #ffffff;
  border: 1px solid var(--color-line);
  border-radius: 5px;
}

.node-search:focus-within {
  border-color: rgba(13, 139, 125, 0.65);
  box-shadow: 0 0 0 2px rgba(13, 139, 125, 0.09);
}

.node-search input {
  min-width: 0;
  width: 100%;
  color: #384542;
  background: transparent;
  border: 0;
  font-size: 11px;
}

.node-search input::placeholder {
  color: #96a29f;
}

.node-library__groups {
  height: calc(100% - 78px);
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
  background: #edf3f1;
  border-color: #e0e8e5;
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

.canvas-breadcrumb {
  position: absolute;
  top: 14px;
  left: 16px;
  z-index: 9;
  display: flex;
  align-items: center;
  gap: 7px;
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
  color: #394744;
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
  border: 1px solid #d8e0de;
  border-radius: 6px;
  box-shadow: 0 3px 10px rgba(30, 52, 48, 0.08);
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
  width: 32px;
  height: 32px;
  display: grid;
  place-items: center;
  color: #53615e;
  background: #ffffff;
  border: 1px solid #d8e0de;
  border-radius: 6px;
  box-shadow: 0 3px 10px rgba(30, 52, 48, 0.08);
}

.debug-dock {
  position: absolute;
  left: 16px;
  right: 126px;
  bottom: 14px;
  z-index: 11;
  color: #5f6d6a;
  background: rgba(255, 255, 255, 0.96);
  border: 1px solid #dbe3e1;
  border-radius: 6px;
  box-shadow: 0 4px 14px rgba(30, 52, 48, 0.07);
  overflow: hidden;
}

.debug-dock--expanded {
  height: 190px;
}

.debug-dock__toggle {
  width: 100%;
  height: 38px;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 10px;
  color: inherit;
  background: transparent;
  border: 0;
  font-size: 10px;
  text-align: left;
}

.debug-dock__toggle strong {
  color: #2f3e3b;
  font-size: 11px;
}

.debug-dock__summary {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.debug-dock__state {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 6px;
  color: #7b8986;
  white-space: nowrap;
}

.debug-dock__state::before {
  content: "";
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #a9b3b1;
}

.debug-dock__body {
  height: calc(100% - 38px);
  display: grid;
  place-items: center;
  border-top: 1px solid #e6ebe9;
}

.debug-empty {
  display: grid;
  justify-items: center;
  gap: 7px;
  color: #82908d;
}

.debug-empty strong {
  color: #4d5a57;
  font-size: 12px;
}

.debug-empty span {
  font-size: 10px;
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
  color: #0a7167;
  background: #e6f5f1;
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
  color: #0a7167;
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
  border-color: rgba(13, 139, 125, 0.65);
  box-shadow: 0 0 0 2px rgba(13, 139, 125, 0.09);
}

.select-control select {
  min-width: 0;
  width: 100%;
  color: #34413f;
  background: transparent;
  border: 0;
  appearance: none;
  font-size: 11px;
}

.select-control svg {
  color: #8c9997;
  pointer-events: none;
}

.textarea-control {
  width: 100%;
  height: 104px;
  display: block;
  resize: vertical;
  padding: 9px 10px;
  color: #53615e;
  background: #ffffff;
  border: 1px solid #dfe5e4;
  border-radius: 5px;
  font-size: 11px;
  line-height: 1.55;
}

.textarea-control:focus {
  border-color: rgba(13, 139, 125, 0.65);
  box-shadow: 0 0 0 2px rgba(13, 139, 125, 0.09);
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
  color: #08786c;
  background: #e6f5f1;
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

@media (max-width: 1280px) {
  .workbench-grid {
    grid-template-columns: 58px 218px minmax(0, 1fr) 292px;
  }

  .workbench-grid--inspector-collapsed {
    grid-template-columns: 58px 218px minmax(0, 1fr);
  }

  .workbench-header {
    grid-template-columns: minmax(220px, 1fr) auto minmax(300px, 1fr);
  }

  .node-library {
    padding-inline: 10px;
  }

  .debug-dock__summary {
    display: none;
  }
}

@media (max-width: 1024px) {
  .workbench-header {
    grid-template-columns: minmax(200px, 1fr) auto;
  }

  .save-status {
    display: none;
  }

  .workbench-grid {
    grid-template-columns: 54px 190px minmax(0, 1fr) 260px;
  }

  .workbench-grid--inspector-collapsed {
    grid-template-columns: 54px 190px minmax(0, 1fr);
  }

  .workbench-actions .secondary-button span,
  .workbench-actions .primary-button span {
    display: none;
  }

  .workbench-actions .secondary-button,
  .workbench-actions .primary-button {
    width: 34px;
    padding: 0;
  }
}

@media (max-width: 820px) {
  .workbench-grid,
  .workbench-grid--inspector-collapsed {
    grid-template-columns: 52px minmax(0, 1fr);
  }

  .node-library,
  .node-inspector {
    display: none;
  }

  .workbench-header {
    grid-template-columns: minmax(160px, 1fr) auto;
    padding-right: 10px;
  }

  .workbench-title__copy span,
  .workbench-actions .icon-button--bordered,
  .publish-button {
    display: none;
  }

  .inspector-open-button {
    display: none;
  }

  .debug-dock {
    right: 120px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .workbench-grid,
  .workflow-node,
  .toggle,
  .toggle::after {
    transition: none;
  }
}
</style>
