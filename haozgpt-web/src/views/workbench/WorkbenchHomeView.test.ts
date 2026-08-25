import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import WorkbenchHomeView from './WorkbenchHomeView.vue'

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

describe('工作台 Agent 列表', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    vi.stubGlobal('confirm', vi.fn(() => true))
  })

  it('展示草稿与发布状态，在线 Agent 必须先下线才能归档', async () => {
    fetchMock.mockResolvedValueOnce(response(200, {
      page: 1,
      size: 20,
      total: 2,
      totalPages: 1,
      items: [
        {
          id: 7,
          name: '客服助手',
          description: '回答产品问题',
          status: 'DRAFT',
          enabled: true,
          agentType: 'CONVERSATION',
          draftVersion: 4,
          updatedAt: '2026-08-18T06:30:00Z',
        },
        {
          id: 8,
          name: '运营助手',
          status: 'DRAFT',
          enabled: false,
          agentType: 'WORKFLOW',
          draftVersion: 1,
        },
      ],
    }))
    fetchMock.mockResolvedValueOnce(response(200, {
      id: 31,
      agentId: 7,
      versionNo: 2,
      status: 'PUBLISHED',
      publishedAt: '2026-08-18T06:00:00Z',
    }))
    fetchMock.mockResolvedValueOnce(response(404, {
      title: 'Agent 尚未发布',
      status: 404,
    }))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/workbench', component: WorkbenchHomeView },
        { path: '/workbench/agents/new', component: { template: '<div />' } },
        { path: '/workbench/agents/:agentId/settings', component: { template: '<div />' } },
        { path: '/workbench/agents/:agentId/conversation', component: { template: '<div />' } },
      ],
    })
    await router.push('/workbench')
    const wrapper = mount(WorkbenchHomeView, {
      global: { plugins: [router] },
    })
    await flushPromises()
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledTimes(3)
    expect(wrapper.text()).toContain('客服助手')
    expect(wrapper.text()).toContain('线上 v2')
    expect(wrapper.text()).toContain('草稿 v4')
    expect(wrapper.text()).toContain('更新于')
    expect(wrapper.text()).toContain('对话 Agent')
    expect(wrapper.text()).toContain('工作流 Agent')
    expect(wrapper.text()).toContain('已停用')
    expect(wrapper.get('[aria-label="配置 Agent 客服助手"]').attributes('href'))
      .toBe('/workbench/agents/7/conversation')
    expect(wrapper.get('[aria-label="配置 Agent 运营助手"]').attributes('href'))
      .toBe('/workbench/agents/8/settings')
    expect(wrapper.get('[data-testid="archive-agent-7"]').attributes('disabled')).toBeDefined()
    expect(wrapper.get('[data-testid="archive-agent-8"]').attributes('disabled')).toBeUndefined()

  })

  it('确认后归档未发布 Agent 并从默认列表移除', async () => {
    fetchMock.mockResolvedValueOnce(response(200, {
      page: 1,
      size: 20,
      total: 1,
      totalPages: 1,
      items: [{
        id: 8,
        name: '运营助手',
        status: 'DRAFT',
        enabled: true,
        agentType: 'WORKFLOW',
        draftVersion: 1,
      }],
    }))
    fetchMock.mockResolvedValueOnce(response(404, {
      title: 'Agent 尚未发布',
      status: 404,
    }))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/workbench', component: WorkbenchHomeView }],
    })
    await router.push('/workbench')
    const wrapper = mount(WorkbenchHomeView, {
      global: { plugins: [router] },
    })
    await flushPromises()
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledTimes(2)
    fetchMock.mockResolvedValueOnce(response(204))
    fetchMock.mockResolvedValueOnce(response(200, {
      page: 1,
      size: 20,
      total: 0,
      totalPages: 0,
      items: [],
    }))
    await wrapper.get('[data-testid="archive-agent-8"]').trigger('click')
    await flushPromises()

    expect(confirm).toHaveBeenCalledWith(
      '归档 Agent“运营助手”？草稿将从默认列表隐藏，运行和发布历史会保留。',
    )
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/agents/8',
      expect.objectContaining({ method: 'DELETE' }),
    )
    expect(wrapper.text()).not.toContain('运营助手')
  })

  it('使用服务端筛选、分页并可停用 Agent', async () => {
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      if (path.includes('/api/admin/v1/agents?')) {
        const url = new URL(path, 'http://localhost')
        const page = Number(url.searchParams.get('page') ?? 1)
        return response(200, {
          page,
          size: 20,
          total: 21,
          totalPages: 2,
          items: [{
            id: page === 1 ? 7 : 9,
            name: page === 1 ? '客服助手' : '第二页助手',
            status: 'DRAFT',
            enabled: true,
            agentType: 'CONVERSATION',
            draftVersion: 1,
          }],
        })
      }
      if (path.endsWith('/publication')) {
        return response(404, { status: 404, title: '未发布' })
      }
      if (path.endsWith('/enabled') && init?.method === 'PUT') {
        return response(200, { id: 7, enabled: false })
      }
      throw new Error(`未处理请求：${path}`)
    })
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/workbench', component: WorkbenchHomeView }],
    })
    await router.push('/workbench')
    const wrapper = mount(WorkbenchHomeView, {
      global: { plugins: [router] },
    })
    await flushPromises()

    await wrapper.get('input[aria-label="搜索 Agent"]').setValue('客服')
    await wrapper.get('[data-testid="agent-search-form"]').trigger('submit')
    await flushPromises()
    expect(fetchMock.mock.calls.some(([path]) =>
      String(path).includes('keyword=%E5%AE%A2%E6%9C%8D'))).toBe(true)

    await wrapper.get('[data-testid="agent-filter-conversation"]').trigger('click')
    await flushPromises()
    expect(fetchMock.mock.calls.some(([path]) =>
      String(path).includes('agentType=CONVERSATION'))).toBe(true)

    await wrapper.get('select[name="agentEnabledFilter"]').setValue('false')
    await flushPromises()
    expect(fetchMock.mock.calls.some(([path]) =>
      String(path).includes('enabled=false'))).toBe(true)

    await wrapper.get('select[name="agentEnabledFilter"]').setValue('')
    await flushPromises()
    await wrapper.get('[data-testid="agent-next-page"]').trigger('click')
    await flushPromises()
    expect(fetchMock.mock.calls.some(([path]) => String(path).includes('page=2'))).toBe(true)

    await wrapper.get('[data-testid="agent-previous-page"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="toggle-agent-7"]').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/agents/7/enabled',
      expect.objectContaining({
        method: 'PUT',
        body: JSON.stringify({ enabled: false }),
      }),
    )
  })
})
