import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import AgentCreateView from './AgentCreateView.vue'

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

describe('创建 Agent', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
  })

  it('创建成功后进入新 Agent 基础配置页', async () => {
    fetchMock.mockResolvedValueOnce(response(200, [{
      id: 1,
      models: [{
        id: 11,
        name: 'Qwen Chat',
        capability: 'CHAT',
        status: 'ENABLED',
      }],
    }]))
    fetchMock.mockResolvedValueOnce(response(200, [{
      id: 3,
      name: '产品知识库',
      status: 'ACTIVE',
    }]))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/workbench/agents/new', component: AgentCreateView },
        { path: '/workbench/agents/:agentId/settings', component: { template: '<div />' } },
      ],
    })
    await router.push('/workbench/agents/new')
    const wrapper = mount(AgentCreateView, {
      global: { plugins: [router] },
    })
    await flushPromises()

    await wrapper.get('input[name="agentName"]').setValue('制度问答助手')
    await wrapper.get('input[name="agentDescription"]').setValue('回答制度问题')
    await wrapper.get('textarea[name="agentSystemPrompt"]').setValue('只根据可靠制度回答')
    await wrapper.get('input[name="agentKnowledgeBaseIds"][value="3"]').setValue(true)

    fetchMock.mockResolvedValueOnce(response(201, {
      id: 19,
      name: '制度问答助手',
      status: 'DRAFT',
      modelConfigId: 11,
      systemPrompt: '只根据可靠制度回答',
      draftVersion: 0,
      knowledgeBaseIds: [3],
    }))
    await wrapper.get('[data-testid="agent-create-form"]').trigger('submit')
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      '/api/admin/v1/agents',
      expect.objectContaining({
        method: 'POST',
        body: expect.stringContaining('"name":"制度问答助手"'),
      }),
    )
    expect(router.currentRoute.value.fullPath).toBe('/workbench/agents/19/settings')
  })
})
