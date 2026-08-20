import { flushPromises, mount } from '@vue/test-utils'
import { ref } from 'vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { agentContextKey, type AgentDraft } from './agentContext'
import AgentPublishView from './AgentPublishView.vue'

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

describe('Agent 发布页', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    vi.stubGlobal('confirm', vi.fn(() => true))
  })

  it('展示当前线上版本并可明确下线', async () => {
    fetchMock.mockResolvedValueOnce(response(200, {
      id: 31,
      agentId: 7,
      name: '客服助手',
      versionNo: 2,
      draftWorkflowVersion: 4,
      status: 'PUBLISHED',
      publishedAt: '2026-08-18T06:00:00Z',
    }))
    fetchMock.mockResolvedValueOnce(response(200, []))
    const agent = ref<AgentDraft>({
      id: 7,
      name: '客服助手',
      status: 'DRAFT',
      agentType: 'WORKFLOW',
      modelConfigId: 11,
      systemPrompt: '可靠回答',
      draftVersion: 4,
      knowledgeBaseIds: [],
    })
    const wrapper = mount(AgentPublishView, {
      global: {
        provide: {
          [agentContextKey as symbol]: {
            agent,
            refreshAgent: vi.fn(),
          },
        },
      },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('线上版本 v2')
    expect(wrapper.text()).toContain('来源草稿 v4')

    fetchMock.mockResolvedValueOnce(response(204))
    await wrapper.get('[data-testid="offline-agent"]').trigger('click')
    await flushPromises()

    expect(confirm).toHaveBeenCalledWith(
      '下线 Agent“客服助手”？门户、公开聊天和开放 API 将停止使用当前版本。',
    )
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/agents/7/offline',
      expect.objectContaining({ method: 'POST' }),
    )
    expect(wrapper.text()).toContain('当前没有线上版本')
  })

  it('没有线上版本时可以发布当前草稿', async () => {
    fetchMock.mockResolvedValueOnce(response(404, {
      detail: '尚未发布',
    }))
    const agent = ref<AgentDraft>({
      id: 7,
      name: '客服助手',
      status: 'DRAFT',
      agentType: 'WORKFLOW',
      modelConfigId: 11,
      systemPrompt: '可靠回答',
      draftVersion: 4,
      knowledgeBaseIds: [],
    })
    const wrapper = mount(AgentPublishView, {
      global: {
        provide: {
          [agentContextKey as symbol]: {
            agent,
            refreshAgent: vi.fn(),
          },
        },
      },
    })
    await flushPromises()

    fetchMock.mockResolvedValueOnce(response(201, {
      id: 32,
      agentId: 7,
      name: '客服助手',
      versionNo: 1,
      draftWorkflowVersion: 4,
      status: 'PUBLISHED',
      publishedAt: '2026-08-18T07:00:00Z',
    }))
    fetchMock.mockResolvedValueOnce(response(200, []))
    await wrapper.get('.publication-status__actions .primary').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/agents/7/publications',
      expect.objectContaining({ method: 'POST' }),
    )
    expect(wrapper.text()).toContain('线上版本 v1')
    expect(wrapper.text()).toContain('/chat/7')
  })

  it('创建 Token 只展示本次明文并可明确撤销', async () => {
    fetchMock.mockResolvedValueOnce(response(200, {
      id: 31,
      agentId: 7,
      name: '客服助手',
      versionNo: 2,
      draftWorkflowVersion: 4,
      status: 'PUBLISHED',
      publishedAt: '2026-08-18T06:00:00Z',
    }))
    fetchMock.mockResolvedValueOnce(response(200, []))
    const agent = ref<AgentDraft>({
      id: 7,
      name: '客服助手',
      status: 'DRAFT',
      agentType: 'WORKFLOW',
      modelConfigId: 11,
      systemPrompt: '可靠回答',
      draftVersion: 4,
      knowledgeBaseIds: [],
    })
    const wrapper = mount(AgentPublishView, {
      global: {
        provide: {
          [agentContextKey as symbol]: {
            agent,
            refreshAgent: vi.fn(),
          },
        },
      },
    })
    await flushPromises()

    fetchMock.mockResolvedValueOnce(response(201, {
      id: 81,
      agentId: 7,
      name: '门户调用',
      prefix: 'haoz_abc',
      status: 'ACTIVE',
      createdAt: '2026-08-18T08:00:00Z',
      token: 'haoz_secret_once',
    }))
    await wrapper.get('input[name="apiTokenName"]').setValue('门户调用')
    await wrapper.get('[data-testid="api-token-form"]').trigger('submit')
    await flushPromises()

    expect(wrapper.text()).toContain('haoz_secret_once')
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/agents/7/api-tokens',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({ name: '门户调用' }),
      }),
    )

    fetchMock.mockResolvedValueOnce(response(204))
    await wrapper.get('button[aria-label="撤销 门户调用"]').trigger('click')
    await flushPromises()

    expect(confirm).toHaveBeenCalledWith('撤销 API Token“门户调用”？撤销后无法恢复。')
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/agents/7/api-tokens/81',
      expect.objectContaining({ method: 'DELETE' }),
    )
    expect(wrapper.text()).not.toContain('haoz_secret_once')
    expect(wrapper.text()).toContain('还没有开放 API Token')
  })

  it('Token 撤销进行中时忽略重复提交', async () => {
    fetchMock.mockResolvedValueOnce(response(200, {
      id: 31,
      agentId: 7,
      name: '客服助手',
      versionNo: 2,
      draftWorkflowVersion: 4,
      status: 'PUBLISHED',
      publishedAt: '2026-08-18T06:00:00Z',
    }))
    fetchMock.mockResolvedValueOnce(response(200, [{
      id: 81,
      agentId: 7,
      name: '门户调用',
      prefix: 'haoz_abc',
      status: 'ACTIVE',
      createdAt: '2026-08-18T08:00:00Z',
    }]))
    const agent = ref<AgentDraft>({
      id: 7,
      name: '客服助手',
      status: 'DRAFT',
      agentType: 'WORKFLOW',
      modelConfigId: 11,
      systemPrompt: '可靠回答',
      draftVersion: 4,
      knowledgeBaseIds: [],
    })
    let resolveRevoke: ((response: Response) => void) | undefined
    const wrapper = mount(AgentPublishView, {
      global: {
        provide: {
          [agentContextKey as symbol]: {
            agent,
            refreshAgent: vi.fn(),
          },
        },
      },
    })
    await flushPromises()
    fetchMock.mockImplementationOnce(() => new Promise<Response>((resolve) => {
      resolveRevoke = resolve
    }))

    const revokeButton = wrapper.get('button[aria-label="撤销 门户调用"]')
    await revokeButton.trigger('click')
    await revokeButton.trigger('click')

    const revokeRequests = fetchMock.mock.calls.filter(([path]) =>
      path === '/api/admin/v1/agents/7/api-tokens/81')
    expect(revokeRequests).toHaveLength(1)
    expect(revokeButton.attributes('disabled')).toBeDefined()
    expect(confirm).toHaveBeenCalledTimes(1)

    resolveRevoke?.(response(204))
    await flushPromises()
  })
})
