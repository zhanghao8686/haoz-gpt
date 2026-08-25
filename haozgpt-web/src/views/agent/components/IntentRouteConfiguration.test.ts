import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import IntentRouteConfiguration from './IntentRouteConfiguration.vue'

const fetchMock = vi.fn<typeof fetch>()

/**
 * 创建 JSON Fetch 响应。
 *
 * @param status HTTP 状态码
 * @param body JSON 响应
 * @return Fetch 响应
 */
function response(status: number, body?: unknown): Response {
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: { get: () => 'application/json' },
    json: async () => body,
  } as unknown as Response
}

describe('意图路由配置', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    vi.stubGlobal('confirm', vi.fn(() => true))
  })

  it('创建规则路由并提交受限识别配置', async () => {
    fetchMock.mockResolvedValueOnce(response(200, []))
    const wrapper = mount(IntentRouteConfiguration, {
      props: { agentId: 7 },
    })
    await flushPromises()

    fetchMock.mockResolvedValueOnce(response(201, {
      id: 81,
      agentId: 7,
      intentCode: 'salary_question',
      name: '薪资咨询',
      recognitionMode: 'RULE',
      recognitionConfig: {
        schemaVersion: 1,
        keywords: ['工资', '发薪'],
        matchMode: 'ANY',
      },
      targetType: 'KNOWLEDGE_QA',
      targetConfig: {},
      priority: 10,
      enabled: true,
      defaultRoute: false,
    }))
    await wrapper.get('input[name="intentCode"]').setValue('salary_question')
    await wrapper.get('input[name="intentName"]').setValue('薪资咨询')
    await wrapper.get('input[name="intentKeywords"]').setValue('工资, 发薪')
    await wrapper.get('input[name="intentPriority"]').setValue('10')
    await wrapper.get('[data-testid="save-intent-route"]').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/agents/7/intent-routes',
      expect.objectContaining({
        method: 'POST',
        body: expect.stringContaining('"keywords":["工资","发薪"]'),
      }),
    )
    expect(wrapper.text()).toContain('薪资咨询')
  })
})
