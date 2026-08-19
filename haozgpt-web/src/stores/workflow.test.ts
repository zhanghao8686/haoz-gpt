import { beforeEach, describe, expect, it } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useWorkflowStore } from './workflow'

describe('工作流草稿状态', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('新增节点后选中新节点并标记草稿已修改', () => {
    const workflow = useWorkflowStore()
    const initialCount = workflow.nodes.length

    const node = workflow.addNode('condition', { x: 520, y: 420 })

    expect(workflow.nodes).toHaveLength(initialCount + 1)
    expect(workflow.selectedNodeId).toBe(node.id)
    expect(workflow.isDirty).toBe(true)
  })

  it('选择节点不会改变草稿内容', () => {
    const workflow = useWorkflowStore()

    workflow.selectNode('knowledge-1')

    expect(workflow.selectedNodeId).toBe('knowledge-1')
    expect(workflow.isDirty).toBe(false)
  })

  it('连接两个节点后新增连线并标记草稿已修改', () => {
    const workflow = useWorkflowStore()
    const initialCount = workflow.edges.length

    workflow.connectNodes({ source: 'start-1', target: 'end-1' })

    expect(workflow.edges).toHaveLength(initialCount + 1)
    expect(workflow.edges.at(-1)).toMatchObject({
      source: 'start-1',
      target: 'end-1',
    })
    expect(workflow.isDirty).toBe(true)
  })

  it('删除普通节点时同步删除关联连线并标记草稿已修改', () => {
    const workflow = useWorkflowStore()
    workflow.selectNode('knowledge-1')

    workflow.removeNode('knowledge-1')

    expect(workflow.nodes.some(({ id }) => id === 'knowledge-1')).toBe(false)
    expect(workflow.edges.some(
      ({ source, target }) => source === 'knowledge-1' || target === 'knowledge-1',
    )).toBe(false)
    expect(workflow.selectedNodeId).toBe('')
    expect(workflow.isDirty).toBe(true)
  })

  it('流程开始和回复用户节点不可删除', () => {
    const workflow = useWorkflowStore()

    expect(workflow.removeNode('start-1')).toBe(false)
    expect(workflow.removeNode('end-1')).toBe(false)
    expect(workflow.nodes.some(({ id }) => id === 'start-1')).toBe(true)
    expect(workflow.nodes.some(({ id }) => id === 'end-1')).toBe(true)
    expect(workflow.isDirty).toBe(false)
  })

  it('删除连线后清除连线选择并标记草稿已修改', () => {
    const workflow = useWorkflowStore()
    const edgeId = workflow.edges[0]!.id
    workflow.selectEdge(edgeId)

    expect(workflow.removeSelectedElement()).toBe(true)

    expect(workflow.edges.some(({ id }) => id === edgeId)).toBe(false)
    expect(workflow.selectedEdgeId).toBe('')
    expect(workflow.isDirty).toBe(true)
  })

  it('更新节点配置后保留其他配置并标记草稿已修改', () => {
    const workflow = useWorkflowStore()

    workflow.updateNodeConfig('llm-1', {
      model: 'GPT-5',
      temperature: 0.2,
    })

    const node = workflow.nodes.find(({ id }) => id === 'llm-1')
    expect(node?.data.config).toMatchObject({
      model: 'GPT-5',
      temperature: 0.2,
      stream: true,
    })
    expect(workflow.isDirty).toBe(true)
  })

  it('知识检索节点的问题优化默认关闭并可写入草稿', () => {
    const workflow = useWorkflowStore()
    const knowledgeNode = workflow.nodes.find(({ data }) => data.kind === 'knowledge')

    expect(knowledgeNode?.data.config.queryOptimization).toBe(false)

    workflow.updateNodeConfig(knowledgeNode!.id, { queryOptimization: true })

    expect(workflow.toDraft().nodes.find(({ id }) => id === knowledgeNode?.id)?.config)
      .toMatchObject({ queryOptimization: true })
  })

  it('保存草稿后清除修改状态', () => {
    const workflow = useWorkflowStore()
    workflow.addNode('http', { x: 600, y: 480 })

    workflow.markSaved()

    expect(workflow.isDirty).toBe(false)
  })

  it('加载服务端草稿后可原样保存节点位置和标准节点类型', () => {
    const workflow = useWorkflowStore()

    workflow.loadDraft({
      schemaVersion: 1,
      nodes: [
        {
          id: 'start',
          type: 'START',
          name: '开始',
          position: { x: 48, y: 96 },
          config: {},
        },
        {
          id: 'llm',
          type: 'LLM',
          name: '生成回答',
          position: { x: 420, y: 180 },
          config: {
            modelConfigId: 7,
            prompt: '只根据可靠信息回答',
            temperature: 0.2,
            stream: true,
          },
        },
        {
          id: 'end',
          type: 'END',
          name: '结束',
          position: { x: 760, y: 180 },
          config: {},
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

    expect(workflow.nodes.find(({ id }) => id === 'llm')?.position).toEqual({
      x: 420,
      y: 180,
    })
    expect(workflow.isDirty).toBe(false)
    expect(workflow.toDraft()).toEqual({
      schemaVersion: 1,
      nodes: [
        expect.objectContaining({
          id: 'start',
          type: 'START',
          position: { x: 48, y: 96 },
        }),
        expect.objectContaining({
          id: 'llm',
          type: 'LLM',
          position: { x: 420, y: 180 },
          config: expect.objectContaining({ modelConfigId: 7 }),
        }),
        expect.objectContaining({
          id: 'end',
          type: 'END',
          position: { x: 760, y: 180 },
        }),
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
  })
})
