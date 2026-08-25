import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import CustomerServiceView from './CustomerServiceView.vue'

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

describe('人工客服工作台', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    vi.stubGlobal('confirm', vi.fn(() => true))
  })

  it('接管会话后使用推荐草稿回复、备注并释放机器人', async () => {
    let serviceStatus = 'WAITING_HUMAN'
    let assignedUserId: number | null = null
    let messagePayload: Record<string, unknown> | undefined
    let notePayload: Record<string, unknown> | undefined
    const messages: Array<{
      id: number
      role: string
      content: string
      senderUserId: number | null
      createdAt: string
    }> = [{
      id: 81,
      role: 'USER',
      content: '退款什么时候到账？',
      senderUserId: null,
      createdAt: '2026-08-21T08:00:00Z',
    }]
    const records: Array<Record<string, unknown>> = []

    const conversation = () => ({
      id: 31,
      agentId: 7,
      agentName: '售后助手',
      channelId: 21,
      title: '退款咨询',
      subjectDisplayName: '访客 001',
      serviceStatus,
      assignedUserId,
      updatedAt: '2026-08-21T08:00:00Z',
    })

    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      const method = init?.method ?? 'GET'
      if (path.startsWith('/api/admin/v1/customer-service/conversations?')) {
        return response({ items: [conversation()], total: 1 })
      }
      if (path === '/api/admin/v1/customer-service/conversations/31'
        && method === 'GET') {
        return response({ conversation: conversation(), messages, records })
      }
      if (path.endsWith('/31/claim') && method === 'POST') {
        serviceStatus = 'HUMAN'
        assignedUserId = 1
        return response(conversation())
      }
      if (path.endsWith('/31/recommendations') && method === 'POST') {
        return response({ draft: '退款预计三个工作日到账。' }, 201)
      }
      if (path.endsWith('/31/messages') && method === 'POST') {
        messagePayload = JSON.parse(String(init?.body)) as Record<string, unknown>
        const message = {
          id: 82,
          role: 'HUMAN',
          content: String(messagePayload.content),
          senderUserId: 1,
          createdAt: '2026-08-21T08:01:00Z',
        }
        messages.push(message)
        return response(message, 201)
      }
      if (path.endsWith('/31/notes') && method === 'POST') {
        notePayload = JSON.parse(String(init?.body)) as Record<string, unknown>
        const record = {
          id: 91,
          conversationId: 31,
          actionType: 'NOTE_ADDED',
          operatorUserId: 1,
          fromStatus: null,
          toStatus: null,
          note: notePayload.note,
          metadata: {},
          createdAt: '2026-08-21T08:02:00Z',
        }
        records.push(record)
        return response(record, 201)
      }
      if (path.endsWith('/31/release') && method === 'POST') {
        serviceStatus = 'BOT'
        assignedUserId = null
        return response(conversation())
      }
      throw new Error(`未配置测试接口：${method} ${path}`)
    })

    const wrapper = mount(CustomerServiceView)
    await flushPromises()

    expect(wrapper.text()).toContain('退款咨询')
    expect(wrapper.text()).toContain('等待人工')

    await wrapper.get('[data-testid="claim-conversation-31"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('人工接管')

    await wrapper.get('[data-testid="recommend-conversation-31"]').trigger('click')
    await flushPromises()
    expect((wrapper.get('textarea[name="customerMessage"]').element as HTMLTextAreaElement).value)
      .toBe('退款预计三个工作日到账。')

    await wrapper.get('[data-testid="customer-message-form"]').trigger('submit')
    await flushPromises()
    expect(messagePayload).toEqual({ content: '退款预计三个工作日到账。' })

    await wrapper.get('textarea[name="customerNote"]').setValue('用户希望短信通知')
    await wrapper.get('[data-testid="customer-note-form"]').trigger('submit')
    await flushPromises()
    expect(notePayload).toEqual({ note: '用户希望短信通知' })
    expect(wrapper.text()).toContain('用户希望短信通知')

    await wrapper.get('[data-testid="release-conversation-31"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('机器人服务')
  })

  it('访问客服队列后续分页', async () => {
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      const method = init?.method ?? 'GET'
      if (path.startsWith('/api/admin/v1/customer-service/conversations?')) {
        const secondPage = path.includes('page=2')
        return response({
          items: [{
            id: secondPage ? 32 : 31,
            agentId: 7,
            agentName: '售后助手',
            channelId: 21,
            title: secondPage ? '第二页咨询' : '第一页咨询',
            subjectDisplayName: secondPage ? '访客 002' : '访客 001',
            serviceStatus: 'WAITING_HUMAN',
            assignedUserId: null,
            updatedAt: '2026-08-21T08:00:00Z',
          }],
          total: 51,
        })
      }
      if (
        /^\/api\/admin\/v1\/customer-service\/conversations\/(31|32)$/.test(path)
        && method === 'GET'
      ) {
        const secondPage = path.endsWith('/32')
        return response({
          conversation: {
            id: secondPage ? 32 : 31,
            agentId: 7,
            agentName: '售后助手',
            channelId: 21,
            title: secondPage ? '第二页咨询' : '第一页咨询',
            subjectDisplayName: secondPage ? '访客 002' : '访客 001',
            serviceStatus: 'WAITING_HUMAN',
            assignedUserId: null,
            updatedAt: '2026-08-21T08:00:00Z',
          },
          messages: [],
          records: [],
        })
      }
      throw new Error(`未配置测试接口：${method} ${path}`)
    })

    const wrapper = mount(CustomerServiceView)
    await flushPromises()

    await wrapper.get('[data-testid="customer-service-next"]').trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('第二页咨询')
    expect(fetchMock.mock.calls.some(([input]) =>
      String(input).includes('page=2&size=50'))).toBe(true)
  })
})
