import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { inject } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import { agentContextKey } from '../views/workbench/agentContext'
import AgentLayout from './AgentLayout.vue'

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
    headers: { get: () => 'application/json' },
    json: async () => body,
  } as unknown as Response
}

describe('Agent 生命周期布局', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
  })

  it('加载一次 Agent 摘要并提供四个稳定子页面', async () => {
    fetchMock.mockResolvedValueOnce(response(200, {
      id: 7,
      name: '客服助手',
      description: '回答产品问题',
      status: 'DRAFT',
      agentType: 'WORKFLOW',
      draftVersion: 4,
      modelConfigId: 11,
      systemPrompt: '可靠回答',
      knowledgeBaseIds: [],
    }))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/workbench/agents/:agentId',
        component: AgentLayout,
        children: [
          { path: 'settings', component: { template: '<div>设置内容</div>' } },
          { path: 'workflow', component: { template: '<div>工作流内容</div>' } },
          { path: 'debug', component: { template: '<div>调试内容</div>' } },
          { path: 'publish', component: { template: '<div>发布内容</div>' } },
        ],
      }],
    })
    await router.push('/workbench/agents/7/settings')
    const wrapper = mount({ template: '<RouterView />' }, {
      global: { plugins: [router] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('客服助手')
    expect(wrapper.text()).toContain('草稿 v4')
    expect(wrapper.get('[data-testid="agent-nav-settings"]').attributes('href'))
      .toBe('/workbench/agents/7/settings')
    expect(wrapper.get('[data-testid="agent-nav-workflow"]').attributes('href'))
      .toBe('/workbench/agents/7/workflow')
    expect(wrapper.get('[data-testid="agent-nav-debug"]').attributes('href'))
      .toBe('/workbench/agents/7/debug')
    expect(wrapper.get('[data-testid="agent-nav-publish"]').attributes('href'))
      .toBe('/workbench/agents/7/publish')
    expect(wrapper.text()).toContain('设置内容')
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it('已有 Agent 时后台刷新摘要不卸载当前编辑页面', async () => {
    let resolveRefresh: ((value: Response) => void) | undefined
    fetchMock
      .mockResolvedValueOnce(response(200, {
        id: 7,
        name: '客服助手',
      description: '回答产品问题',
      status: 'DRAFT',
      agentType: 'WORKFLOW',
      draftVersion: 4,
        modelConfigId: 11,
        systemPrompt: '可靠回答',
        knowledgeBaseIds: [],
      }))
      .mockImplementationOnce(() => new Promise((resolve) => {
        resolveRefresh = resolve
      }))
    const editorPage = {
      setup() {
        return {
          agentContext: inject(agentContextKey),
        }
      },
      template: `
        <section data-testid="editor-page">
          <button data-testid="refresh-agent" @click="agentContext?.refreshAgent()">刷新</button>
          <span>编辑内容保持可见</span>
        </section>
      `,
    }
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/workbench/agents/:agentId',
        component: AgentLayout,
        children: [{ path: 'settings', component: editorPage }],
      }],
    })
    await router.push('/workbench/agents/7/settings')
    const wrapper = mount({ template: '<RouterView />' }, {
      global: { plugins: [router] },
    })
    await flushPromises()

    await wrapper.get('[data-testid="refresh-agent"]').trigger('click')

    expect(wrapper.get('[data-testid="editor-page"]').text()).toContain('编辑内容保持可见')
    expect(wrapper.text()).not.toContain('正在加载 Agent')

    resolveRefresh?.(response(200, {
      id: 7,
      name: '客服助手',
      description: '已更新',
      status: 'DRAFT',
      agentType: 'WORKFLOW',
      draftVersion: 4,
      modelConfigId: 11,
      systemPrompt: '可靠回答',
      knowledgeBaseIds: [],
    }))
    await flushPromises()
  })

  it('切换 Agent 路由时立即卸载旧 Agent 页面', async () => {
    let resolveNextAgent: ((value: Response) => void) | undefined
    fetchMock
      .mockResolvedValueOnce(response(200, {
        id: 7,
        name: '客服助手',
      description: '回答产品问题',
      status: 'DRAFT',
      agentType: 'WORKFLOW',
      draftVersion: 4,
        modelConfigId: 11,
        systemPrompt: '可靠回答',
        knowledgeBaseIds: [],
      }))
      .mockImplementationOnce(() => new Promise((resolve) => {
        resolveNextAgent = resolve
      }))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/workbench', component: { template: '<div>工作台</div>' } },
        {
          path: '/workbench/agents/:agentId',
          component: AgentLayout,
          children: [
            { path: 'settings', component: { template: '<div>设置页面</div>' } },
            { path: 'workflow', component: { template: '<div>工作流页面</div>' } },
            {
              path: 'debug',
              component: { template: '<div data-testid="debug-page">调试页面</div>' },
            },
            { path: 'publish', component: { template: '<div>发布页面</div>' } },
          ],
        },
      ],
    })
    await router.push('/workbench/agents/7/debug')
    const wrapper = mount({ template: '<RouterView />' }, {
      global: { plugins: [router] },
    })
    await flushPromises()
    expect(wrapper.text()).toContain('客服助手')

    await router.push('/workbench/agents/8/debug')
    await flushPromises()

    expect(wrapper.text()).toContain('正在加载 Agent')
    expect(wrapper.text()).not.toContain('客服助手')
    expect(wrapper.find('[data-testid="debug-page"]').exists()).toBe(false)

    resolveNextAgent?.(response(200, {
      id: 8,
      name: '人事助手',
      description: '回答人事问题',
      status: 'DRAFT',
      agentType: 'WORKFLOW',
      draftVersion: 1,
      modelConfigId: 12,
      systemPrompt: '可靠回答',
      knowledgeBaseIds: [],
    }))
    await flushPromises()

    expect(wrapper.text()).toContain('人事助手')
    expect(wrapper.find('[data-testid="debug-page"]').exists()).toBe(true)
  })

  it('对话 Agent 隐藏工作流导航并纠正到对话编辑器', async () => {
    fetchMock.mockResolvedValueOnce(response(200, {
      id: 9,
      name: '制度问答',
      description: '回答制度问题',
      status: 'DRAFT',
      agentType: 'CONVERSATION',
      draftVersion: 2,
      modelConfigId: 11,
      systemPrompt: '可靠回答',
      knowledgeBaseIds: [],
    }))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/workbench/agents/:agentId',
        name: 'agent',
        component: AgentLayout,
        children: [
          {
            path: 'conversation',
            name: 'agent-conversation',
            component: { template: '<div data-testid="conversation-page">对话编辑器</div>' },
          },
          {
            path: 'settings',
            name: 'agent-settings',
            component: { template: '<div>设置页面</div>' },
          },
        ],
      }],
    })
    await router.push('/workbench/agents/9/settings')
    const wrapper = mount({ template: '<RouterView />' }, {
      global: { plugins: [router] },
    })
    await flushPromises()

    expect(router.currentRoute.value.fullPath).toBe('/workbench/agents/9/conversation')
    expect(wrapper.get('[data-testid="conversation-page"]').text()).toBe('对话编辑器')
    expect(wrapper.find('[data-testid="agent-nav-settings"]').exists()).toBe(false)
    expect(wrapper.text()).toContain('对话 Agent')
  })

  it('工作流 Agent 访问对话路由时回到基础配置页', async () => {
    fetchMock.mockResolvedValueOnce(response(200, {
      id: 10,
      name: '审批工作流',
      status: 'DRAFT',
      agentType: 'WORKFLOW',
      draftVersion: 1,
      modelConfigId: 11,
      systemPrompt: '可靠回答',
      knowledgeBaseIds: [],
    }))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/workbench/agents/:agentId',
        name: 'agent',
        component: AgentLayout,
        children: [
          {
            path: 'conversation',
            name: 'agent-conversation',
            component: { template: '<div>对话编辑器</div>' },
          },
          {
            path: 'settings',
            name: 'agent-settings',
            component: { template: '<div data-testid="settings-page">设置页面</div>' },
          },
        ],
      }],
    })
    await router.push('/workbench/agents/10/conversation')
    const wrapper = mount({ template: '<RouterView />' }, {
      global: { plugins: [router] },
    })
    await flushPromises()

    expect(router.currentRoute.value.fullPath).toBe('/workbench/agents/10/settings')
    expect(wrapper.get('[data-testid="settings-page"]').text()).toBe('设置页面')
    expect(wrapper.text()).toContain('工作流 Agent')
  })
})
