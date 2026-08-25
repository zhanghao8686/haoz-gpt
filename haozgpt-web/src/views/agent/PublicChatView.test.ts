import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import PublicChatView from './PublicChatView.vue'

const fetchMock = vi.fn<typeof fetch>()

/**
 * 创建 JSON 响应。
 *
 * @param body 响应体
 * @param status HTTP 状态码
 * @return Fetch 响应
 */
function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

/**
 * 创建完整的 SSE 响应。
 *
 * @param events 事件名称与数据
 * @return Fetch 响应
 */
function sseResponse(events: Array<[string, Record<string, unknown>]>): Response {
  const body = events
    .map(([event, data]) => `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`)
    .join('')
  return new Response(body, {
    headers: { 'Content-Type': 'text/event-stream' },
  })
}

describe('PublicChatView', () => {
  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    vi.stubGlobal('crypto', {
      randomUUID: () => 'public-session-1',
    })
    Element.prototype.scrollIntoView = vi.fn()
    localStorage.clear()
  })

  afterEach(() => {
    document.body.innerHTML = ''
    vi.unstubAllGlobals()
  })

  it('复用共享聊天组件展示安全 Markdown、真实运行节点和去重引用', async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse({
        agentId: 3,
        name: '客服助手',
        description: '回答产品问题',
        versionNo: 2,
        openingMessage: '你好，我可以回答产品问题。',
        suggestedQuestions: ['怎么使用知识库？'],
      }))
      .mockResolvedValueOnce(sseResponse([
        ['run_started', { runId: 91, workflowVersion: 2 }],
        ['node_started', { nodeId: 'knowledge', nodeType: 'KNOWLEDGE' }],
        ['citation', {
          citation: {
            documentId: 11,
            documentName: 'guide.md',
            headingPath: '快速开始',
            chunkId: 42,
            position: 3,
            indexVersion: 1,
          },
        }],
        ['citation', {
          citation: {
            documentId: 11,
            documentName: 'guide.md',
            headingPath: '快速开始',
            chunkId: 42,
            position: 3,
            indexVersion: 1,
          },
        }],
        ['node_output', {
          nodeId: 'knowledge',
          nodeType: 'KNOWLEDGE',
          outputSummary: '命中 1 条引用',
          durationMs: 18,
        }],
        ['text_delta', { text: '**安全回答**<script>alert(1)</script>' }],
        ['run_completed', { durationMs: 32 }],
      ]))

    const wrapper = mount(PublicChatView, {
      attachTo: document.body,
      props: { agentId: 3 },
    })
    await flushPromises()

    expect(wrapper.get('h1').text()).toBe('客服助手')
    expect(wrapper.text()).toContain('你好，我可以回答产品问题。')
    expect(wrapper.get('[data-testid="suggested-question-0"]').text())
      .toContain('怎么使用知识库？')
    expect(wrapper.find('[data-testid="chat-composer-form"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="run-panel"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="public-chat-form"]').exists()).toBe(false)

    await wrapper.get('textarea[name="portalMessage"]').setValue('怎么使用知识库？')
    await wrapper.get('[data-testid="chat-composer-form"]').trigger('submit')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      '/api/public/v1/chat/3/runs',
      expect.objectContaining({
        method: 'POST',
        credentials: 'omit',
        body: JSON.stringify({
          message: '怎么使用知识库？',
          sessionId: 'public-session-1',
        }),
      }),
    )
    expect(wrapper.get('.chat-markdown strong').text()).toBe('安全回答')
    expect(wrapper.html()).not.toContain('<script>')
    expect(wrapper.get('[data-testid="run-panel"]').text()).toContain('检索知识')
    expect(wrapper.get('[data-testid="run-panel"]').text()).toContain('18 ms')
    expect(wrapper.findAll('.citation-list')).toHaveLength(2)
    expect(wrapper.findAll('.citation-list').every(list => list.findAll('li').length === 1))
      .toBe(true)

    const messageCitation = wrapper.get('[id^="message-"]')
    const runCitation = wrapper.get('[id^="run-panel-"]')
    await messageCitation.get('button').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="citation-source-drawer"]').text()).toContain('guide.md')
    expect(runCitation.element.scrollIntoView).not.toHaveBeenCalled()

    vi.mocked(Element.prototype.scrollIntoView).mockClear()
    await runCitation.get('button').trigger('click')
    await flushPromises()
    expect(messageCitation.element.scrollIntoView).toHaveBeenCalledWith({ block: 'nearest' })

    fetchMock.mockResolvedValueOnce(sseResponse([
      ['run_started', { runId: 92, workflowVersion: 2 }],
      ['citation', {
        citation: {
          documentName: 'release.md',
          chunkId: 7,
          indexVersion: 1,
        },
      }],
      ['text_delta', { text: '第二轮回答' }],
      ['run_completed', { durationMs: 28 }],
    ]))
    await wrapper.get('textarea[name="portalMessage"]').setValue('第二个问题')
    await wrapper.get('[data-testid="chat-composer-form"]').trigger('submit')
    await flushPromises()
    expect(wrapper.get('[data-testid="run-panel"]').text()).toContain('release.md')

    await wrapper.get('[data-testid="run-detail-message-public-assistant-2"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="run-panel"]').text()).toContain('guide.md')
    expect(wrapper.get('[data-testid="run-panel"]').text()).not.toContain('release.md')

    await wrapper.get('[data-testid="run-detail-message-public-assistant-4"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="run-panel"]').text()).toContain('release.md')

    const messageCitations = wrapper.findAll('[id^="message-"]')
    await messageCitations[0].get('button').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="citation-source-drawer"]').text()).toContain('guide.md')
    expect(wrapper.get('[data-testid="run-panel"]').text()).toContain('release.md')
  })

  it('兼容旧发布数据缺少预设问题字段', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({
      agentId: 3,
      name: '历史客服助手',
      versionNo: 1,
    }))

    const wrapper = mount(PublicChatView, {
      attachTo: document.body,
      props: { agentId: 3 },
    })
    await flushPromises()

    expect(wrapper.get('h1').text()).toBe('历史客服助手')
    expect(wrapper.find('.public-chat__suggestions').exists()).toBe(false)
    expect(wrapper.find('[data-testid="chat-composer-form"]').exists()).toBe(true)
  })

  it('按渠道创建会话、携带会话令牌运行并在刷新后恢复消息', async () => {
    const channel = {
      channelKey: 'web-key',
      name: '官网咨询',
      channelType: 'WEB',
      agentId: 3,
      agentName: '客服助手',
      description: '回答产品问题',
      welcomeMessage: '你好，我可以回答产品问题。',
      suggestedQuestions: ['如何退款？'],
      accessPolicy: 'ANONYMOUS',
    }
    const createdConversation = {
      id: 44,
      channelKey: 'web-key',
      agentId: 3,
      agentName: '客服助手',
      publicationVersion: 2,
      title: '新对话',
      sessionToken: 'session-token',
      expiresAt: '2026-09-19T08:00:00Z',
      welcomeMessage: channel.welcomeMessage,
      suggestedQuestions: channel.suggestedQuestions,
      messages: [],
      createdAt: '2026-08-20T08:00:00Z',
      updatedAt: '2026-08-20T08:00:00Z',
    }
    const restoredConversation = {
      ...createdConversation,
      messages: [
        {
          id: 80,
          role: 'USER',
          content: '固定发薪日是几号？',
          status: 'completed',
          citations: [],
        },
        {
          id: 81,
          role: 'ASSISTANT',
          content: '固定发薪日为每月 10 日。',
          status: 'completed',
          runId: 91,
          durationMs: 320,
          citations: [],
        },
      ],
    }
    fetchMock
      .mockResolvedValueOnce(jsonResponse(channel))
      .mockResolvedValueOnce(jsonResponse(createdConversation, 201))
      .mockResolvedValueOnce(sseResponse([
        ['run_started', { runId: 91, workflowVersion: 2 }],
        ['text_delta', { text: '固定发薪日为每月 10 日。' }],
        ['run_completed', { durationMs: 320 }],
      ]))
      .mockResolvedValueOnce(jsonResponse(restoredConversation))

    const wrapper = mount(PublicChatView, {
      attachTo: document.body,
      props: { channelKey: 'web-key' },
    })
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      '/api/public/v1/channels/web-key/conversations',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({
          subjectKey: null,
          subjectDisplayName: null,
        }),
      }),
    )

    await wrapper.get('textarea[name="portalMessage"]').setValue('固定发薪日是几号？')
    await wrapper.get('[data-testid="chat-composer-form"]').trigger('submit')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      3,
      '/api/public/v1/channels/web-key/conversations/44/runs',
      expect.objectContaining({
        credentials: 'omit',
        headers: expect.objectContaining({
          'X-HaozGPT-Session-Token': 'session-token',
        }),
      }),
    )
    expect(wrapper.text()).toContain('固定发薪日为每月 10 日。')
    expect(wrapper.find('[data-testid="retry-message-81"]').exists()).toBe(true)
    expect(localStorage.getItem('haozgpt:public-session:web-key')).toContain('session-token')

    fetchMock
      .mockResolvedValueOnce(sseResponse([
        ['run_started', { runId: 92, workflowVersion: 2 }],
        ['text_delta', { text: '重新生成的回答' }],
        ['run_completed', { durationMs: 280 }],
      ]))
      .mockResolvedValueOnce(jsonResponse({
        ...restoredConversation,
        messages: [
          ...restoredConversation.messages,
          {
            id: 82,
            role: 'USER',
            content: '固定发薪日是几号？',
            status: 'completed',
            citations: [],
          },
          {
            id: 83,
            role: 'ASSISTANT',
            content: '重新生成的回答',
            status: 'completed',
            runId: 92,
            durationMs: 280,
            citations: [],
          },
        ],
      }))
    await wrapper.get('[data-testid="retry-message-81"]').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      5,
      '/api/public/v1/channels/web-key/conversations/44/messages/81/regenerate',
      expect.objectContaining({
        headers: expect.objectContaining({
          'X-HaozGPT-Session-Token': 'session-token',
        }),
      }),
    )
    expect(wrapper.text()).toContain('重新生成的回答')

    wrapper.unmount()
    fetchMock.mockReset()
    fetchMock
      .mockResolvedValueOnce(jsonResponse(channel))
      .mockResolvedValueOnce(jsonResponse(restoredConversation))

    const restoredWrapper = mount(PublicChatView, {
      attachTo: document.body,
      props: { channelKey: 'web-key' },
    })
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      '/api/public/v1/channels/web-key/conversations/44',
      expect.objectContaining({
        headers: expect.objectContaining({
          'X-HaozGPT-Session-Token': 'session-token',
        }),
      }),
    )
    expect(fetchMock).toHaveBeenCalledTimes(2)
    expect(restoredWrapper.text()).toContain('固定发薪日为每月 10 日。')
  })

  it('为渠道助手消息提交点赞和点踩反馈', async () => {
    const channel = {
      channelKey: 'web-key',
      name: '官网咨询',
      channelType: 'WEB',
      agentId: 3,
      agentName: '客服助手',
      suggestedQuestions: [],
      accessPolicy: 'ANONYMOUS',
    }
    const conversation = {
      id: 44,
      channelKey: 'web-key',
      agentId: 3,
      agentName: '客服助手',
      publicationVersion: 2,
      title: '新对话',
      sessionToken: 'session-token',
      expiresAt: '2026-09-19T08:00:00Z',
      suggestedQuestions: [],
      messages: [{
        id: 81,
        role: 'ASSISTANT',
        content: '固定发薪日为每月 10 日。',
        status: 'completed',
        runId: 91,
        citations: [],
      }],
      createdAt: '2026-08-20T08:00:00Z',
      updatedAt: '2026-08-20T08:00:00Z',
    }
    fetchMock
      .mockResolvedValueOnce(jsonResponse(channel))
      .mockResolvedValueOnce(jsonResponse(conversation, 201))
      .mockResolvedValueOnce(jsonResponse({
        id: 31,
        messageId: 81,
        feedbackType: 'LIKE',
      }))
      .mockResolvedValueOnce(jsonResponse({
        id: 31,
        messageId: 81,
        feedbackType: 'DISLIKE',
      }))

    const wrapper = mount(PublicChatView, {
      attachTo: document.body,
      props: { channelKey: 'web-key' },
    })
    await flushPromises()

    const likeButton = wrapper.get('[data-testid="like-message-81"]')
    const dislikeButton = wrapper.get('[data-testid="dislike-message-81"]')
    await likeButton.trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      3,
      '/api/public/v1/messages/81/feedback',
      expect.objectContaining({
        method: 'PUT',
        headers: expect.objectContaining({
          'X-HaozGPT-Session-Token': 'session-token',
        }),
        body: JSON.stringify({
          feedbackType: 'LIKE',
          category: null,
          content: null,
        }),
      }),
    )
    expect(likeButton.attributes('aria-pressed')).toBe('true')

    await dislikeButton.trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      4,
      '/api/public/v1/messages/81/feedback',
      expect.objectContaining({
        method: 'PUT',
        body: JSON.stringify({
          feedbackType: 'DISLIKE',
          category: null,
          content: null,
        }),
      }),
    )
    expect(dislikeButton.attributes('aria-pressed')).toBe('true')
    expect(likeButton.attributes('aria-pressed')).toBe('false')
  })

  it('停止生成时先请求服务端取消公开运行', async () => {
    let streamController: ReadableStreamDefaultController<Uint8Array> | undefined
    const stream = new ReadableStream<Uint8Array>({
      start(controller) {
        streamController = controller
      },
    })
    const channel = {
      channelKey: 'web-key',
      name: '官网咨询',
      channelType: 'WEB',
      agentId: 3,
      agentName: '客服助手',
      suggestedQuestions: [],
      accessPolicy: 'ANONYMOUS',
    }
    const conversation = {
      id: 44,
      channelKey: 'web-key',
      agentId: 3,
      agentName: '客服助手',
      publicationVersion: 2,
      title: '新对话',
      sessionToken: 'session-token',
      expiresAt: '2026-09-19T08:00:00Z',
      suggestedQuestions: [],
      messages: [],
      createdAt: '2026-08-20T08:00:00Z',
      updatedAt: '2026-08-20T08:00:00Z',
    }
    fetchMock
      .mockResolvedValueOnce(jsonResponse(channel))
      .mockResolvedValueOnce(jsonResponse(conversation, 201))
      .mockResolvedValueOnce(new Response(stream, {
        headers: { 'Content-Type': 'text/event-stream' },
      }))
      .mockResolvedValueOnce(jsonResponse({ runId: 91, status: 'CANCELLING' }))
      .mockResolvedValueOnce(jsonResponse({
        ...conversation,
        messages: [{
          id: 81,
          role: 'ASSISTANT',
          content: '生成已停止',
          status: 'stopped',
          runId: 91,
          citations: [],
        }],
      }))
    const wrapper = mount(PublicChatView, {
      attachTo: document.body,
      props: { channelKey: 'web-key' },
    })
    await flushPromises()
    await wrapper.get('textarea[name="portalMessage"]').setValue('生成一段长回答')
    await wrapper.get('[data-testid="chat-composer-form"]').trigger('submit')
    streamController?.enqueue(new TextEncoder().encode(
      'event: run_started\ndata: {"runId":91}\n\n',
    ))
    await vi.waitFor(() => expect(wrapper.find('.chat-composer__stop').exists()).toBe(true))
    await wrapper.get('.chat-composer__stop').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      4,
      '/api/public/v1/channels/web-key/conversations/44/runs/91/stop',
      expect.objectContaining({
        method: 'POST',
        headers: expect.objectContaining({
          'X-HaozGPT-Session-Token': 'session-token',
        }),
      }),
    )
    expect(wrapper.text()).toContain('已停止生成')
  })

  it('轻身份渠道读取配置后等待访客提交身份', async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse({
        channelKey: 'identity-key',
        name: '员工咨询',
        channelType: 'H5',
        agentId: 3,
        agentName: '员工助手',
        suggestedQuestions: [],
        accessPolicy: 'LIGHT_IDENTITY',
      }))
      .mockResolvedValueOnce(jsonResponse({
        id: 45,
        channelKey: 'identity-key',
        agentId: 3,
        agentName: '员工助手',
        publicationVersion: 2,
        title: '新对话',
        sessionToken: 'identity-token',
        expiresAt: '2026-09-19T08:00:00Z',
        suggestedQuestions: [],
        messages: [],
        createdAt: '2026-08-20T08:00:00Z',
        updatedAt: '2026-08-20T08:00:00Z',
      }, 201))

    const wrapper = mount(PublicChatView, {
      attachTo: document.body,
      props: { channelKey: 'identity-key' },
    })
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(wrapper.find('[data-testid="public-identity-form"]').exists()).toBe(true)
    await wrapper.get('input[name="subjectDisplayName"]').setValue('张三')
    await wrapper.get('[data-testid="public-identity-form"]').trigger('submit')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      '/api/public/v1/channels/identity-key/conversations',
      expect.objectContaining({
        method: 'POST',
        body: expect.stringContaining('"subjectDisplayName":"张三"'),
      }),
    )
    expect(wrapper.find('[data-testid="chat-composer-form"]').exists()).toBe(true)
  })
})
