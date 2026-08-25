import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import RunDetailDrawer from './RunDetailDrawer.vue'

const fetchMock = vi.fn<typeof fetch>()

describe('运行详情抽屉', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
  })

  it('按运行主键加载完整步骤输入输出，并允许关闭', async () => {
    fetchMock.mockResolvedValueOnce(new Response(JSON.stringify({
      id: 42,
      agentId: 7,
      agentType: 'CONVERSATION',
      source: 'DRAFT',
      definitionVersion: 4,
      workflowVersion: 4,
      status: 'SUCCEEDED',
      durationMs: 620,
      steps: [{
        sequenceNo: 1,
        nodeId: 'knowledge',
        nodeType: 'KNOWLEDGE',
        status: 'SUCCEEDED',
        durationMs: 180,
        inputSummary: { query: '年假有几天？' },
        outputSummary: { selectedCount: 1 },
      }],
    }), {
      headers: { 'Content-Type': 'application/json' },
    }))

    const wrapper = mount(RunDetailDrawer, {
      props: {
        open: true,
        runId: 42,
        endpoint: '/api/admin/v1/agent-runs/42',
        run: {
          status: 'completed',
          runId: 42,
          steps: [{
            nodeId: 'knowledge',
            nodeType: 'KNOWLEDGE',
            label: '检索知识',
            status: 'succeeded',
          }],
          citations: [],
          knowledgeUsages: [],
        },
      },
    })
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/agent-runs/42',
      expect.any(Object),
    )
    expect(wrapper.text()).toContain('年假有几天？')
    expect(wrapper.text()).toContain('selectedCount')

    await wrapper.get('[aria-label="关闭运行详情"]').trigger('click')
    expect(wrapper.emitted('close')).toHaveLength(1)
  })
})
