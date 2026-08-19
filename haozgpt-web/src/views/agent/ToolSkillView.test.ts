import { flushPromises, mount } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ToolSkillView from './ToolSkillView.vue'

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

describe('工具与技能管理', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
  })

  it('工具页面只加载工具资源且不提供内部页签或 Agent 绑定', async () => {
    fetchMock.mockResolvedValueOnce(response(200, []))

    const wrapper = mount(ToolSkillView, {
      props: { resource: 'tools' },
      global: { plugins: [createPinia()] },
    })
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/tools',
      expect.objectContaining({ credentials: 'include' }),
    )
    expect(wrapper.find('[role="tablist"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="agent-binding-tab"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="skill-form"]').exists()).toBe(false)
  })

  it('技能页面只加载技能资源', async () => {
    fetchMock.mockResolvedValueOnce(response(200, []))

    const wrapper = mount(ToolSkillView, {
      props: { resource: 'skills' },
      global: { plugins: [createPinia()] },
    })
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/skills',
      expect.objectContaining({ credentials: 'include' }),
    )
    expect(wrapper.find('[data-testid="skill-form"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="tool-form"]').exists()).toBe(false)
  })

  it('工具列表加载失败时展示 Problem detail 和请求标识', async () => {
    fetchMock.mockResolvedValueOnce(response(500, {
      type: 'tool-list-failed',
      title: '工具查询失败',
      status: 500,
      detail: '暂时无法加载工具列表',
      requestId: 'tool-request-1',
    }))
    const wrapper = mount(ToolSkillView, {
      props: { resource: 'tools' },
      global: { plugins: [createPinia()] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('暂时无法加载工具列表')
    expect(wrapper.text()).toContain('tool-request-1')
  })

  it('只展示凭证已配置状态，并可创建受控 HTTP 工具', async () => {
    fetchMock.mockResolvedValueOnce(response(200, [{
      id: 1,
      name: '订单查询',
      method: 'GET',
      urlTemplate: 'https://api.example.com/orders/{{orderId}}',
      allowedHosts: ['api.example.com'],
      credentialConfigured: true,
      credential: 'must-not-render',
      status: 'ENABLED',
    }]))
    const wrapper = mount(ToolSkillView, {
      props: { resource: 'tools' },
      global: { plugins: [createPinia()] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('凭证已配置')
    expect(wrapper.text()).not.toContain('must-not-render')
    await wrapper.get('input[name="toolName"]').setValue('物流查询')
    await wrapper.get('input[name="urlTemplate"]').setValue('https://api.example.com/traces')
    await wrapper.get('input[name="allowedHosts"]').setValue('api.example.com')
    await wrapper.get('input[name="credential"]').setValue('Bearer secret')
    fetchMock.mockResolvedValueOnce(response(201, {
      id: 2,
      name: '物流查询',
      method: 'GET',
      urlTemplate: 'https://api.example.com/traces',
      allowedHosts: ['api.example.com'],
      credentialConfigured: true,
      status: 'ENABLED',
    }))
    await wrapper.get('[data-testid="tool-form"]').trigger('submit')
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      '/api/admin/v1/tools',
      expect.objectContaining({
        method: 'POST',
        body: expect.stringContaining('"credential":"Bearer secret"'),
      }),
    )
  })

  it('技能编辑器只提交声明式 Manifest', async () => {
    fetchMock.mockResolvedValueOnce(response(200, []))
    const wrapper = mount(ToolSkillView, {
      props: { resource: 'skills' },
      global: { plugins: [createPinia()] },
    })
    await flushPromises()
    await wrapper.get('textarea[name="manifest"]').setValue(JSON.stringify({
      schemaVersion: 1,
      name: '订单售后',
      prompt: '先查询订单状态',
      knowledgeBaseIds: [],
      toolIds: [1],
    }))
    fetchMock.mockResolvedValueOnce(response(201, {
      id: 1,
      name: '订单售后',
      status: 'ENABLED',
    }))
    await wrapper.get('[data-testid="skill-form"]').trigger('submit')
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      '/api/admin/v1/skills',
      expect.objectContaining({
        method: 'POST',
        body: expect.stringContaining('"schemaVersion":1'),
      }),
    )
  })

})
