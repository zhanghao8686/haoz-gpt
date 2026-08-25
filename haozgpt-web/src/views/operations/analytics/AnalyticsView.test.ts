import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import AnalyticsView from './AnalyticsView.vue'

const fetchMock = vi.fn<typeof fetch>()

/**
 * 创建 JSON Fetch 响应。
 *
 * @param body JSON 响应
 * @param status HTTP 状态码
 * @return Fetch 响应
 */
function response(body: unknown, status = 200): Response {
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: { get: () => 'application/json' },
    json: async () => body,
  } as unknown as Response
}

describe('问答统计页面', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
  })

  it('展示持久化统计并按业务维度重新筛选', async () => {
    fetchMock.mockResolvedValue(response({
      knowledgeBaseCount: 4,
      documentCount: 38,
      questionCount: 120,
      successfulAnswerCount: 102,
      hitCount: 84,
      noHitCount: 18,
      modelCallCount: 109,
      averageDurationMs: 860,
      feedbackCount: 12,
      failedRunCount: 9,
      cancelledRunCount: 9,
    }))

    const wrapper = mount(AnalyticsView)
    await flushPromises()

    expect(wrapper.text()).toContain('提问量')
    expect(wrapper.text()).toContain('120')
    expect(wrapper.text()).toContain('知识命中')
    expect(wrapper.text()).toContain('84')
    expect(wrapper.text()).toContain('平均耗时')
    expect(wrapper.text()).toContain('860 ms')

    await wrapper.get('input[name="agentId"]').setValue('7')
    await wrapper.get('input[name="channelId"]').setValue('31')
    await wrapper.get('input[name="knowledgeBaseId"]').setValue('21')
    await wrapper.get('[data-testid="analytics-filter"]').trigger('submit')
    await flushPromises()

    const lastPath = String(fetchMock.mock.calls.at(-1)?.[0])
    expect(lastPath).toContain('/api/admin/v1/analytics/overview?')
    expect(lastPath).toContain('agentId=7')
    expect(lastPath).toContain('channelId=31')
    expect(lastPath).toContain('knowledgeBaseId=21')
  })
})
