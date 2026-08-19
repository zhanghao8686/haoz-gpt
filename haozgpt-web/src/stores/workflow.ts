import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import type { XYPosition } from '@vue-flow/core'

export type WorkflowNodeKind = 'start' | 'knowledge' | 'llm' | 'condition' | 'http' | 'end'

export interface WorkflowNodeConfig extends Record<string, unknown> {
  model?: string
  modelConfigId?: number
  prompt?: string
  temperature?: number
  stream?: boolean
  showReferences?: boolean
  knowledgeBase?: string
  knowledgeBaseIds?: number[]
  retrievalMode?: 'SEMANTIC' | 'KEYWORD' | 'HYBRID'
  queryOptimization?: boolean
  rerankModelConfigId?: number
  minimumScore?: number
  citationTokenBudget?: number
  topK?: number
  field?: string
  operator?: string
  value?: unknown
  toolId?: number
  outputTemplate?: string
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
  sourceHandle?: string
  targetHandle?: string
  sourcePort?: string
  targetPort?: string
}

export type WorkflowNodeType = 'START' | 'KNOWLEDGE' | 'LLM' | 'CONDITION' | 'HTTP_TOOL' | 'END'

export interface WorkflowDraftNode {
  id: string
  type: WorkflowNodeType
  name: string
  position: XYPosition
  config: WorkflowNodeConfig
}

export interface WorkflowDraftEdge {
  id: string
  sourceNodeId: string
  sourcePort: string
  targetNodeId: string
  targetPort: string
}

export interface WorkflowDraft {
  schemaVersion: 1
  nodes: WorkflowDraftNode[]
  edges: WorkflowDraftEdge[]
}

const nodeTemplates: Record<WorkflowNodeKind, WorkflowNodeData> = {
  start: {
    kind: 'start',
    title: '流程开始',
    subtitle: '接收用户输入',
    config: {
      inputVariables: [],
    },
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
      knowledgeBaseIds: [],
      retrievalMode: 'HYBRID',
      queryOptimization: false,
      citationTokenBudget: 3000,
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
    subtitle: '大模型对话 · 流式输出',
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
    config: {
      field: 'knowledge.status',
      operator: 'EQUALS',
      value: 'SUFFICIENT',
    },
    rows: [{ label: '判断条件', value: '设置规则' }],
  },
  http: {
    kind: 'http',
    title: 'HTTP 工具',
    subtitle: '调用受控外部服务',
    config: {
      toolId: undefined,
    },
    rows: [{ label: '请求结果', value: 'object', tone: 'type' }],
  },
  end: {
    kind: 'end',
    title: '回复用户',
    subtitle: '结束并返回结果',
    config: {
      outputTemplate: '{{llm.output}}',
    },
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

const NODE_TYPE_BY_KIND: Record<WorkflowNodeKind, WorkflowNodeType> = {
  start: 'START',
  knowledge: 'KNOWLEDGE',
  llm: 'LLM',
  condition: 'CONDITION',
  http: 'HTTP_TOOL',
  end: 'END',
}

const NODE_KIND_BY_TYPE: Record<WorkflowNodeType, WorkflowNodeKind> = {
  START: 'start',
  KNOWLEDGE: 'knowledge',
  LLM: 'llm',
  CONDITION: 'condition',
  HTTP_TOOL: 'http',
  END: 'end',
}

export const useWorkflowStore = defineStore('workflow', () => {
  const nodes = ref<WorkflowNode[]>(structuredClone(initialNodes))
  const edges = ref<WorkflowEdge[]>(structuredClone(initialEdges))
  const selectedNodeId = ref('llm-1')
  const selectedEdgeId = ref('')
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
      selectedEdgeId.value = ''
    }
  }

  /**
   * 选择画布中的连线并清除节点选择。
   *
   * @param edgeId 连线 ID
   */
  function selectEdge(edgeId: string): void {
    if (edges.value.some(({ id }) => id === edgeId)) {
      selectedEdgeId.value = edgeId
      selectedNodeId.value = ''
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
    let nodeId: string
    do {
      nodeSequence += 1
      nodeId = `${kind}-${nodeSequence}`
    } while (nodes.value.some(({ id }) => id === nodeId))
    const node = createNode(nodeId, kind, position)
    nodes.value.push(node)
    selectedNodeId.value = node.id
    selectedEdgeId.value = ''
    isDirty.value = true
    return node
  }

  /**
   * 为两个有效节点创建不重复的连线。
   *
   * @param connection 来源与目标节点
   */
  function connectNodes(connection: {
    source: string
    target: string
    sourceHandle?: string | null
    targetHandle?: string | null
  }): void {
    const { source, target } = connection
    const nodeIds = new Set(nodes.value.map(({ id }) => id))
    const alreadyConnected = edges.value.some(
      (edge) => edge.source === source && edge.target === target,
    )

    if (source === target || !nodeIds.has(source) || !nodeIds.has(target) || alreadyConnected) {
      return
    }

    edges.value.push({
      ...createEdge(source, target),
      sourcePort: connection.sourceHandle ?? 'output',
      targetPort: connection.targetHandle ?? 'input',
    })
    isDirty.value = true
  }

  /**
   * 删除普通节点及其全部关联连线。
   *
   * @param nodeId 节点 ID
   * @return 是否完成删除
   */
  function removeNode(nodeId: string): boolean {
    const node = nodes.value.find(({ id }) => id === nodeId)
    if (!node || node.data.kind === 'start' || node.data.kind === 'end') {
      return false
    }

    nodes.value = nodes.value.filter(({ id }) => id !== nodeId)
    edges.value = edges.value.filter(
      ({ source, target }) => source !== nodeId && target !== nodeId,
    )
    if (selectedNodeId.value === nodeId) {
      selectedNodeId.value = ''
    }
    selectedEdgeId.value = ''
    isDirty.value = true
    return true
  }

  /**
   * 删除指定连线。
   *
   * @param edgeId 连线 ID
   * @return 是否完成删除
   */
  function removeEdge(edgeId: string): boolean {
    if (!edges.value.some(({ id }) => id === edgeId)) {
      return false
    }

    edges.value = edges.value.filter(({ id }) => id !== edgeId)
    if (selectedEdgeId.value === edgeId) {
      selectedEdgeId.value = ''
    }
    isDirty.value = true
    return true
  }

  /**
   * 删除当前选中的普通节点或连线。
   *
   * @return 是否完成删除
   */
  function removeSelectedElement(): boolean {
    if (selectedEdgeId.value) {
      return removeEdge(selectedEdgeId.value)
    }
    if (selectedNodeId.value) {
      return removeNode(selectedNodeId.value)
    }
    return false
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

  /**
   * 使用服务端工作流草稿替换当前画布。
   *
   * @param draft 服务端工作流草稿
   */
  function loadDraft(draft: WorkflowDraft): void {
    nodes.value = draft.nodes.map((draftNode) => {
      const kind = NODE_KIND_BY_TYPE[draftNode.type]
      const node = createNode(draftNode.id, kind, draftNode.position)
      node.data = {
        ...node.data,
        title: draftNode.name || node.data.title,
        config: structuredClone(draftNode.config),
      }
      return node
    })
    edges.value = draft.edges.map((draftEdge) => ({
      id: draftEdge.id,
      source: draftEdge.sourceNodeId,
      target: draftEdge.targetNodeId,
      type: 'smoothstep',
      sourcePort: draftEdge.sourcePort,
      targetPort: draftEdge.targetPort,
    }))
    selectedNodeId.value = nodes.value[0]?.id ?? ''
    selectedEdgeId.value = ''
    nodeSequence = nodes.value.length
    isDirty.value = false
  }

  /**
   * 为尚未保存工作流的 Agent 创建最小可用草稿。
   *
   * @param modelConfigId Agent 默认对话模型主键
   */
  function createStarterDraft(modelConfigId: number): void {
    loadDraft({
      schemaVersion: 1,
      nodes: [
        {
          id: 'start',
          type: 'START',
          name: '流程开始',
          position: { x: 90, y: 270 },
          config: { inputVariables: [] },
        },
        {
          id: 'llm',
          type: 'LLM',
          name: '生成回答',
          position: { x: 420, y: 270 },
          config: {
            modelConfigId,
            prompt: '请准确回答用户问题，信息不足时明确说明。',
            temperature: 0.3,
            stream: true,
          },
        },
        {
          id: 'end',
          type: 'END',
          name: '回复用户',
          position: { x: 750, y: 270 },
          config: { outputTemplate: '{{llm.output}}' },
        },
      ],
      edges: [
        {
          id: 'edge-start-llm',
          sourceNodeId: 'start',
          sourcePort: 'output',
          targetNodeId: 'llm',
          targetPort: 'input',
        },
        {
          id: 'edge-llm-end',
          sourceNodeId: 'llm',
          sourcePort: 'output',
          targetNodeId: 'end',
          targetPort: 'input',
        },
      ],
    })
    selectedNodeId.value = 'llm'
    isDirty.value = true
  }

  /**
   * 将当前画布转换为服务端版本化 DAG。
   *
   * @return 服务端工作流草稿
   */
  function toDraft(): WorkflowDraft {
    return {
      schemaVersion: 1,
      nodes: nodes.value.map((node) => ({
        id: node.id,
        type: NODE_TYPE_BY_KIND[node.data.kind],
        name: node.data.title,
        position: { ...node.position },
        config: JSON.parse(JSON.stringify(node.data.config)) as WorkflowNodeConfig,
      })),
      edges: edges.value.map((edge) => ({
        id: edge.id,
        sourceNodeId: edge.source,
        sourcePort: edge.sourcePort ?? edge.sourceHandle ?? 'output',
        targetNodeId: edge.target,
        targetPort: edge.targetPort ?? edge.targetHandle ?? 'input',
      })),
    }
  }

  return {
    nodes,
    edges,
    selectedNodeId,
    selectedEdgeId,
    selectedNode,
    isDirty,
    selectNode,
    selectEdge,
    addNode,
    connectNodes,
    removeNode,
    removeEdge,
    removeSelectedElement,
    updateNodeConfig,
    updateNodePosition,
    markSaved,
    loadDraft,
    createStarterDraft,
    toDraft,
  }
})
