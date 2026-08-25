import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ConversationAgentConfiguration from './ConversationAgentConfiguration.vue'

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

const draft = {
  id: 7,
  agentType: 'CONVERSATION' as const,
  name: '制度问答',
  description: '回答制度问题',
  status: 'DRAFT',
  modelConfigId: 11,
  systemPrompt: '仅根据可靠信息回答',
  draftVersion: 3,
  knowledgeBaseIds: [21],
  openingMessage: '你好，我可以回答制度问题。',
  suggestedQuestions: ['年假有几天？'],
  retrievalMode: 'HYBRID',
  minimumRelevance: 0.5,
  citationTokenBudget: 1800,
  rerankModelConfigId: 31,
  queryOptimization: true,
  enabled: true,
  avatarStorageType: 'MINIO',
  avatarBucket: 'haozgpt',
  avatarObjectKey: 'avatars/7.png',
  temperature: 0.3,
  contextMessageCount: 8,
  topK: 6,
  sortStrategy: 'PRIORITY_WEIGHTED',
  knowledgeBindings: [{
    knowledgeBaseId: 21,
    enabled: true,
    weight: 1.5,
    priority: 10,
    filterExpression: { department: '研发部' },
  }],
  intentRoutingEnabled: false,
  intentModelConfigId: 11,
  fallbackPolicy: 'STRICT_KNOWLEDGE',
  fallbackMessage: '当前知识库没有可靠答案。',
}

const capabilities = {
  toolIds: [41],
  tools: [{
    toolId: 41,
    confirmationPolicy: 'EACH_CALL' as const,
    toolOrder: 0,
  }],
  skillIds: [],
}

const tools = [{
  id: 41,
  name: '提交请假申请',
  status: 'ENABLED',
  riskLevel: 'HIGH',
  defaultConfirmationPolicy: 'EACH_CALL',
}]

describe('对话 Agent 配置', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
  })

  it('加载完整草稿并只在实际修改后报告未保存', async () => {
    const wrapper = mount(ConversationAgentConfiguration, {
      props: {
        draft,
        models: [{ id: 11, name: 'Qwen Chat' }],
        rerankModels: [{ id: 31, name: 'Qwen Rerank' }],
        knowledgeBases: [{ id: 21, name: '员工制度' }],
        tools,
        capabilities,
      },
    })

    expect(wrapper.get('input[name="conversationName"]').element)
      .toHaveProperty('value', '制度问答')
    expect(wrapper.find('[data-testid="conversation-retrieval-settings"]').exists()).toBe(true)
    expect(wrapper.get('input[name="conversationTemperature"]').element)
      .toHaveProperty('value', '0.3')
    expect(wrapper.get('input[name="knowledgeWeight-21"]').element)
      .toHaveProperty('value', '1.5')
    expect(wrapper.get('select[name="toolConfirmationPolicy-41"]').element)
      .toHaveProperty('value', 'EACH_CALL')
    expect(wrapper.get('select[name="conversationFallbackPolicy"]').element)
      .toHaveProperty('value', 'STRICT_KNOWLEDGE')
    expect(wrapper.emitted('dirty')?.at(-1)).toEqual([false])

    await wrapper.get('textarea[name="conversationSystemPrompt"]').setValue('新的提示词')

    expect(wrapper.emitted('dirty')?.at(-1)).toEqual([true])
  })

  it('保存成功后清除提交快照对应的未保存状态', async () => {
    fetchMock
      .mockResolvedValueOnce(response(200, {
        ...draft,
        systemPrompt: '新的提示词',
        draftVersion: 4,
      }))
      .mockResolvedValueOnce(response(200, capabilities))
    const wrapper = mount(ConversationAgentConfiguration, {
      props: {
        draft,
        models: [{ id: 11, name: 'Qwen Chat' }],
        rerankModels: [{ id: 31, name: 'Qwen Rerank' }],
        knowledgeBases: [{ id: 21, name: '员工制度' }],
        tools,
        capabilities,
      },
    })
    await wrapper.get('textarea[name="conversationSystemPrompt"]').setValue('新的提示词')
    await wrapper.get('[data-testid="conversation-config-form"]').trigger('submit')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/agents/7/conversation-draft',
      expect.objectContaining({
        method: 'PUT',
        body: expect.stringContaining('"systemPrompt":"新的提示词"'),
      }),
    )
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/agents/7/capabilities',
      expect.objectContaining({
        method: 'PUT',
        body: expect.stringContaining('"confirmationPolicy":"EACH_CALL"'),
      }),
    )
    expect(wrapper.emitted('dirty')?.at(-1)).toEqual([false])
    expect(wrapper.emitted('saved')?.at(-1)?.[0]).toEqual(expect.objectContaining({
      draftVersion: 4,
    }))
  })

  it('保存请求期间继续编辑时保留后续修改', async () => {
    let resolveSave: ((value: Response) => void) | undefined
    fetchMock.mockImplementationOnce(() => new Promise<Response>((resolve) => {
      resolveSave = resolve
    }))
    fetchMock.mockResolvedValueOnce(response(200, capabilities))
    const wrapper = mount(ConversationAgentConfiguration, {
      props: {
        draft,
        models: [{ id: 11, name: 'Qwen Chat' }],
        rerankModels: [{ id: 31, name: 'Qwen Rerank' }],
        knowledgeBases: [{ id: 21, name: '员工制度' }],
        tools,
        capabilities,
      },
    })
    const prompt = wrapper.get('textarea[name="conversationSystemPrompt"]')
    await prompt.setValue('第一次修改')
    await wrapper.get('[data-testid="conversation-config-form"]').trigger('submit')
    await prompt.setValue('保存期间的第二次修改')

    resolveSave?.(response(200, {
      ...draft,
      systemPrompt: '第一次修改',
      draftVersion: 4,
    }))
    await flushPromises()

    expect(prompt.element).toHaveProperty('value', '保存期间的第二次修改')
    expect(wrapper.emitted('dirty')?.at(-1)).toEqual([true])
  })

  it('没有绑定知识库时隐藏检索参数', async () => {
    const wrapper = mount(ConversationAgentConfiguration, {
      props: {
        draft: { ...draft, knowledgeBaseIds: [] },
        models: [{ id: 11, name: 'Qwen Chat' }],
        rerankModels: [{ id: 31, name: 'Qwen Rerank' }],
        knowledgeBases: [{ id: 21, name: '员工制度' }],
        tools,
        capabilities,
      },
    })

    expect(wrapper.find('[data-testid="conversation-retrieval-settings"]').exists()).toBe(false)
    expect(wrapper.text()).toContain('未绑定知识库时按纯模型对话运行')
  })
})
