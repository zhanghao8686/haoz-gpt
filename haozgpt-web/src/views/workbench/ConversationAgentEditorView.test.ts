import { flushPromises, mount } from '@vue/test-utils'
import { ref } from 'vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import { agentContextKey, type AgentDraft } from './agentContext'
import ConversationAgentEditorView from './ConversationAgentEditorView.vue'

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

const conversationDraft = {
  id: 7,
  agentType: 'CONVERSATION',
  name: '制度问答',
  description: '回答制度问题',
  status: 'DRAFT',
  modelConfigId: 11,
  systemPrompt: '可靠回答',
  draftVersion: 3,
  knowledgeBaseIds: [21],
  openingMessage: '你好',
  suggestedQuestions: ['年假有几天？'],
  retrievalMode: 'HYBRID',
  minimumRelevance: 0.5,
  citationTokenBudget: 1800,
  rerankModelConfigId: 31,
  queryOptimization: true,
}

describe('对话 Agent 编辑器', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    vi.stubGlobal('confirm', vi.fn(() => true))
  })

  it('加载配置与选项并展示配置、调试两个工作区', async () => {
    fetchMock.mockImplementation(async (input) => {
      const path = String(input)
      if (path.endsWith('/conversation-draft')) {
        return response(200, conversationDraft)
      }
      if (path.endsWith('/model-providers')) {
        return response(200, [{
          models: [
            { id: 11, name: 'Qwen Chat', capability: 'CHAT', status: 'ENABLED' },
            { id: 31, name: 'Qwen Rerank', capability: 'RERANK', status: 'ENABLED' },
          ],
        }])
      }
      if (path.endsWith('/knowledge-bases')) {
        return response(200, [{ id: 21, name: '员工制度', status: 'ACTIVE' }])
      }
      if (path.endsWith('/tools')) {
        return response(200, [{
          id: 41,
          name: '提交请假申请',
          status: 'ENABLED',
          riskLevel: 'HIGH',
          defaultConfirmationPolicy: 'EACH_CALL',
        }])
      }
      if (path.endsWith('/capabilities')) {
        return response(200, {
          toolIds: [41],
          tools: [{
            toolId: 41,
            confirmationPolicy: 'EACH_CALL',
            toolOrder: 0,
          }],
          skillIds: [],
        })
      }
      if (path.endsWith('/debug-conversations')) {
        return response(201, { id: 51, agentId: 7, title: '新对话', draftVersion: 3 })
      }
      throw new Error(`未处理请求：${path}`)
    })
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        {
          path: '/workbench/agents/:agentId/conversation',
          component: ConversationAgentEditorView,
        },
        {
          path: '/workbench/agents/:agentId/publish',
          component: { template: '<div />' },
        },
      ],
    })
    await router.push('/workbench/agents/7/conversation')
    const agent = ref<AgentDraft>({
      id: 7,
      name: '制度问答',
      status: 'DRAFT',
      agentType: 'CONVERSATION',
      modelConfigId: 11,
      systemPrompt: '可靠回答',
      draftVersion: 0,
      knowledgeBaseIds: [21],
    })
    const wrapper = mount(ConversationAgentEditorView, {
      global: {
        plugins: [router],
        provide: {
          [agentContextKey as symbol]: {
            agent,
            refreshAgent: vi.fn(),
          },
        },
      },
    })
    await flushPromises()

    expect(wrapper.find('[data-testid="conversation-config-pane"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="conversation-debug-pane"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('已保存')
    expect(wrapper.text()).toContain('保存并发布')
  })

  it('保存并发布时先保存当前配置再创建发布版本', async () => {
    fetchMock.mockImplementation(async (input, init) => {
      const path = String(input)
      if (path.endsWith('/conversation-draft') && init?.method === 'PUT') {
        return response(200, {
          ...conversationDraft,
          systemPrompt: '更新后的提示词',
          draftVersion: 4,
        })
      }
      if (path.endsWith('/conversation-draft')) {
        return response(200, conversationDraft)
      }
      if (path.endsWith('/model-providers')) {
        return response(200, [{
          models: [{ id: 11, name: 'Qwen Chat', capability: 'CHAT', status: 'ENABLED' }],
        }])
      }
      if (path.endsWith('/knowledge-bases')) {
        return response(200, [{ id: 21, name: '员工制度', status: 'ACTIVE' }])
      }
      if (path.endsWith('/tools')) {
        return response(200, [{
          id: 41,
          name: '提交请假申请',
          status: 'ENABLED',
          riskLevel: 'HIGH',
          defaultConfirmationPolicy: 'EACH_CALL',
        }])
      }
      if (path.endsWith('/capabilities')) {
        return response(200, {
          toolIds: [41],
          tools: [{
            toolId: 41,
            confirmationPolicy: 'EACH_CALL',
            toolOrder: 0,
          }],
          skillIds: [],
        })
      }
      if (path.endsWith('/debug-conversations')) {
        return response(201, { id: 51, agentId: 7, title: '新对话', draftVersion: 3 })
      }
      if (path.endsWith('/publications')) {
        return response(201, { versionNo: 2 })
      }
      throw new Error(`未处理请求：${path}`)
    })
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/workbench/agents/:agentId/conversation',
        component: ConversationAgentEditorView,
      }],
    })
    await router.push('/workbench/agents/7/conversation')
    const agent = ref<AgentDraft>({
      id: 7,
      name: '制度问答',
      status: 'DRAFT',
      agentType: 'CONVERSATION',
      modelConfigId: 11,
      systemPrompt: '可靠回答',
      draftVersion: 0,
      knowledgeBaseIds: [21],
    })
    const wrapper = mount(ConversationAgentEditorView, {
      global: {
        plugins: [router],
        provide: {
          [agentContextKey as symbol]: {
            agent,
            refreshAgent: vi.fn(),
          },
        },
      },
    })
    await flushPromises()

    await wrapper.get('textarea[name="conversationSystemPrompt"]')
      .setValue('更新后的提示词')
    await wrapper.get('[data-testid="save-and-publish-conversation"]').trigger('click')
    await flushPromises()

    const relevantCalls = fetchMock.mock.calls.filter(([path]) =>
      String(path).endsWith('/conversation-draft')
      || String(path).endsWith('/publications'))
    expect(relevantCalls.at(-2)?.[0]).toBe('/api/admin/v1/agents/7/conversation-draft')
    expect(relevantCalls.at(-1)?.[0]).toBe('/api/admin/v1/agents/7/publications')
    expect(wrapper.text()).toContain('已发布 v2')
  })
})
