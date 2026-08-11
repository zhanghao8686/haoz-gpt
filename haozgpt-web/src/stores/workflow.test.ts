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

  it('保存草稿后清除修改状态', () => {
    const workflow = useWorkflowStore()
    workflow.addNode('http', { x: 600, y: 480 })

    workflow.markSaved()

    expect(workflow.isDirty).toBe(false)
  })
})
