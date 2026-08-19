import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import AgentConfigurationPanel from './AgentConfigurationPanel.vue'

const fetchMock = vi.fn<typeof fetch>()

/**
 * 创建 JSON Fetch 响应。
 *
 * @param body JSON 响应
 * @return Fetch 响应
 */
function response(body: unknown): Response {
  return {
    ok: true,
    status: 200,
    headers: { get: () => 'application/json' },
    json: async () => body,
  } as unknown as Response
}

/**
 * 创建 Problem Details 失败响应。
 *
 * @param body Problem Details 响应
 * @return Fetch 失败响应
 */
function problemResponse(body: unknown): Response {
  return {
    ok: false,
    status: 500,
    headers: { get: () => 'application/json' },
    json: async () => body,
  } as unknown as Response
}

describe('Agent 基础配置', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    fetchMock.mockImplementation(async input => {
      const path = String(input)
      if (path.endsWith('/tools') || path.endsWith('/skills')) {
        return response([])
      }
      return response({ toolIds: [], skillIds: [] })
    })
  })

  it('能力加载失败时展示 Problem detail 和请求标识', async () => {
    fetchMock.mockResolvedValueOnce(problemResponse({
      type: 'agent-capability-load-failed',
      title: 'Agent 能力加载失败',
      status: 500,
      detail: '暂时无法加载 Agent 能力',
      requestId: 'agent-request-1',
    }))

    const wrapper = mount(AgentConfigurationPanel, {
      props: {
        agent: {
          id: 7,
          name: '客服助手',
          status: 'DRAFT',
          modelConfigId: 11,
          systemPrompt: '可靠回答',
          draftVersion: 4,
          knowledgeBaseIds: [],
        },
        models: [{ id: 11, name: '对话模型', status: 'ENABLED' }],
        knowledgeBases: [],
      },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('暂时无法加载 Agent 能力')
    expect(wrapper.text()).toContain('agent-request-1')
  })

  it('只在实际修改后报告未保存状态', async () => {
    const wrapper = mount(AgentConfigurationPanel, {
      props: {
        agent: {
          id: 7,
          name: '客服助手',
          status: 'DRAFT',
          modelConfigId: 11,
          systemPrompt: '可靠回答',
          draftVersion: 4,
          knowledgeBaseIds: [],
        },
        models: [{ id: 11, name: '对话模型', status: 'ENABLED' }],
        knowledgeBases: [],
      },
    })
    await flushPromises()

    expect(wrapper.emitted('dirty')?.at(-1)).toEqual([false])
    await wrapper.get('input[name="configAgentName"]').setValue('客服助手 2')

    expect(wrapper.emitted('dirty')?.at(-1)).toEqual([true])
  })

  it('保存成功后清除未保存状态', async () => {
    const agent = {
      id: 7,
      name: '客服助手',
      status: 'DRAFT' as const,
      modelConfigId: 11,
      systemPrompt: '可靠回答',
      draftVersion: 4,
      knowledgeBaseIds: [],
    }
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      if (path.endsWith('/tools') || path.endsWith('/skills')) {
        return response([])
      }
      if (path.endsWith('/agents/7') && init?.method === 'PUT') {
        return response({ ...agent, name: '客服助手 2' })
      }
      return response({ toolIds: [], skillIds: [] })
    })
    const wrapper = mount(AgentConfigurationPanel, {
      props: {
        agent,
        models: [{ id: 11, name: '对话模型', status: 'ENABLED' }],
        knowledgeBases: [],
      },
    })
    await flushPromises()

    await wrapper.get('input[name="configAgentName"]').setValue('客服助手 2')
    expect(wrapper.emitted('dirty')?.at(-1)).toEqual([true])

    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(wrapper.text()).toContain('Agent 配置已保存')
    expect(wrapper.emitted('dirty')?.at(-1)).toEqual([false])
  })
})
