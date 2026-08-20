import { flushPromises, mount } from '@vue/test-utils'
import { ref } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import { agentContextKey, type AgentDraft } from './agentContext'
import AgentDebugView from './AgentDebugView.vue'

const fetchMock = vi.fn<typeof fetch>()

/**
 * 创建 SSE Fetch 响应。
 *
 * @param chunks SSE 文本分块
 * @return Fetch 响应
 */
function sseResponse(chunks: string[]): Response {
  const encoder = new TextEncoder()
  let index = 0
  return {
    ok: true,
    status: 200,
    headers: { get: () => 'text/event-stream' },
    body: new ReadableStream<Uint8Array>({
      pull(controller) {
        const chunk = chunks[index]
        if (chunk === undefined) {
          controller.close()
          return
        }
        index += 1
        controller.enqueue(encoder.encode(chunk))
      },
    }),
  } as unknown as Response
}

/**
 * 创建 Problem Details 响应。
 *
 * @param status HTTP 状态码
 * @param body Problem Details
 * @return Fetch 响应
 */
function problemResponse(status: number, body: Record<string, unknown>): Response {
  return {
    ok: false,
    status,
    headers: { get: () => 'application/problem+json' },
    json: async () => body,
  } as unknown as Response
}

describe('Agent 草稿调试页', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    Element.prototype.scrollIntoView = vi.fn()
  })

  afterEach(() => {
    document.body.innerHTML = ''
  })

  it('使用独立对话页运行当前草稿并支持回答与运行引用双向定位', async () => {
    const agent = ref<AgentDraft>({
      id: 7,
      name: '客服助手',
      status: 'DRAFT',
      agentType: 'WORKFLOW',
      modelConfigId: 11,
      systemPrompt: '可靠回答',
      draftVersion: 4,
      knowledgeBaseIds: [],
    })
    const wrapper = mount(AgentDebugView, {
      attachTo: document.body,
      global: {
        provide: {
          [agentContextKey as symbol]: {
            agent,
            refreshAgent: vi.fn(),
          },
        },
      },
    })

    fetchMock.mockResolvedValueOnce(sseResponse([
      'event: run_started\ndata: {"runId":41,"workflowVersion":4}\n\n',
      'event: node_started\ndata: {"nodeId":"llm","nodeType":"LLM"}\n\n',
      'event: citation\ndata: {"citation":{"documentId":1,"documentName":"员工手册.pdf","chunkId":2,"indexVersion":3,"headingPath":"休假制度"}}\n\n',
      'event: text_delta\ndata: {"nodeId":"llm","nodeType":"LLM","delta":"草稿回答"}\n\n',
      'event: node_output\ndata: {"nodeId":"llm","nodeType":"LLM","durationMs":220,"outputSummary":{"summary":"模型回答完成"}}\n\n',
      'event: run_completed\ndata: {"runId":41,"durationMs":260,"finalOutput":{"output":"草稿回答"}}\n\n',
    ]))
    await wrapper.get('textarea[name="portalMessage"]').setValue('测试当前草稿')
    await wrapper.get('[data-testid="chat-composer-form"]').trigger('submit')
    await flushPromises()

    expect(wrapper.text()).toContain('草稿回答')
    expect(wrapper.text()).toContain('生成回答')
    expect(wrapper.text()).toContain('220 ms')
    const messageCitation = wrapper.get('[id^="message-"]')
    const runCitation = wrapper.get('[id^="run-panel-"]')

    await messageCitation.get('button').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="citation-source-drawer"]').text())
      .toContain('员工手册.pdf')
    expect(runCitation.element.scrollIntoView).not.toHaveBeenCalled()

    vi.mocked(Element.prototype.scrollIntoView).mockClear()
    await runCitation.get('button').trigger('click')
    await flushPromises()
    expect(messageCitation.element.scrollIntoView).toHaveBeenCalledWith({ block: 'nearest' })
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/admin/v1/agents/7/debug-runs',
      expect.objectContaining({
        method: 'POST',
        body: expect.stringContaining('"message":"测试当前草稿"'),
      }),
    )
  })

  it('离开调试页时中止尚未完成的 SSE 请求', async () => {
    const agent = ref<AgentDraft>({
      id: 7,
      name: '客服助手',
      status: 'DRAFT',
      agentType: 'WORKFLOW',
      modelConfigId: 11,
      systemPrompt: '可靠回答',
      draftVersion: 4,
      knowledgeBaseIds: [],
    })
    let requestSignal: AbortSignal | undefined
    fetchMock.mockImplementationOnce((_input, init) => {
      requestSignal = init?.signal as AbortSignal
      return new Promise<Response>((_, reject) => {
        requestSignal?.addEventListener('abort', () => {
          reject(new DOMException('Aborted', 'AbortError'))
        })
      })
    })
    const wrapper = mount(AgentDebugView, {
      global: {
        provide: {
          [agentContextKey as symbol]: {
            agent,
            refreshAgent: vi.fn(),
          },
        },
      },
    })

    await wrapper.get('textarea[name="portalMessage"]').setValue('保持连接')
    await wrapper.get('[data-testid="chat-composer-form"]').trigger('submit')
    await flushPromises()
    expect(requestSignal?.aborted).toBe(false)

    wrapper.unmount()
    await flushPromises()

    expect(requestSignal?.aborted).toBe(true)
  })

  it('多轮调试时可以从较早回答切回对应运行引用', async () => {
    const agent = ref<AgentDraft>({
      id: 7,
      name: '客服助手',
      status: 'DRAFT',
      agentType: 'WORKFLOW',
      modelConfigId: 11,
      systemPrompt: '可靠回答',
      draftVersion: 4,
      knowledgeBaseIds: [],
    })
    fetchMock
      .mockResolvedValueOnce(sseResponse([
        'event: run_started\ndata: {"runId":41,"workflowVersion":4}\n\n',
        'event: citation\ndata: {"citation":{"documentName":"旧制度.md","chunkId":1,"indexVersion":1}}\n\n',
        'event: text_delta\ndata: {"delta":"第一轮回答"}\n\n',
        'event: run_completed\ndata: {"runId":41,"durationMs":100}\n\n',
      ]))
      .mockResolvedValueOnce(sseResponse([
        'event: run_started\ndata: {"runId":42,"workflowVersion":4}\n\n',
        'event: citation\ndata: {"citation":{"documentName":"新制度.md","chunkId":2,"indexVersion":1}}\n\n',
        'event: text_delta\ndata: {"delta":"第二轮回答"}\n\n',
        'event: run_completed\ndata: {"runId":42,"durationMs":120}\n\n',
      ]))
    const wrapper = mount(AgentDebugView, {
      attachTo: document.body,
      global: {
        provide: {
          [agentContextKey as symbol]: {
            agent,
            refreshAgent: vi.fn(),
          },
        },
      },
    })

    await wrapper.get('textarea[name="portalMessage"]').setValue('第一问')
    await wrapper.get('[data-testid="chat-composer-form"]').trigger('submit')
    await flushPromises()
    await wrapper.get('textarea[name="portalMessage"]').setValue('第二问')
    await wrapper.get('[data-testid="chat-composer-form"]').trigger('submit')
    await flushPromises()
    expect(wrapper.get('[data-testid="run-panel"]').text()).toContain('新制度.md')

    const messageCitations = wrapper.findAll('[id^="message-"]')
    await messageCitations[0].get('button').trigger('click')
    await flushPromises()

    const runPanel = wrapper.get('[data-testid="run-panel"]')
    expect(wrapper.get('[data-testid="citation-source-drawer"]').text())
      .toContain('旧制度.md')
    expect(runPanel.text()).toContain('新制度.md')
  })

  it('工作流校验失败时可以返回工作流检查结构', async () => {
    const agent = ref<AgentDraft>({
      id: 7,
      name: '客服助手',
      status: 'DRAFT',
      agentType: 'WORKFLOW',
      modelConfigId: 11,
      systemPrompt: '可靠回答',
      draftVersion: 4,
      knowledgeBaseIds: [],
    })
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/workbench/agents/:agentId/debug', component: AgentDebugView },
        { path: '/workbench/agents/:agentId/workflow', component: { template: '<div />' } },
      ],
    })
    await router.push('/workbench/agents/7/debug')
    fetchMock.mockResolvedValueOnce(problemResponse(422, {
      type: 'urn:haozgpt:problem:workflow-invalid',
      title: '工作流无效',
      status: 422,
      detail: '工作流不能包含循环',
      requestId: 'request-workflow',
    }))
    const wrapper = mount(AgentDebugView, {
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

    await wrapper.get('textarea[name="portalMessage"]').setValue('测试无效工作流')
    await wrapper.get('[data-testid="chat-composer-form"]').trigger('submit')
    await flushPromises()
    await wrapper.get('[data-testid="return-to-workflow"]').trigger('click')
    await flushPromises()

    expect(router.currentRoute.value.fullPath)
      .toBe('/workbench/agents/7/workflow?workflowIssue=workflow-invalid')
  })
})
