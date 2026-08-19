import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import PortalLayout from './PortalLayout.vue'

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
    headers: {
      get: () => 'application/json',
    },
    json: async () => body,
  } as unknown as Response
}

describe('门户会话布局', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    vi.stubGlobal('confirm', vi.fn(() => true))
  })

  it('展示会话并在确认后删除当前会话', async () => {
    fetchMock.mockResolvedValueOnce(response(200, {
      page: 1,
      size: 20,
      total: 1,
      totalPages: 1,
      items: [{
        id: 19,
        title: '制度咨询',
        agentId: 7,
        agentName: '制度问答助手',
        publicationVersion: 3,
        updatedAt: '2026-08-18T06:10:00Z',
      }],
    }))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/portal',
        component: PortalLayout,
        children: [
          { path: '', component: { template: '<div>门户首页</div>' } },
          { path: 'chats/:conversationId', component: { template: '<div>会话页面</div>' } },
        ],
      }],
    })
    await router.push('/portal/chats/19')
    const wrapper = mount(PortalLayout, {
      global: { plugins: [router] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('制度咨询')
    expect(wrapper.text()).toContain('制度问答助手')

    fetchMock.mockResolvedValueOnce(response(204))
    fetchMock.mockResolvedValueOnce(response(200, {
      page: 1,
      size: 20,
      total: 0,
      totalPages: 0,
      items: [],
    }))
    await wrapper.get('[data-testid="delete-conversation-19"]').trigger('click')
    await flushPromises()

    expect(confirm).toHaveBeenCalledWith('删除对话“制度咨询”？消息将被删除，运行审计记录会保留。')
    expect(router.currentRoute.value.fullPath).toBe('/portal')
    expect(wrapper.text()).not.toContain('制度咨询')
  })
})
