import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import OpenPlatformView from './OpenPlatformView.vue'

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

describe('开放平台页面', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
  })

  it('Key 明文只展示一次，并可查询 Webhook、日志和接入文档', async () => {
    let createdPayload: Record<string, unknown> | undefined
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      const method = init?.method ?? 'GET'
      if (path.startsWith('/api/admin/v1/open-platform/api-keys?')) {
        return response({
          page: 1,
          size: 20,
          total: 1,
          totalPages: 1,
          items: [{
            id: 41,
            name: '生产接入',
            prefix: 'hz_live_12ab',
            scopes: ['AGENT_CHAT'],
            agentIds: [7],
            knowledgeBaseIds: [],
            rateLimitPerMinute: 60,
            dailyQuota: 1000,
            ipAllowlist: [],
            status: 'ACTIVE',
            legacy: false,
            createdAt: '2026-08-20T08:00:00Z',
          }],
        })
      }
      if (path === '/api/admin/v1/open-platform/api-keys' && method === 'POST') {
        createdPayload = JSON.parse(String(init?.body)) as Record<string, unknown>
        return response({
          id: 42,
          prefix: 'hz_live_34cd',
          createdAt: '2026-08-20T09:00:00Z',
          apiKey: 'hz_live_once_only_secret',
          ...createdPayload,
        }, 201)
      }
      if (path.startsWith('/api/admin/v1/open-platform/webhooks/deliveries?')) {
        return response({
          page: 1,
          size: 20,
          total: 1,
          totalPages: 1,
          items: [{
            id: 71,
            subscriptionId: 61,
            eventId: 'event-71',
            eventType: 'agent.run.completed',
            status: 'FAILED',
            attemptCount: 3,
            availableAt: '2026-08-20T10:00:00Z',
            httpStatus: 503,
            errorSummary: '目标服务暂不可用',
            createdAt: '2026-08-20T09:30:00Z',
            updatedAt: '2026-08-20T09:31:00Z',
          }],
        })
      }
      if (path.startsWith('/api/admin/v1/open-platform/webhooks?')) {
        return response({
          page: 1,
          size: 20,
          total: 1,
          totalPages: 1,
          items: [{
            id: 61,
            apiKeyId: 41,
            name: '运行完成通知',
            callbackUrl: 'https://hooks.example.com/haozgpt',
            eventTypes: ['agent.run.completed'],
            allowedHosts: ['hooks.example.com'],
            status: 'ENABLED',
            createdAt: '2026-08-20T09:00:00Z',
            updatedAt: '2026-08-20T09:00:00Z',
          }],
        })
      }
      if (path.startsWith('/api/admin/v1/open-platform/access-logs?')) {
        return response({
          page: 1,
          size: 20,
          total: 1,
          totalPages: 1,
          items: [{
            id: 81,
            accessType: 'OPEN_API',
            apiKeyId: 41,
            requestId: 'request-open-81',
            traceId: 'trace-open-81',
            httpMethod: 'POST',
            pathTemplate: '/api/open/v1/agents/{agentId}/runs',
            responseStatus: 403,
            riskLevel: 'HIGH',
            durationMs: 18,
            errorType: 'open-api-scope-denied',
            errorSummary: '当前 Key 缺少所需 Scope',
            createdAt: '2026-08-20T09:10:00Z',
          }],
        })
      }
      throw new Error(`未配置测试接口：${method} ${path}`)
    })

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/account/open-platform',
        component: OpenPlatformView,
      }],
    })
    await router.push('/account/open-platform')
    await router.isReady()

    const wrapper = mount(OpenPlatformView, {
      global: { plugins: [router] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('生产接入')
    expect(wrapper.text()).toContain('hz_live_12ab')
    expect(wrapper.text()).not.toContain('hz_live_once_only_secret')

    await wrapper.get('[data-testid="create-api-key"]').trigger('click')
    await wrapper.get('input[name="apiKeyName"]').setValue('数据团队')
    await wrapper.get('input[name="apiKeyScope-AGENT_CHAT"]').setValue(true)
    await wrapper.get('input[name="apiKeyAgentIds"]').setValue('7')
    await wrapper.get('[data-testid="api-key-form"]').trigger('submit')
    await flushPromises()

    expect(createdPayload).toMatchObject({
      name: '数据团队',
      scopes: ['AGENT_CHAT'],
      agentIds: [7],
      knowledgeBaseIds: [],
      status: 'ACTIVE',
    })
    expect(wrapper.text()).toContain('hz_live_once_only_secret')

    await wrapper.get('[data-testid="close-secret"]').trigger('click')
    expect(wrapper.text()).not.toContain('hz_live_once_only_secret')

    await wrapper.get('[data-testid="open-platform-tab-webhooks"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('运行完成通知')
    expect(wrapper.text()).toContain('已尝试 3 次')
    expect(wrapper.text()).toContain('HTTP 503')

    await wrapper.get('[data-testid="open-platform-tab-logs"]').trigger('click')
    await flushPromises()
    expect(wrapper.findAll('.open-platform__tabs a.active')).toHaveLength(1)
    expect(wrapper.text()).toContain('request-open-81')
    expect(wrapper.text()).toContain('trace-open-81')
    expect(wrapper.text()).toContain('当前 Key 缺少所需 Scope')

    await wrapper.get('input[name="accessLogRequestId"]').setValue('request-open-81')
    await wrapper.get('[data-testid="access-log-filter"]').trigger('submit')
    await flushPromises()
    expect(fetchMock.mock.calls.some(([input]) =>
      String(input).includes('requestId=request-open-81'))).toBe(true)

    await wrapper.get('[data-testid="open-platform-tab-docs"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('开放 API')
    expect(wrapper.text()).toContain('Webhook')
    expect(wrapper.html()).not.toContain('<script>alert')
  })

  it('访问 Webhook 订阅和投递后续分页并重试失败投递', async () => {
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      const method = init?.method ?? 'GET'
      if (path.includes('/webhooks/deliveries?page=1')) {
        return response({
          page: 1,
          size: 20,
          total: 21,
          totalPages: 2,
          items: [{
            id: 71,
            subscriptionId: 61,
            eventId: 'event-first',
            eventType: 'agent.run.completed',
            status: 'SUCCEEDED',
            attemptCount: 1,
            availableAt: '2026-08-20T10:00:00Z',
            createdAt: '2026-08-20T09:30:00Z',
          }],
        })
      }
      if (path.includes('/webhooks/deliveries?page=2')) {
        return response({
          page: 2,
          size: 20,
          total: 21,
          totalPages: 2,
          items: [{
            id: 72,
            subscriptionId: 62,
            eventId: 'event-second',
            eventType: 'agent.run.failed',
            status: 'FAILED',
            attemptCount: 3,
            availableAt: '2026-08-20T10:00:00Z',
            httpStatus: 503,
            errorSummary: '目标服务暂不可用',
            createdAt: '2026-08-20T09:30:00Z',
          }],
        })
      }
      if (path.includes('/webhooks?page=1')) {
        return response({
          page: 1,
          size: 20,
          total: 21,
          totalPages: 2,
          items: [{
            id: 61,
            apiKeyId: 41,
            name: '第一页订阅',
            callbackUrl: 'https://hooks.example.com/first',
            eventTypes: ['agent.run.completed'],
            allowedHosts: ['hooks.example.com'],
            status: 'ENABLED',
            createdAt: '2026-08-20T09:00:00Z',
          }],
        })
      }
      if (path.includes('/webhooks?page=2')) {
        return response({
          page: 2,
          size: 20,
          total: 21,
          totalPages: 2,
          items: [{
            id: 62,
            apiKeyId: 41,
            name: '第二页订阅',
            callbackUrl: 'https://hooks.example.com/second',
            eventTypes: ['agent.run.failed'],
            allowedHosts: ['hooks.example.com'],
            status: 'ENABLED',
            createdAt: '2026-08-20T09:00:00Z',
          }],
        })
      }
      if (
        path === '/api/admin/v1/open-platform/webhooks/deliveries/72/retry'
        && method === 'POST'
      ) {
        return response({ id: 72, status: 'PENDING' })
      }
      throw new Error(`未配置测试接口：${method} ${path}`)
    })

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/account/open-platform',
        component: OpenPlatformView,
      }],
    })
    await router.push('/account/open-platform?tab=webhooks')
    await router.isReady()

    const wrapper = mount(OpenPlatformView, {
      global: { plugins: [router] },
    })
    await flushPromises()

    await wrapper.get('[data-testid="webhook-subscriptions-next"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('第二页订阅')

    await wrapper.get('[data-testid="webhook-deliveries-next"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('event-second')

    await wrapper.get('button[aria-label="重试投递 72"]').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/open-platform/webhooks/deliveries/72/retry',
      expect.objectContaining({ method: 'POST' }),
    )
  })
})
