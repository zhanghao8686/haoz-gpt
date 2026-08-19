import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import UsageView from './UsageView.vue'

const fetchMock = vi.fn<typeof fetch>()

/**
 * 创建 JSON Fetch 响应。
 *
 * @param body JSON 响应
 * @return Fetch 响应
 */
function response(body: unknown): Response {
  return {
    ok: true,
    status: 200,
    headers: { get: () => 'application/json' },
    json: async () => body,
  } as unknown as Response
}

describe('使用记录页面', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
  })

  it('展示真实运行汇总、分页明细并切换时间范围', async () => {
    fetchMock.mockImplementation(async input => {
      const path = String(input)
      const page = path.includes('page=2') ? 2 : 1
      return response({
        range: path.includes('range=7D')
          ? '7D'
          : path.includes('range=ALL')
            ? 'ALL'
            : '30D',
        summary: {
          totalRuns: 3,
          succeededRuns: 2,
          failedRuns: 1,
          cancelledRuns: 0,
          averageDurationMs: 860,
        },
        page,
        size: 20,
        total: 21,
        totalPages: 2,
        records: [{
          id: page,
          agentId: 7,
          agentName: '产品助手',
          workflowSource: 'PUBLISHED',
          workflowVersion: 3,
          status: 'SUCCEEDED',
          startedAt: '2026-08-18T08:00:00Z',
          durationMs: 860,
          requestId: 'run-request-1',
        }],
      })
    })
    const wrapper = mount(UsageView)
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/account/usage?range=30D&page=1&size=20',
      expect.any(Object),
    )
    expect(wrapper.text()).toContain('产品助手')
    expect(wrapper.text()).toContain('3')
    expect(wrapper.text()).toContain('run-request-1')
    expect(wrapper.text()).not.toContain('Token')
    expect(wrapper.text()).not.toContain('费用')

    await wrapper.get('[data-testid="usage-range-7D"]').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/account/usage?range=7D&page=1&size=20',
      expect.any(Object),
    )

    await wrapper.get('[data-testid="usage-next-page"]').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/account/usage?range=7D&page=2&size=20',
      expect.any(Object),
    )

    await wrapper.get('[data-testid="usage-range-ALL"]').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/account/usage?range=ALL&page=1&size=20',
      expect.any(Object),
    )
  })
})
