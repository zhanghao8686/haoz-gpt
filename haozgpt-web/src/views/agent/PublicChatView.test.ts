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
})
