import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import PortalHomeView from './PortalHomeView.vue'

const fetchMock = vi.fn<typeof fetch>()

/**
 * 创建 JSON Fetch 响应。
 *
 * @param status HTTP 状态码
 * @param body JSON 响应
 * @return Fetch 响应
 */
function response(status: number, body: unknown): Response {
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: {
      get: () => 'application/json',
    },
    json: async () => body,
  } as unknown as Response
}

describe('门户首页', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
  })

  it('选择已发布 Agent 后创建固定版本会话并跳转', async () => {
    fetchMock.mockResolvedValueOnce(response(200, [{
      id: 31,
      agentId: 7,
      name: '制度问答助手',
      description: '回答公司制度问题',
      versionNo: 3,
      status: 'PUBLISHED',
      publishedAt: '2026-08-18T06:00:00Z',
    }]))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/portal', component: PortalHomeView },
        { path: '/portal/chats/:conversationId', component: { template: '<div />' } },
      ],
    })
    await router.push('/portal')
    const wrapper = mount(PortalHomeView, {
      global: { plugins: [router] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('制度问答助手')
    expect(wrapper.text()).toContain('发布版本 v3')

    fetchMock.mockResolvedValueOnce(response(201, {
      id: 19,
      title: '新对话',
      agentId: 7,
      agentName: '制度问答助手',
      publicationVersion: 3,
    }))
    await wrapper.get('[data-testid="create-conversation-7"]').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      '/api/admin/v1/portal/conversations',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({ agentId: 7 }),
      }),
    )
    expect(router.currentRoute.value.fullPath).toBe('/portal/chats/19')
  })

  it('没有已发布 Agent 时引导到工作台', async () => {
    fetchMock.mockResolvedValueOnce(response(200, []))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/portal', component: PortalHomeView },
        { path: '/workbench', component: { template: '<div />' } },
      ],
    })
    await router.push('/portal')
    const wrapper = mount(PortalHomeView, {
      global: { plugins: [router] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('还没有已发布的 Agent')
    expect(wrapper.get('a').attributes('href')).toBe('/workbench')
  })
})
