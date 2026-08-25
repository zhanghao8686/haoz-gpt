import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import ConversationDebugPreview from './ConversationDebugPreview.vue'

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

/**
 * 创建 SSE Fetch 响应。
 *
 * @param chunks SSE 文本
 * @return Fetch 响应
 */
function sseResponse(chunks: string[]): Response {
  const encoder = new TextEncoder()
  return new Response(new ReadableStream<Uint8Array>({
    start(controller) {
      chunks.forEach(chunk => controller.enqueue(encoder.encode(chunk)))
      controller.close()
    },
  }), {
    headers: { 'Content-Type': 'text/event-stream' },
  })
}

/**
 * 创建带对话路由的测试路由。
 *
 * @param path 初始地址
 * @return 测试路由
 */
async function testRouter(path = '/workbench/agents/7/conversation') {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{
      path: '/workbench/agents/:agentId/conversation',
      component: { template: '<div />' },
    }],
  })
  await router.push(path)
  return router
}

describe('对话 Agent 调试预览', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    Element.prototype.scrollIntoView = vi.fn()
  })

  it('创建持久化会话后发送真实 SSE，并保留会话路由参数', async () => {
    fetchMock.mockResolvedValueOnce(response(201, {
      id: 51,
      title: '新对话',
      agentId: 7,
      draftVersion: 3,
    }))
    const router = await testRouter()
    const ensureSaved = vi.fn(async () => true)
    const wrapper = mount(ConversationDebugPreview, {
      props: {
        agentId: 7,
        openingMessage: '你好，我可以回答制度问题。',
        suggestedQuestions: ['年假有几天？'],
        ensureSaved,
      },
      global: { plugins: [router] },
    })
    await flushPromises()

    expect(router.currentRoute.value.query.debugConversationId).toBe('51')
    expect(wrapper.text()).toContain('你好，我可以回答制度问题。')
    expect(wrapper.text()).toContain('年假有几天？')

    fetchMock.mockResolvedValueOnce(sseResponse([
      'event: run_started\ndata: {"runId":61,"agentType":"CONVERSATION","definitionVersion":3}\n\n',
      'event: text_delta\ndata: {"delta":"年假为 5 天"}\n\n',
      'event: run_completed\ndata: {"durationMs":120}\n\n',
    ]))
    await wrapper.get('textarea[name="portalMessage"]').setValue('年假有几天？')
    await wrapper.get('[data-testid="chat-composer-form"]').trigger('submit')
    await flushPromises()

    expect(ensureSaved).toHaveBeenCalledTimes(1)
    expect(wrapper.text()).toContain('年假为 5 天')
    expect(fetchMock).toHaveBeenLastCalledWith(
      '/api/admin/v1/agents/7/debug-conversations/51/runs',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({ message: '年假有几天？' }),
      }),
    )
  })

  it('刷新带会话参数的页面时恢复历史消息和引用', async () => {
    fetchMock.mockResolvedValueOnce(response(200, {
      id: 51,
      title: '年假有几天',
      agentId: 7,
      draftVersion: 3,
      messages: [
        {
          id: 1,
          role: 'USER',
          content: '年假有几天？',
          status: 'COMPLETED',
        },
        {
          id: 2,
          role: 'ASSISTANT',
          content: '年假为 5 天',
          status: 'COMPLETED',
          runId: 61,
          citations: [{
            documentName: '员工手册.pdf',
            chunkId: 9,
            indexVersion: 2,
          }],
        },
      ],
    }))
    const router = await testRouter(
      '/workbench/agents/7/conversation?debugConversationId=51',
    )
    const wrapper = mount(ConversationDebugPreview, {
      props: {
        agentId: 7,
        suggestedQuestions: [],
        ensureSaved: vi.fn(async () => true),
      },
      global: { plugins: [router] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('年假有几天？')
    expect(wrapper.text()).toContain('年假为 5 天')
    expect(wrapper.text()).toContain('员工手册.pdf')
    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/agents/7/debug-conversations/51',
      expect.any(Object),
    )
  })

  it('自动保存失败时不追加调试消息也不调用运行接口', async () => {
    fetchMock.mockResolvedValueOnce(response(201, {
      id: 51,
      title: '新对话',
      agentId: 7,
      draftVersion: 3,
    }))
    const router = await testRouter()
    const wrapper = mount(ConversationDebugPreview, {
      props: {
        agentId: 7,
        suggestedQuestions: [],
        ensureSaved: vi.fn(async () => false),
      },
      global: { plugins: [router] },
    })
    await flushPromises()

    await wrapper.get('textarea[name="portalMessage"]').setValue('不应发送')
    await wrapper.get('[data-testid="chat-composer-form"]').trigger('submit')
    await flushPromises()

    expect(wrapper.text()).not.toContain('不应发送')
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it('重置会话时删除旧上下文并创建新会话', async () => {
    fetchMock.mockResolvedValueOnce(response(200, {
      id: 51,
      title: '旧会话',
      agentId: 7,
      draftVersion: 3,
      messages: [],
    }))
    const router = await testRouter(
      '/workbench/agents/7/conversation?debugConversationId=51',
    )
    const wrapper = mount(ConversationDebugPreview, {
      props: {
        agentId: 7,
        suggestedQuestions: [],
        ensureSaved: vi.fn(async () => true),
      },
      global: { plugins: [router] },
    })
    await flushPromises()

    fetchMock.mockResolvedValueOnce(response(204))
    fetchMock.mockResolvedValueOnce(response(201, {
      id: 52,
      title: '新对话',
      agentId: 7,
      draftVersion: 3,
    }))
    await wrapper.get('[data-testid="reset-debug-conversation"]').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/agents/7/debug-conversations/51',
      expect.objectContaining({ method: 'DELETE' }),
    )
    expect(router.currentRoute.value.query.debugConversationId).toBe('52')
  })

  it('收到高风险工具确认事件后允许同意并继续 SSE 运行', async () => {
    fetchMock.mockResolvedValueOnce(response(201, {
      id: 51,
      title: '新对话',
      agentId: 7,
      draftVersion: 3,
    }))
    const router = await testRouter()
    const wrapper = mount(ConversationDebugPreview, {
      props: {
        agentId: 7,
        suggestedQuestions: [],
        ensureSaved: vi.fn(async () => true),
      },
      global: { plugins: [router] },
    })
    await flushPromises()

    let streamController: ReadableStreamDefaultController<Uint8Array> | undefined
    fetchMock.mockResolvedValueOnce(new Response(new ReadableStream<Uint8Array>({
      start(controller) {
        streamController = controller
      },
    }), {
      headers: { 'Content-Type': 'text/event-stream' },
    }))
    await wrapper.get('textarea[name="portalMessage"]').setValue('帮我提交申请')
    void wrapper.get('[data-testid="chat-composer-form"]').trigger('submit')
    streamController?.enqueue(new TextEncoder().encode(
      'event: tool_confirmation_required\n'
      + 'data: {"toolCallId":91,"toolName":"提交请假申请","riskLevel":"HIGH",'
      + '"summary":"将提交请假申请","confirmationToken":"once-token","status":"PENDING"}\n\n',
    ))
    await vi.waitFor(() =>
      expect(wrapper.find('[data-testid="tool-confirmation"]').exists()).toBe(true),
    )

    fetchMock.mockResolvedValueOnce(response(200, {
      toolCallId: 91,
      confirmationStatus: 'APPROVED',
      callStatus: 'RUNNING',
      accepted: true,
    }))
    await wrapper.get('[data-testid="approve-tool-call"]').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/public/v1/tool-calls/91/confirmation',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({
          confirmationToken: 'once-token',
          decision: 'APPROVE',
        }),
      }),
    )
    streamController?.enqueue(new TextEncoder().encode(
      'event: tool_confirmation_resolved\n'
      + 'data: {"toolCallId":91,"decision":"APPROVE","status":"APPROVED"}\n\n'
      + 'event: text_delta\ndata: {"delta":"申请已提交"}\n\n'
      + 'event: run_completed\ndata: {"durationMs":420}\n\n',
    ))
    streamController?.close()
    await flushPromises()

    expect(wrapper.text()).toContain('申请已提交')
    expect(wrapper.find('[data-testid="tool-confirmation"]').exists()).toBe(false)
  })
})
