import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { defineComponent } from 'vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import {
  useWorkflowStore,
  type WorkflowNodeData,
} from '../../../stores/workflow'
import WorkflowNode from './WorkflowNode.vue'
import type { NodeProps } from '@vue-flow/core'

vi.mock('@vue-flow/core', () => ({
  Handle: defineComponent({
    name: 'Handle',
    template: '<span />',
  }),
  Position: {
    Left: 'left',
    Right: 'right',
  },
}))

describe('工作流节点', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('普通节点显示删除按钮并可从草稿中删除', async () => {
    const workflow = useWorkflowStore()
    const node = workflow.nodes.find(({ id }) => id === 'llm-1')!
    const wrapper = mount(WorkflowNode, {
      props: {
        id: node.id,
        type: node.type,
        selected: true,
        connectable: true,
        position: node.position,
        dimensions: { width: 210, height: 120 },
        dragging: false,
        resizing: false,
        zIndex: 1,
        data: node.data,
        events: {} as NodeProps<WorkflowNodeData>['events'],
      },
    })

    await wrapper.get('[data-testid="delete-workflow-node"]').trigger('click')

    expect(workflow.nodes.some(({ id }) => id === node.id)).toBe(false)
  })

  it('流程开始节点不显示删除按钮', () => {
    const workflow = useWorkflowStore()
    const node = workflow.nodes.find(({ id }) => id === 'start-1')!
    const wrapper = mount(WorkflowNode, {
      props: {
        id: node.id,
        type: node.type,
        selected: true,
        connectable: true,
        position: node.position,
        dimensions: { width: 210, height: 120 },
        dragging: false,
        resizing: false,
        zIndex: 1,
        data: node.data,
        events: {} as NodeProps<WorkflowNodeData>['events'],
      },
    })

    expect(wrapper.find('[data-testid="delete-workflow-node"]').exists()).toBe(false)
  })
})
