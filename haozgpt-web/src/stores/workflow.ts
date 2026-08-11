import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import type { XYPosition } from '@vue-flow/core'

export type WorkflowNodeKind = 'start' | 'knowledge' | 'llm' | 'condition' | 'http' | 'end'

export interface WorkflowNodeConfig extends Record<string, unknown> {
  model?: string
  prompt?: string
  temperature?: number
  stream?: boolean
  showReferences?: boolean
  knowledgeBase?: string
  topK?: number
}

export interface WorkflowNodeRow {
  label: string
  value: string
  tone?: 'default' | 'variable' | 'type'
}

export interface WorkflowNodeData extends Record<string, unknown> {
  kind: WorkflowNodeKind
  title: string
  subtitle: string
  config: WorkflowNodeConfig
  rows: WorkflowNodeRow[]
}

export interface WorkflowNode {
  id: string
  type: 'workflow'
  position: XYPosition
  data: WorkflowNodeData
}

export interface WorkflowEdge {
  id: string
  source: string
  target: string
  type: 'smoothstep'
}

const nodeTemplates: Record<WorkflowNodeKind, WorkflowNodeData> = {
  start: {
    kind: 'start',
    title: '流程开始',
    subtitle: '接收用户输入',
    config: {},
    rows: [
      { label: '用户问题', value: 'string', tone: 'type' },
      { label: '会话 ID', value: 'string', tone: 'type' },
    ],
  },
  knowledge: {
    kind: 'knowledge',
    title: '产品知识检索',
    subtitle: '混合检索 · Top 6',
    config: {
      knowledgeBase: 'HaozGPT 产品文档',
      topK: 6,
    },
    rows: [
      { label: '知识库', value: 'HaozGPT 产品文档' },
      { label: '最低相关度', value: '0.72' },
      { label: '结果引用', value: 'array', tone: 'type' },
    ],
  },
  llm: {
    kind: 'llm',
    title: '生成专业回答',
    subtitle: 'Qwen3-32B · 流式输出',
    config: {
      model: 'Qwen3-32B',
      prompt: '你是 HaozGPT 产品专家。仅根据知识库上下文回答，信息不足时明确说明，并给出下一步建议。',
      temperature: 0.3,
      stream: true,
      showReferences: true,
    },
    rows: [
      { label: '问题', value: '开始.用户问题', tone: 'variable' },
      { label: '知识上下文', value: '检索.结果', tone: 'variable' },
      { label: '回答内容', value: 'string', tone: 'type' },
    ],
  },
  condition: {
    kind: 'condition',
    title: '条件分支',
    subtitle: '按规则选择路径',
    config: {},
    rows: [{ label: '判断条件', value: '设置规则' }],
  },
  http: {
    kind: 'http',
    title: 'HTTP 工具',
    subtitle: '调用受控外部服务',
    config: {},
    rows: [{ label: '请求结果', value: 'object', tone: 'type' }],
  },
  end: {
    kind: 'end',
    title: '回复用户',
    subtitle: '结束并返回结果',
    config: {},
    rows: [{ label: '回复内容', value: '生成.回答', tone: 'variable' }],
  },
}

const initialNodes: WorkflowNode[] = [
  createNode('start-1', 'start', { x: 90, y: 270 }),
  createNode('knowledge-1', 'knowledge', { x: 390, y: 135 }),
  createNode('llm-1', 'llm', { x: 720, y: 275 }),
  createNode('end-1', 'end', { x: 410, y: 520 }),
]

const initialEdges: WorkflowEdge[] = [
  createEdge('start-1', 'knowledge-1'),
  createEdge('knowledge-1', 'llm-1'),
  createEdge('llm-1', 'end-1'),
]

/**
 * 根据节点模板创建独立的画布节点。
 *
 * @param id 节点 ID
 * @param kind 节点类型
 * @param position 画布位置
 * @return 新节点
 */
function createNode(id: string, kind: WorkflowNodeKind, position: XYPosition): WorkflowNode {
  return {
    id,
    type: 'workflow',
    position,
    data: structuredClone(nodeTemplates[kind]),
  }
}

/**
 * 创建工作流连线。
 *
 * @param source 来源节点 ID
 * @param target 目标节点 ID
 * @return 新连线
 */
function createEdge(source: string, target: string): WorkflowEdge {
  return {
    id: `edge-${source}-${target}`,
    source,
    target,
    type: 'smoothstep',
  }
}

export const useWorkflowStore = defineStore('workflow', () => {
  const nodes = ref<WorkflowNode[]>(structuredClone(initialNodes))
  const edges = ref<WorkflowEdge[]>(structuredClone(initialEdges))
  const selectedNodeId = ref('llm-1')
  const isDirty = ref(false)
  let nodeSequence = nodes.value.length

  const selectedNode = computed(() =>
    nodes.value.find(({ id }) => id === selectedNodeId.value),
  )

  /**
   * 选择画布中的节点。
   *
   * @param nodeId 节点 ID
   */
  function selectNode(nodeId: string): void {
    if (nodes.value.some(({ id }) => id === nodeId)) {
      selectedNodeId.value = nodeId
    }
  }

  /**
   * 新增节点并将其设为当前选中项。
   *
   * @param kind 节点类型
   * @param position 画布位置
   * @return 新增节点
   */
  function addNode(kind: WorkflowNodeKind, position: XYPosition): WorkflowNode {
    nodeSequence += 1
    const node = createNode(`${kind}-${nodeSequence}`, kind, position)
    nodes.value.push(node)
    selectedNodeId.value = node.id
    isDirty.value = true
    return node
  }

  /**
   * 为两个有效节点创建不重复的连线。
   *
   * @param connection 来源与目标节点
   */
  function connectNodes(connection: { source: string; target: string }): void {
    const { source, target } = connection
    const nodeIds = new Set(nodes.value.map(({ id }) => id))
    const alreadyConnected = edges.value.some(
      (edge) => edge.source === source && edge.target === target,
    )

    if (source === target || !nodeIds.has(source) || !nodeIds.has(target) || alreadyConnected) {
      return
    }

    edges.value.push(createEdge(source, target))
    isDirty.value = true
  }

  /**
   * 合并节点配置并保留未修改字段。
   *
   * @param nodeId 节点 ID
   * @param config 本次修改的配置
   */
  function updateNodeConfig(nodeId: string, config: Partial<WorkflowNodeConfig>): void {
    const node = nodes.value.find(({ id }) => id === nodeId)
    if (!node) {
      return
    }

    node.data = {
      ...node.data,
      config: {
        ...node.data.config,
        ...config,
      },
    }
    isDirty.value = true
  }

  /**
   * 更新节点在画布中的位置。
   *
   * @param nodeId 节点 ID
   * @param position 新位置
   */
  function updateNodePosition(nodeId: string, position: XYPosition): void {
    const node = nodes.value.find(({ id }) => id === nodeId)
    if (!node || (node.position.x === position.x && node.position.y === position.y)) {
      return
    }

    node.position = position
    isDirty.value = true
  }

  /**
   * 将当前草稿标记为已保存。
   */
  function markSaved(): void {
    isDirty.value = false
  }

  return {
    nodes,
    edges,
    selectedNodeId,
    selectedNode,
    isDirty,
    selectNode,
    addNode,
    connectNodes,
    updateNodeConfig,
    updateNodePosition,
    markSaved,
  }
})
