import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ChannelManagementView from './ChannelManagementView.vue'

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

describe('渠道管理页面', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    vi.stubGlobal('confirm', vi.fn(() => true))
  })

  it('创建渠道、执行自检并停用渠道', async () => {
    let channelEnabled = true
    let createdPayload: Record<string, unknown> | undefined
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      const method = init?.method ?? 'GET'
      if (path.startsWith('/api/admin/v1/channels?')) {
        return response({
          page: 1,
          size: 20,
          total: 1,
          totalPages: 1,
          items: [{
            id: 31,
            channelKey: 'ch_public',
            name: '官网咨询',
            channelType: 'WEB',
            agentId: 7,
            publicationMode: 'CURRENT',
            publicationVersion: 4,
            status: channelEnabled ? 'ENABLED' : 'DISABLED',
            accessPolicy: 'ANONYMOUS',
            welcomeMessage: '你好',
            fallbackMessage: '请稍后再试',
            rateLimitPerMinute: 30,
            dailyQuota: 1000,
            ipAllowlist: [],
            domainAllowlist: [],
            configSchemaVersion: 1,
            config: {},
            secretConfigured: false,
            selfCheckStatus: 'UNTESTED',
            knowledgeBaseIds: [21],
            createdAt: '2026-08-20T08:00:00Z',
            updatedAt: '2026-08-20T08:00:00Z',
          }],
        })
      }
      if (path === '/api/admin/v1/knowledge-bases') {
        return response([{ id: 21, name: '员工制度', status: 'ACTIVE' }])
      }
      if (path === '/api/admin/v1/channels' && method === 'POST') {
        createdPayload = JSON.parse(String(init?.body)) as Record<string, unknown>
        return response({ id: 32, channelKey: 'ch_created', ...createdPayload }, 201)
      }
      if (path === '/api/admin/v1/channels/31/self-check' && method === 'POST') {
        return response({
          channelId: 31,
          status: 'SUCCEEDED',
          checkedAt: '2026-08-20T09:00:00Z',
        })
      }
      if (path === '/api/admin/v1/channels/31' && method === 'PUT') {
        const payload = JSON.parse(String(init?.body)) as { enabled: boolean }
        channelEnabled = payload.enabled
        return response({ id: 31, status: channelEnabled ? 'ENABLED' : 'DISABLED' })
      }
      throw new Error(`未配置测试接口：${method} ${path}`)
    })

    const wrapper = mount(ChannelManagementView, {
      props: { agentId: 7 },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('官网咨询')
    expect(wrapper.text()).toContain('员工制度')

    await wrapper.get('[data-testid="create-channel"]').trigger('click')
    await wrapper.get('input[name="channelName"]').setValue('嵌入咨询')
    await wrapper.get('select[name="channelType"]').setValue('EMBED')
    await wrapper.get('select[name="channelAccessPolicy"]').setValue('ANONYMOUS')
    await wrapper.get('textarea[name="channelDomainAllowlist"]')
      .setValue('help.example.com')
    await wrapper.get('input[name="channelKnowledge-21"]').setValue(true)
    await wrapper.get('[data-testid="channel-form"]').trigger('submit')
    await flushPromises()

    expect(createdPayload).toMatchObject({
      name: '嵌入咨询',
      channelType: 'EMBED',
      agentId: 7,
      publicationMode: 'CURRENT',
      enabled: true,
      accessPolicy: 'ANONYMOUS',
      domainAllowlist: ['help.example.com'],
      knowledgeBaseIds: [21],
    })

    await wrapper.get('[data-testid="self-check-channel-31"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('自检通过')

    await wrapper.get('[data-testid="toggle-channel-31"]').trigger('click')
    await flushPromises()
    expect(channelEnabled).toBe(false)
    expect(wrapper.text()).toContain('已停用')
  })

  it('官方渠道自动使用签名回调访问策略', async () => {
    fetchMock.mockImplementation(async input => {
      const path = String(input)
      if (path.startsWith('/api/admin/v1/channels?')) {
        return response({
          page: 1,
          size: 20,
          total: 0,
          totalPages: 0,
          items: [],
        })
      }
      if (path === '/api/admin/v1/knowledge-bases') {
        return response([])
      }
      throw new Error(`未配置测试接口：GET ${path}`)
    })

    const wrapper = mount(ChannelManagementView, {
      props: { agentId: 7 },
    })
    await flushPromises()

    await wrapper.get('[data-testid="create-channel"]').trigger('click')
    await wrapper.get('select[name="channelType"]').setValue('WE_COM')

    expect(wrapper.get('select[name="channelAccessPolicy"]').element)
      .toMatchObject({
        value: 'SIGNED_CALLBACK',
        disabled: true,
      })
  })
})
