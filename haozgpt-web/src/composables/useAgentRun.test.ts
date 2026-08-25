import { afterEach, describe, expect, it, vi } from 'vitest'
import { setUnauthorizedHandler } from '../api'
import {
  createAssistantMessage,
  createRunProjection,
  mergeAgentRunEvent,
  renderSafeMarkdown,
  useAgentRun,
} from './useAgentRun'

describe('Agent 流式运行状态', () => {
  it('将文本增量、节点耗时和完成输出归并到同一条助手消息', () => {
    const message = createAssistantMessage('assistant-1')
    const run = createRunProjection()

    mergeAgentRunEvent(message, run, {
      event: 'run_started',
      data: {
        runId: 12,
        agentType: 'CONVERSATION',
        definitionVersion: 5,
        workflowVersion: 3,
      },
    })
    mergeAgentRunEvent(message, run, {
      event: 'node_started',
      data: { nodeId: 'knowledge', nodeType: 'KNOWLEDGE' },
    })
    expect(message.loadingStage).toBe('正在检索知识库')
    mergeAgentRunEvent(message, run, {
      event: 'text_delta',
      data: { nodeId: 'llm', nodeType: 'LLM', delta: '第一段' },
    })
    expect(message.loadingStage).toBe('正在生成回答')
    mergeAgentRunEvent(message, run, {
      event: 'text_delta',
      data: { nodeId: 'llm', nodeType: 'LLM', delta: '第二段' },
    })
    mergeAgentRunEvent(message, run, {
      event: 'node_output',
      data: {
        nodeId: 'knowledge',
        nodeType: 'KNOWLEDGE',
        durationMs: 180,
        outputSummary: { citationCount: 2 },
      },
    })
    mergeAgentRunEvent(message, run, {
      event: 'run_completed',
      data: { durationMs: 620, finalOutput: { output: '最终回答' } },
    })

    expect(message.content).toBe('第一段第二段')
    expect(message.status).toBe('completed')
    expect(message.loadingStage).toBeUndefined()
    expect(message.durationMs).toBe(620)
    expect(message.runId).toBe(12)
    expect(run.status).toBe('completed')
    expect(run.agentType).toBe('CONVERSATION')
    expect(run.definitionVersion).toBe(5)
    expect(run.durationMs).toBe(620)
    expect(run.steps).toEqual([
      expect.objectContaining({
        nodeId: 'knowledge',
        status: 'succeeded',
        durationMs: 180,
      }),
    ])
  })

  it('去重引用并在失败时保留已生成文本和请求标识', () => {
    const message = createAssistantMessage('assistant-2')
    const run = createRunProjection()
    const citation = {
      documentId: 4,
      documentName: '员工手册.pdf',
      chunkId: 9,
      indexVersion: 2,
      headingPath: '请假制度',
      position: '第 3 页',
      contentPreview: '员工请假应提前提交申请。',
    }

    mergeAgentRunEvent(message, run, {
      event: 'text_delta',
      data: { delta: '已生成内容' },
    })
    mergeAgentRunEvent(message, run, {
      event: 'citation',
      data: { citation },
    })
    mergeAgentRunEvent(message, run, {
      event: 'citation',
      data: { citation },
    })
    mergeAgentRunEvent(message, run, {
      event: 'run_failed',
      data: {
        message: '模型服务暂时不可用',
        errorType: 'model-unavailable',
        failedNodeId: 'llm',
        requestId: 'request-42',
        durationMs: 300,
      },
    })

    expect(message.content).toBe('已生成内容')
    expect(message.citations).toHaveLength(1)
    expect(message.citations[0]?.contentPreview).toBe('员工请假应提前提交申请。')
    expect(message.status).toBe('failed')
    expect(message.error).toBe('模型服务暂时不可用')
    expect(message.requestId).toBe('request-42')
    expect(run.status).toBe('failed')
    expect(run.errorType).toBe('model-unavailable')
    expect(run.failedNodeId).toBe('llm')
  })

  it('投影意图、知识库使用事实和工具人工确认状态', () => {
    const message = createAssistantMessage('assistant-confirm')
    const run = createRunProjection()

    mergeAgentRunEvent(message, run, {
      event: 'intent_detected',
      data: {
        intentCode: 'salary_question',
        method: 'RULE',
        targetType: 'KNOWLEDGE_QA',
      },
    })
    mergeAgentRunEvent(message, run, {
      event: 'node_output',
      data: {
        nodeId: 'knowledge',
        nodeType: 'KNOWLEDGE',
        output: {
          knowledgeBaseUsages: [{
            knowledgeBaseId: 21,
            retrievedCount: 8,
            hitCount: 2,
            citationCount: 1,
          }],
        },
      },
    })
    mergeAgentRunEvent(message, run, {
      event: 'tool_confirmation_required',
      data: {
        nodeId: 'tool',
        toolCallId: 91,
        toolName: '提交请假申请',
        riskLevel: 'HIGH',
        summary: '工具需要人工确认后才能执行',
        expiresAt: '2026-08-20T12:00:00Z',
        confirmationToken: 'once-token',
        status: 'PENDING',
      },
    })

    expect(run.intent).toEqual({
      intentCode: 'salary_question',
      method: 'RULE',
      targetType: 'KNOWLEDGE_QA',
    })
    expect(run.knowledgeUsages).toEqual([expect.objectContaining({
      knowledgeBaseId: 21,
      hitCount: 2,
    })])
    expect(run.pendingToolConfirmation).toEqual(expect.objectContaining({
      toolCallId: 91,
      confirmationToken: 'once-token',
    }))
    expect(message.loadingStage).toBe('等待确认工具调用')

    mergeAgentRunEvent(message, run, {
      event: 'tool_confirmation_resolved',
      data: {
        toolCallId: 91,
        decision: 'APPROVE',
        status: 'APPROVED',
      },
    })

    expect(run.pendingToolConfirmation).toBeUndefined()
    expect(run.lastToolConfirmation).toEqual({
      toolCallId: 91,
      decision: 'APPROVE',
      status: 'APPROVED',
    })
  })
})

describe('安全 Markdown', () => {
  it('保留常用 Markdown，同时移除脚本、事件属性和危险链接', () => {
    const html = renderSafeMarkdown(`
# 回答

| 项目 | 内容 |
| --- | --- |
| 状态 | 正常 |

[危险链接](javascript:alert(1))

<img src=x onerror="alert(1)">
<script>alert(1)</script>
`)

    expect(html).toContain('<h1>回答</h1>')
    expect(html).toContain('<table>')
    expect(html).not.toContain('<script')
    expect(html).not.toContain('onerror')
    expect(html).not.toContain('javascript:')
  })
})

describe('运行投影恢复', () => {
  afterEach(() => {
    setUnauthorizedHandler()
    vi.unstubAllGlobals()
  })

  it('受保护 SSE 返回 401 时复用统一未认证处理', async () => {
    const handleUnauthorized = vi.fn()
    setUnauthorizedHandler(handleUnauthorized)
    vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify({
      type: 'urn:haozgpt:problem:unauthenticated',
      title: '会话已失效',
      status: 401,
      detail: '请重新登录',
      requestId: 'request-401',
    }), {
      status: 401,
      headers: { 'Content-Type': 'application/problem+json' },
    })))
    const runner = useAgentRun()
    const message = createAssistantMessage('assistant-401')

    await runner.start({
      endpoint: '/api/admin/v1/agents/7/debug-runs',
      body: { message: '测试认证失效' },
      assistantMessage: message,
    })

    expect(handleUnauthorized).toHaveBeenCalledTimes(1)
    expect(message.status).toBe('failed')
    expect(message.requestId).toBe('request-401')
    expect(runner.run.errorType).toBe('unauthenticated')
  })

  it('工作流校验失败时保留错误类型和请求标识', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify({
      type: 'urn:haozgpt:problem:workflow-invalid',
      title: '工作流无效',
      status: 422,
      detail: '节点 llm 不可达',
      requestId: 'request-workflow',
    }), {
      status: 422,
      headers: { 'Content-Type': 'application/problem+json' },
    })))
    const runner = useAgentRun()
    const message = createAssistantMessage('assistant-workflow-invalid')

    await runner.start({
      endpoint: '/api/admin/v1/agents/7/debug-runs',
      body: { message: '测试无效工作流' },
      assistantMessage: message,
    })

    expect(message.status).toBe('failed')
    expect(message.error).toBe('节点 llm 不可达')
    expect(message.requestId).toBe('request-workflow')
    expect(runner.run.errorType).toBe('workflow-invalid')
  })

  it('语音运行使用 FormData 且不手动覆盖 multipart 边界', async () => {
    const multipartFetchMock = vi.fn(async (
      _input: RequestInfo | URL,
      _init?: RequestInit,
    ) => new Response(
      'event: run_completed\ndata: {"runId":12,"durationMs":20,"finalOutput":{"output":"完成"}}\n\n',
      { headers: { 'Content-Type': 'text/event-stream' } },
    ))
    vi.stubGlobal('fetch', multipartFetchMock)
    const runner = useAgentRun()
    const message = createAssistantMessage('assistant-voice')
    const body = new FormData()
    body.append('audio', new File(['voice'], 'question.webm', { type: 'audio/webm' }))

    await runner.start({
      endpoint: '/voice-runs',
      body,
      assistantMessage: message,
    })

    const request = multipartFetchMock.mock.calls[0]?.[1]
    expect(request?.body).toBe(body)
    expect(new Headers(request?.headers).has('Content-Type')).toBe(false)
    expect(message.status).toBe('completed')
  })

  it('停止流式运行后保留已接收文本并进入已停止状态', async () => {
    let streamController: ReadableStreamDefaultController<Uint8Array> | undefined
    const stream = new ReadableStream<Uint8Array>({
      start(controller) {
        streamController = controller
      },
    })
    vi.stubGlobal('fetch', vi.fn(async () => new Response(stream, {
      headers: { 'Content-Type': 'text/event-stream' },
    })))
    const runner = useAgentRun()
    const message = createAssistantMessage('assistant-stop')
    const startPromise = runner.start({
      endpoint: '/runs',
      body: { message: '测试停止' },
      assistantMessage: message,
    })

    streamController?.enqueue(new TextEncoder().encode(
      'event: text_delta\ndata: {"delta":"已生成内容"}\n\n',
    ))
    await vi.waitFor(() => expect(message.content).toBe('已生成内容'))
    runner.stop()
    await startPromise

    expect(message.content).toBe('已生成内容')
    expect(message.status).toBe('stopped')
    expect(runner.run.status).toBe('stopped')
    expect(runner.isRunning.value).toBe(false)
  })

  it('携带公开会话头，并在服务端停止完成后再中断本地事件流', async () => {
    let requestSignal: AbortSignal | undefined
    const stream = new ReadableStream<Uint8Array>()
    const fetchMock = vi.fn(async (_input: RequestInfo | URL, init?: RequestInit) => {
      requestSignal = init?.signal ?? undefined
      return new Response(stream, {
        headers: { 'Content-Type': 'text/event-stream' },
      })
    })
    vi.stubGlobal('fetch', fetchMock)
    const runner = useAgentRun()
    const message = createAssistantMessage('assistant-public-stop')
    const startPromise = runner.start({
      endpoint: '/public-runs',
      body: { message: '测试公开停止' },
      headers: { 'X-HaozGPT-Session-Token': 'session-token' },
      assistantMessage: message,
      credentials: 'omit',
    })
    await vi.waitFor(() => expect(fetchMock).toHaveBeenCalled())
    const stopRequest = vi.fn(async () => {
      expect(requestSignal?.aborted).toBe(false)
    })

    await runner.stop(stopRequest)
    await startPromise

    expect(fetchMock).toHaveBeenCalledWith(
      '/public-runs',
      expect.objectContaining({
        credentials: 'omit',
        headers: expect.objectContaining({
          'X-HaozGPT-Session-Token': 'session-token',
        }),
      }),
    )
    expect(stopRequest).toHaveBeenCalledOnce()
    expect(requestSignal?.aborted).toBe(true)
    expect(message.status).toBe('stopped')
  })

  it('将服务端取消事件归并为已停止终态', () => {
    const message = createAssistantMessage('assistant-cancelled')
    const run = createRunProjection()

    mergeAgentRunEvent(message, run, {
      event: 'run_cancelled',
      data: { runId: 12, durationMs: 260 },
    })

    expect(message.status).toBe('stopped')
    expect(message.durationMs).toBe(260)
    expect(message.loadingStage).toBeUndefined()
    expect(run.status).toBe('stopped')
    expect(run.durationMs).toBe(260)
  })

  it('从持久化助手消息恢复引用，并可清空为等待状态', () => {
    const runner = useAgentRun()
    const citation = {
      documentId: 4,
      documentName: '员工手册.pdf',
      chunkId: 9,
      indexVersion: 2,
      headingPath: '请假制度',
    }

    runner.restore({
      id: 'persisted-12',
      role: 'assistant',
      content: '历史回答',
      status: 'completed',
      citations: [citation],
      runId: 12,
    })

    expect(runner.run).toEqual(expect.objectContaining({
      status: 'completed',
      runId: 12,
      citations: [citation],
    }))

    runner.restore()

    expect(runner.run).toEqual(expect.objectContaining({
      status: 'idle',
      runId: undefined,
      citations: [],
    }))
  })

  it('从持久化失败消息恢复运行终态和请求标识', () => {
    const runner = useAgentRun()

    runner.restore({
      id: 'persisted-failed',
      role: 'assistant',
      content: '',
      status: 'failed',
      citations: [],
      runId: 22,
      error: '模型服务暂时不可用',
      requestId: 'request-22',
    })

    expect(runner.run).toEqual(expect.objectContaining({
      status: 'failed',
      runId: 22,
      error: '模型服务暂时不可用',
      requestId: 'request-22',
    }))
  })

  it('恢复历史投影后忽略已失效旧请求的结束状态', async () => {
    let rejectRequest: ((reason?: unknown) => void) | undefined
    vi.stubGlobal('fetch', vi.fn(() => new Promise<Response>((_, reject) => {
      rejectRequest = reject
    })))
    const runner = useAgentRun()
    const staleMessage = createAssistantMessage('stale-message')
    const startPromise = runner.start({
      endpoint: '/runs',
      body: { message: '旧问题' },
      assistantMessage: staleMessage,
    })
    await Promise.resolve()

    runner.restore({
      id: 'persisted-21',
      role: 'assistant',
      content: '已恢复回答',
      status: 'completed',
      citations: [{
        documentName: '制度.md',
        chunkId: 3,
        indexVersion: 1,
      }],
      runId: 21,
    })
    rejectRequest?.(new DOMException('Aborted', 'AbortError'))
    await startPromise

    expect(runner.isRunning.value).toBe(false)
    expect(runner.run.status).toBe('completed')
    expect(runner.run.runId).toBe(21)
    expect(runner.run.citations).toHaveLength(1)
  })
})
