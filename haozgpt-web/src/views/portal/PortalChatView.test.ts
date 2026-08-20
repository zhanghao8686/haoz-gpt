import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import PortalChatView from './PortalChatView.vue'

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

/**
 * 创建按指定分块返回的 SSE 响应。
 *
 * @param chunks SSE 文本分块
 * @return 模拟流式响应
 */
function sseResponse(chunks: string[]): Response {
  const encoder = new TextEncoder()
  let index = 0
  return {
    ok: true,
    status: 200,
    headers: {
      get: () => 'text/event-stream',
    },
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
 * 创建门户会话详情。
 *
 * @param messages 历史消息
 * @return 会话详情
 */
function conversation(
  messages: unknown[] = [],
  overrides: Record<string, unknown> = {},
): Record<string, unknown> {
  return {
    id: 19,
    title: '制度咨询',
    agentId: 7,
    agentName: '制度问答助手',
    publicationVersion: 3,
    openingMessage: '你好，我可以回答制度问题。',
    suggestedQuestions: ['年假怎么计算？'],
    sessionId: 'session-19',
    createdAt: '2026-08-18T06:00:00Z',
    updatedAt: '2026-08-18T06:10:00Z',
    messages,
    ...overrides,
  }
}

describe('门户正式会话', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    Element.prototype.scrollIntoView = vi.fn()
  })

  afterEach(() => {
    document.body.innerHTML = ''
  })

  it('恢复历史消息并按真实 SSE 显示回答、节点耗时和引用', async () => {
    fetchMock.mockResolvedValueOnce(response(200, conversation([{
      id: 1,
      role: 'USER',
      content: '年假怎么计算？',
      citations: [],
      createdAt: '2026-08-18T06:01:00Z',
    }])))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/portal/chats/:conversationId',
        component: PortalChatView,
      }],
    })
    await router.push('/portal/chats/19')
    const wrapper = mount(PortalChatView, {
      attachTo: document.body,
      global: { plugins: [router] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('制度问答助手')
    expect(wrapper.text()).toContain('发布版本 v3')
    expect(wrapper.text()).toContain('年假怎么计算？')

    fetchMock.mockResolvedValueOnce(sseResponse([
      'event: run_started\ndata: {"runId":41,"workflowVersion":3}\n\n',
      'event: node_started\ndata: {"nodeId":"knowledge","nodeType":"KNOWLEDGE"}\n\n',
      'event: citation\ndata: {"citation":{"documentId":1,"documentName":"员工手册.pdf","chunkId":2,"position":0,"indexVersion":3,"contentPreview":"年假按累计工作年限计算。"}}\n\n',
      'event: node_output\ndata: {"nodeId":"knowledge","nodeType":"KNOWLEDGE","durationMs":180,"outputSummary":{"citationCount":1}}\n\n',
      'event: text_delta\ndata: {"nodeId":"llm","nodeType":"LLM","delta":"第一段"}\n\n',
      'event: text_delta\ndata: {"nodeId":"llm","nodeType":"LLM","delta":"第二段"}\n\n',
      'event: run_completed\ndata: {"runId":41,"durationMs":620,"finalOutput":{"output":"第一段第二段"}}\n\n',
    ]))
    fetchMock.mockResolvedValueOnce(response(200, conversation([
      {
        id: 1,
        role: 'USER',
        content: '年假怎么计算？',
        citations: [],
      },
      {
        id: 2,
        role: 'USER',
        content: '请给我具体规则',
        citations: [],
      },
      {
        id: 3,
        role: 'ASSISTANT',
        content: '第一段第二段',
        runId: 41,
        citations: [{
          documentId: 1,
          documentName: '员工手册.pdf',
          chunkId: 2,
          position: 0,
          indexVersion: 3,
          contentPreview: '年假按累计工作年限计算。',
        }],
      },
    ])))

    await wrapper.get('textarea[name="portalMessage"]').setValue('请给我具体规则')
    await wrapper.get('[data-testid="chat-composer-form"]').trigger('submit')
    await flushPromises()
    await flushPromises()

    expect(wrapper.text()).toContain('第一段第二段')
    expect(wrapper.text()).toContain('检索知识')
    expect(wrapper.text()).toContain('180 ms')
    expect(wrapper.text()).toContain('员工手册.pdf')
    expect(wrapper.text()).toContain('第 1 个分片')
    expect(wrapper.text()).not.toContain('未标注标题路径')
    expect(wrapper.get('[data-testid="run-panel"]').text())
      .toContain('年假按累计工作年限计算。')
    const messageCitation = wrapper.get('[id^="message-"]')
    const runCitation = wrapper.get('[id^="run-panel-"]')
    expect(messageCitation.attributes('id')).not.toBe(runCitation.attributes('id'))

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
      '/api/admin/v1/portal/conversations/19/runs',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({ message: '请给我具体规则' }),
      }),
    )
  })

  it('可以在窄屏入口打开运行详情抽屉', async () => {
    fetchMock.mockResolvedValueOnce(response(200, conversation()))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/portal/chats/:conversationId',
        component: PortalChatView,
      }],
    })
    await router.push('/portal/chats/19')
    const wrapper = mount(PortalChatView, {
      global: { plugins: [router] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('你好，我可以回答制度问题。')
    expect(wrapper.get('[data-testid="suggested-question-0"]').text())
      .toContain('年假怎么计算？')
    await wrapper.get('[data-testid="open-run-panel"]').trigger('click')
    expect(wrapper.get('[data-testid="run-panel"]').classes())
      .toContain('run-transparency--open')
  })

  it('初次打开历史会话时恢复运行引用并支持双向定位', async () => {
    fetchMock.mockResolvedValueOnce(response(200, conversation([{
      id: 8,
      role: 'ASSISTANT',
      content: '历史回答',
      runId: 52,
      citations: [{
        documentId: 1,
        documentName: '员工手册.pdf',
        chunkId: 2,
        indexVersion: 3,
        headingPath: '休假制度',
      }],
    }])))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/portal/chats/:conversationId',
        component: PortalChatView,
      }],
    })
    await router.push('/portal/chats/19')
    const wrapper = mount(PortalChatView, {
      attachTo: document.body,
      global: { plugins: [router] },
    })
    await flushPromises()

    expect(wrapper.get('[data-testid="run-panel"]').text()).toContain('运行完成')
    expect(wrapper.findAll('.citation-list')).toHaveLength(2)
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
  })

  it('刷新后恢复失败和停止消息的真实终态', async () => {
    fetchMock.mockResolvedValueOnce(response(200, conversation([
      {
        id: 8,
        role: 'ASSISTANT',
        content: '模型服务暂时不可用',
        runId: 51,
        citations: [],
        status: 'failed',
        requestId: 'request-failed',
      },
      {
        id: 9,
        role: 'ASSISTANT',
        content: '已经生成的部分回答',
        runId: 52,
        citations: [],
        status: 'stopped',
        requestId: 'request-stopped',
      },
    ])))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/portal/chats/:conversationId',
        component: PortalChatView,
      }],
    })
    await router.push('/portal/chats/19')
    const wrapper = mount(PortalChatView, {
      global: { plugins: [router] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('模型服务暂时不可用')
    expect(wrapper.text()).toContain('request-failed')
    expect(wrapper.text()).toContain('已经生成的部分回答')
    expect(wrapper.text()).toContain('已停止生成')
    expect(wrapper.get('[data-testid="run-panel"]').text()).toContain('已停止')
  })

  it('点击较早回答引用时切换到该回答的真实运行引用', async () => {
    fetchMock.mockResolvedValueOnce(response(200, conversation([
      {
        id: 8,
        role: 'ASSISTANT',
        content: '第一轮回答',
        runId: 51,
        citations: [{
          documentName: '旧制度.md',
          chunkId: 1,
          indexVersion: 1,
        }],
      },
      {
        id: 9,
        role: 'ASSISTANT',
        content: '第二轮回答',
        runId: 52,
        citations: [{
          documentName: '新制度.md',
          chunkId: 2,
          indexVersion: 1,
        }],
      },
    ])))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/portal/chats/:conversationId',
        component: PortalChatView,
      }],
    })
    await router.push('/portal/chats/19')
    const wrapper = mount(PortalChatView, {
      attachTo: document.body,
      global: { plugins: [router] },
    })
    await flushPromises()
    expect(wrapper.get('[data-testid="run-panel"]').text()).toContain('新制度.md')

    const messageCitations = wrapper.findAll('[id^="message-"]')
    await messageCitations[0].get('button').trigger('click')
    await flushPromises()

    const runPanel = wrapper.get('[data-testid="run-panel"]')
    expect(wrapper.get('[data-testid="citation-source-drawer"]').text())
      .toContain('旧制度.md')
    expect(runPanel.text()).toContain('新制度.md')

    vi.mocked(Element.prototype.scrollIntoView).mockClear()
    await runPanel.get('[id^="run-panel-"] button').trigger('click')
    await flushPromises()
    expect(messageCitations[0].element.scrollIntoView)
      .toHaveBeenCalledWith({ block: 'nearest' })
  })

  it('切换到空会话时清除上一会话的消息和运行引用', async () => {
    fetchMock
      .mockResolvedValueOnce(response(200, conversation([{
        id: 8,
        role: 'ASSISTANT',
        content: '上一会话回答',
        runId: 52,
        citations: [{
          documentName: '员工手册.pdf',
          chunkId: 2,
          indexVersion: 3,
        }],
      }])))
      .mockResolvedValueOnce(response(200, conversation([], {
        id: 20,
        title: '空会话',
      })))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/portal/chats/:conversationId',
        component: PortalChatView,
      }],
    })
    await router.push('/portal/chats/19')
    const wrapper = mount(PortalChatView, {
      global: { plugins: [router] },
    })
    await flushPromises()

    await router.push('/portal/chats/20')
    await flushPromises()

    expect(wrapper.text()).not.toContain('上一会话回答')
    expect(wrapper.findAll('.citation-list')).toHaveLength(0)
    expect(wrapper.get('[data-testid="run-panel"]').text()).toContain('等待提问')
  })

  it('切换会话加载失败时不继续展示上一会话', async () => {
    fetchMock
      .mockResolvedValueOnce(response(200, conversation([{
        id: 8,
        role: 'ASSISTANT',
        content: '不应残留的回答',
        runId: 52,
        citations: [],
      }])))
      .mockResolvedValueOnce(response(404, {
        detail: '会话不存在',
        requestId: 'request-404',
      }))
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{
        path: '/portal/chats/:conversationId',
        component: PortalChatView,
      }],
    })
    await router.push('/portal/chats/19')
    const wrapper = mount(PortalChatView, {
      global: { plugins: [router] },
    })
    await flushPromises()

    await router.push('/portal/chats/20')
    await flushPromises()

    expect(wrapper.text()).toContain('会话不可用')
    expect(wrapper.text()).not.toContain('不应残留的回答')
    expect(wrapper.find('.citation-list').exists()).toBe(false)
  })
})
