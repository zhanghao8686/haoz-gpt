import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ToolCallAuditPanel from './ToolCallAuditPanel.vue'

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

describe('工具调用审计', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
  })

  it('按状态服务端筛选并展示脱敏审计链路', async () => {
    fetchMock.mockResolvedValue(response({
      total: 1,
      items: [{
        id: 91,
        runId: 61,
        agentId: 7,
        agentName: '制度助手',
        conversationId: 51,
        toolId: 41,
        toolName: '提交请假申请',
        requestId: 'request-91',
        traceId: 'trace-91',
        callStatus: 'SUCCEEDED',
        confirmationStatus: 'APPROVED',
        securityStatus: 'PASSED',
        riskLevel: 'HIGH',
        httpStatus: 200,
        requestSummary: '{"password":"***"}',
        responseSummary: '{"result":"ok"}',
        durationMs: 260,
        createdAt: '2026-08-20T10:00:00Z',
      }],
    }))

    const wrapper = mount(ToolCallAuditPanel)
    await flushPromises()

    expect(wrapper.text()).toContain('提交请假申请')
    expect(wrapper.text()).toContain('request-91')
    expect(wrapper.text()).toContain('trace-91')
    expect(wrapper.text()).toContain('HTTP 200')

    await wrapper.get('select[name="toolCallStatus"]').setValue('BLOCKED')
    await flushPromises()

    expect(fetchMock.mock.calls.some(([path]) =>
      String(path).includes('callStatus=BLOCKED'))).toBe(true)
  })
})
