import DOMPurify from 'dompurify'
import { marked } from 'marked'
import { reactive, ref } from 'vue'
import { createUnauthorizedResponseHandler } from '../api'
import { consumeDebugEventStream, type DebugServerEvent } from '../views/agent/debugSse'

export type ChatMessageStatus = 'running' | 'completed' | 'stopped' | 'failed'
export type RunStatus = 'idle' | 'running' | 'completed' | 'stopped' | 'failed'
export type RunStepStatus = 'running' | 'succeeded' | 'failed'

export interface ChatCitation {
  documentId?: number
  documentName: string
  headingPath?: string
  pageNumber?: number
  chunkNumber?: number
  chunkId?: number | string
  position?: number | string
  indexVersion?: number | string
  matchedIndexType?: string
  matchedQuestion?: string
  matchedAnswer?: string
  content?: string
  contentPreview?: string
}

export interface ChatCitationGroup {
  key: string
  documentName: string
  citations: ChatCitation[]
}

export interface ChatMessage {
  id: string
  role: 'user' | 'assistant'
  content: string
  status: ChatMessageStatus
  citations: ChatCitation[]
  loadingStage?: string
  startedAt?: number
  durationMs?: number
  runId?: number
  requestId?: string
  error?: string
  createdAt?: string
  audioAttachments?: ChatAudioAttachment[]
}

export interface ChatAudioAttachment {
  id: number
  attachmentType: 'AUDIO_INPUT' | 'AUDIO_OUTPUT'
  contentType: string
  contentSize?: number
  durationMs?: number
  downloadUrl: string
}

export interface RunStep {
  nodeId: string
  nodeType: string
  label: string
  status: RunStepStatus
  summary?: string
  durationMs?: number
}

export interface RunIntent {
  intentCode: string
  method: string
  targetType: string
}

export interface KnowledgeUsage {
  knowledgeBaseId: number
  retrievedCount: number
  hitCount: number
  citationCount: number
  maximumScore?: number
}

export interface ToolConfirmation {
  toolCallId: number
  toolName: string
  riskLevel: string
  summary: string
  expiresAt?: string
  confirmationToken: string
}

export interface ToolConfirmationResult {
  toolCallId: number
  decision?: string
  status: string
}

export interface RunProjection {
  status: RunStatus
  runId?: number
  agentType?: string
  definitionVersion?: number
  workflowVersion?: number
  durationMs?: number
  error?: string
  errorType?: string
  failedNodeId?: string
  requestId?: string
  steps: RunStep[]
  citations: ChatCitation[]
  intent?: RunIntent
  knowledgeUsages: KnowledgeUsage[]
  pendingToolConfirmation?: ToolConfirmation
  lastToolConfirmation?: ToolConfirmationResult
}

export interface AgentRunRequest {
  endpoint: string
  body: Record<string, unknown> | FormData
  assistantMessage: ChatMessage
  credentials?: RequestCredentials
  headers?: Record<string, string>
}

class AgentRunResponseError extends Error {
  readonly status: number
  readonly errorType?: string
  readonly failedNodeId?: string
  readonly requestId?: string

  /**
   * 保存运行接口失败响应中的可定位信息。
   *
   * @param status HTTP 状态码
   * @param message 安全错误说明
   * @param errorType 稳定错误类型
   * @param failedNodeId 可选失败节点
   * @param requestId 请求标识
   */
  constructor(
    status: number,
    message: string,
    errorType?: string,
    failedNodeId?: string,
    requestId?: string,
  ) {
    super(message)
    this.name = 'AgentRunResponseError'
    this.status = status
    this.errorType = errorType
    this.failedNodeId = failedNodeId
    this.requestId = requestId
  }
}

/**
 * 创建一条等待流式填充的助手消息。
 *
 * @param id 页面内稳定消息标识
 * @return 助手消息
 */
export function createAssistantMessage(id: string): ChatMessage {
  return {
    id,
    role: 'assistant',
    content: '',
    status: 'running',
    citations: [],
    loadingStage: '正在分析问题',
    startedAt: Date.now(),
  }
}

/**
 * 创建一次运行的界面投影。
 *
 * @return 初始运行投影
 */
export function createRunProjection(): RunProjection {
  return {
    status: 'idle',
    steps: [],
    citations: [],
    knowledgeUsages: [],
  }
}

/**
 * 从服务端对象输出中提取可展示文本。
 *
 * @param value 服务端输出
 * @return 文本；无可展示字段时返回空字符串
 */
export function extractOutputText(value: unknown): string {
  if (typeof value === 'string' || typeof value === 'number') {
    return String(value)
  }
  if (!value || typeof value !== 'object' || Array.isArray(value)) {
    return ''
  }
  const output = value as Record<string, unknown>
  return extractOutputText(output.output ?? output.answer ?? output.text ?? output.content)
}

/**
 * 生成引用去重键。
 *
 * @param citation 引用
 * @return 稳定去重键
 */
export function citationKey(citation: ChatCitation): string {
  if (
    citation.documentId !== undefined
    && citation.chunkId !== undefined
    && citation.indexVersion !== undefined
  ) {
    return `${citation.documentId}:${citation.chunkId}:${citation.indexVersion}`
  }
  return [
    citationDocumentKey(citation),
    citation.chunkId ?? '',
    citation.position ?? '',
    citation.chunkNumber ?? '',
    citation.pageNumber ?? '',
    citation.headingPath ?? '',
    citation.contentPreview ?? '',
  ].join(':')
}

/**
 * 生成按文件维度归并引用的稳定键。
 *
 * @param citation 引用信息
 * @return 文件归并键
 */
export function citationDocumentKey(citation: ChatCitation): string {
  return citation.documentId !== undefined
    ? `document:${citation.documentId}`
    : `name:${citation.documentName}`
}

/**
 * 将多个分片引用归并为文件列表，保留文件内的分片顺序。
 *
 * @param citations 分片引用
 * @return 文件维度的引用分组
 */
export function groupCitationsByDocument(citations: ChatCitation[]): ChatCitationGroup[] {
  const groups = new Map<string, ChatCitationGroup>()
  citations.forEach(citation => {
    const key = citationDocumentKey(citation)
    const current = groups.get(key)
    if (current) {
      current.citations.push(citation)
      return
    }
    groups.set(key, {
      key,
      documentName: citation.documentName,
      citations: [citation],
    })
  })
  return [...groups.values()]
}

/**
 * 生成不同引用区域之间可互相定位的稳定元素标识。
 *
 * @param prefix 引用所在区域
 * @param citation 引用信息
 * @return DOM 元素标识
 */
export function citationElementId(prefix: string, citation: ChatCitation): string {
  return `${prefix}-${encodeURIComponent(citationKey(citation))}`
}

/**
 * 生成不暴露数据库主键的用户可读来源位置。
 *
 * @param citation 引用信息
 * @return 标题路径、页码和分片号；没有可靠位置时返回空字符串
 */
export function citationLocation(citation: ChatCitation): string {
  const locations: string[] = []
  if (citation.headingPath?.trim()) {
    locations.push(citation.headingPath.trim())
  }
  if (citation.pageNumber !== undefined && citation.pageNumber > 0) {
    locations.push(`第 ${citation.pageNumber} 页`)
  }
  const chunkNumber = citation.chunkNumber
    ?? (typeof citation.position === 'number' && citation.position >= 0
      ? citation.position + 1
      : undefined)
  if (chunkNumber !== undefined && chunkNumber > 0) {
    locations.push(`第 ${chunkNumber} 个分片`)
  }
  return locations.join(' · ')
}

/**
 * 将 Markdown 转换为净化后的 HTML。
 *
 * @param markdown Markdown 文本
 * @return 安全 HTML
 */
export function renderSafeMarkdown(markdown: string): string {
  try {
    const html = marked.parse(markdown, {
      async: false,
      breaks: true,
      gfm: true,
    })
    return DOMPurify.sanitize(html, {
      USE_PROFILES: { html: true },
    })
  } catch {
    return DOMPurify.sanitize(markdown)
  }
}

/**
 * 将一个 SSE 事件归并到当前助手消息和运行投影。
 *
 * @param message 当前助手消息
 * @param run 当前运行投影
 * @param serverEvent SSE 事件
 */
export function mergeAgentRunEvent(
  message: ChatMessage,
  run: RunProjection,
  serverEvent: DebugServerEvent,
): void {
  const { data } = serverEvent
  const eventType = serverEvent.event === 'message'
    ? text(data.eventType) || 'message'
    : serverEvent.event

  if (eventType === 'run_started') {
    run.status = 'running'
    run.runId = number(data.runId)
    run.agentType = optionalText(data.agentType)
    run.definitionVersion = number(data.definitionVersion)
    run.workflowVersion = number(data.workflowVersion)
    message.runId = run.runId
    message.loadingStage = '正在分析问题'
    return
  }

  if (eventType === 'node_started') {
    const nodeId = text(data.nodeId)
    const nodeType = text(data.nodeType)
    message.loadingStage = loadingStageForNode(nodeType)
    if (nodeId) {
      upsertRunStep(run, {
        nodeId,
        nodeType,
        label: nodeLabel(nodeType),
        status: 'running',
      })
    }
    return
  }

  if (eventType === 'node_output') {
    const nodeId = text(data.nodeId)
    const nodeType = text(data.nodeType)
    message.loadingStage = loadingStageForNode(nodeType, true)
    if (nodeType === 'KNOWLEDGE') {
      run.knowledgeUsages = knowledgeUsages(data.outputSummary ?? data.output)
    }
    if (nodeId) {
      upsertRunStep(run, {
        nodeId,
        nodeType,
        label: nodeLabel(nodeType),
        status: 'succeeded',
        summary: outputSummary(data.outputSummary ?? data.output),
        durationMs: number(data.durationMs),
      })
    }
    return
  }

  if (eventType === 'intent_detected') {
    run.intent = {
      intentCode: text(data.intentCode),
      method: text(data.method),
      targetType: text(data.targetType),
    }
    message.loadingStage = '已识别问题意图'
    upsertRunStep(run, {
      nodeId: 'intent-routing',
      nodeType: 'INTENT',
      label: '识别意图',
      status: 'succeeded',
      summary: `${run.intent.intentCode || '普通对话'} · ${run.intent.targetType || 'DEFAULT'}`,
    })
    return
  }

  if (eventType === 'knowledge_result') {
    run.knowledgeUsages = knowledgeUsages(data)
    message.loadingStage = '正在整理引用'
    return
  }

  if (eventType === 'tool_confirmation_required') {
    const toolCallId = number(data.toolCallId)
    const confirmationToken = text(data.confirmationToken)
    if (toolCallId === undefined || !confirmationToken) {
      return
    }
    run.pendingToolConfirmation = {
      toolCallId,
      toolName: text(data.toolName) || '受控工具',
      riskLevel: text(data.riskLevel) || 'UNKNOWN',
      summary: text(data.summary) || '工具需要人工确认后才能执行',
      expiresAt: optionalText(data.expiresAt),
      confirmationToken,
    }
    message.loadingStage = '等待确认工具调用'
    const nodeId = text(data.nodeId)
    if (nodeId) {
      upsertRunStep(run, {
        nodeId,
        nodeType: 'HTTP_TOOL',
        label: '等待工具确认',
        status: 'running',
        summary: run.pendingToolConfirmation.toolName,
      })
    }
    return
  }

  if (eventType === 'tool_confirmation_resolved') {
    const toolCallId = number(data.toolCallId)
    if (toolCallId === undefined) {
      return
    }
    run.lastToolConfirmation = {
      toolCallId,
      decision: optionalText(data.decision),
      status: text(data.status) || 'RESOLVED',
    }
    if (run.pendingToolConfirmation?.toolCallId === toolCallId) {
      run.pendingToolConfirmation = undefined
    }
    message.loadingStage = run.lastToolConfirmation.status === 'APPROVED'
      ? '工具已确认，正在继续执行'
      : '工具确认未通过'
    return
  }

  if (eventType === 'text_delta') {
    message.loadingStage = '正在生成回答'
    message.content += text(data.delta ?? data.text ?? data.content)
    return
  }

  if (eventType === 'citation') {
    message.loadingStage = '正在整理引用'
    const citationData = record(data.citation) ?? data
    const documentName = text(citationData.documentName)
    if (!documentName) {
      return
    }
    const citation: ChatCitation = {
      documentId: number(citationData.documentId),
      documentName,
      headingPath: optionalText(citationData.headingPath),
      pageNumber: number(citationData.pageNumber),
      chunkNumber: number(citationData.chunkNumber),
      chunkId: scalar(citationData.chunkId),
      position: scalar(citationData.position),
      indexVersion: scalar(citationData.indexVersion),
      matchedIndexType: optionalText(citationData.matchedIndexType),
      matchedQuestion: optionalText(citationData.matchedQuestion),
      matchedAnswer: optionalText(citationData.matchedAnswer),
      content: optionalText(citationData.content),
      contentPreview: optionalText(citationData.contentPreview),
    }
    addCitation(message.citations, citation)
    addCitation(run.citations, citation)
    return
  }

  if (eventType === 'node_failed') {
    const nodeId = text(data.nodeId)
    const nodeType = text(data.nodeType)
    if (nodeId) {
      run.failedNodeId = nodeId
      upsertRunStep(run, {
        nodeId,
        nodeType,
        label: nodeLabel(nodeType),
        status: 'failed',
        summary: optionalText(data.message),
        durationMs: number(data.durationMs),
      })
    }
    return
  }

  if (eventType === 'run_completed') {
    message.content ||= extractOutputText(data.finalOutput ?? data.output)
      || '本次运行没有返回内容'
    message.status = 'completed'
    message.loadingStage = undefined
    message.durationMs = number(data.durationMs)
    run.status = 'completed'
    run.durationMs = number(data.durationMs)
    return
  }

  if (eventType === 'run_cancelled') {
    message.status = 'stopped'
    message.loadingStage = undefined
    message.durationMs = number(data.durationMs)
    run.status = 'stopped'
    run.durationMs = number(data.durationMs)
    return
  }

  if (eventType === 'run_failed') {
    const error = text(data.message ?? data.detail) || '本次回答失败，请重试'
    message.status = 'failed'
    message.loadingStage = undefined
    message.durationMs = number(data.durationMs)
    message.error = error
    message.requestId = optionalText(data.requestId)
    run.status = 'failed'
    run.error = error
    run.errorType = optionalText(data.errorType)
    run.failedNodeId = optionalText(data.failedNodeId) ?? run.failedNodeId
    run.requestId = message.requestId
    run.durationMs = number(data.durationMs)
  }
}

/**
 * 组合一个可复用的 SSE Agent 运行器。
 *
 * @return 运行状态、启动和停止方法
 */
export function useAgentRun() {
  const isRunning = ref(false)
  const run = reactive(createRunProjection())
  let controller: AbortController | undefined

  /**
   * 启动一次 Agent SSE 运行。
   *
   * @param request 运行地址、请求体和待填充助手消息
   */
  async function start(request: AgentRunRequest): Promise<void> {
    if (isRunning.value) {
      return
    }
    resetRun(run)
    request.assistantMessage.status = 'running'
    request.assistantMessage.loadingStage = '正在分析问题'
    request.assistantMessage.startedAt ??= Date.now()
    request.assistantMessage.durationMs = undefined
    request.assistantMessage.error = undefined
    request.assistantMessage.requestId = undefined
    isRunning.value = true
    const activeController = new AbortController()
    const handleUnauthorizedResponse = createUnauthorizedResponseHandler()
    controller = activeController
    const startedAt = request.assistantMessage.startedAt ?? Date.now()
    const multipart = request.body instanceof FormData
    const requestBody: BodyInit = multipart
      ? request.body as FormData
      : JSON.stringify(request.body)

    try {
      const response = await fetch(request.endpoint, {
        method: 'POST',
        credentials: request.credentials ?? 'include',
        headers: {
          Accept: 'text/event-stream',
          ...(multipart ? {} : { 'Content-Type': 'application/json' }),
          ...request.headers,
        },
        body: requestBody,
        signal: activeController.signal,
      })
      if (controller !== activeController) {
        return
      }
      if (!response.ok) {
        handleUnauthorizedResponse(response.status)
        throw await responseError(response)
      }
      if (!response.body || !response.headers.get('content-type')?.includes('text/event-stream')) {
        throw new Error('运行接口未返回事件流')
      }

      await consumeDebugEventStream(
        response.body,
        activeController.signal,
        event => {
          if (controller === activeController) {
            mergeAgentRunEvent(request.assistantMessage, run, event)
          }
        },
      )
      if (controller !== activeController) {
        return
      }
      if (activeController.signal.aborted) {
        request.assistantMessage.status = 'stopped'
        request.assistantMessage.loadingStage = undefined
        run.status = 'stopped'
        return
      }
      if (!activeController.signal.aborted && request.assistantMessage.status === 'running') {
        throw new Error('回答连接提前结束')
      }
    } catch (error) {
      if (controller !== activeController) {
        return
      }
      if (activeController.signal.aborted) {
        request.assistantMessage.status = 'stopped'
        request.assistantMessage.loadingStage = undefined
        run.status = 'stopped'
      } else {
        const message = error instanceof Error ? error.message : '本次回答失败，请重试'
        const responseError = error instanceof AgentRunResponseError ? error : undefined
        request.assistantMessage.status = 'failed'
        request.assistantMessage.loadingStage = undefined
        request.assistantMessage.durationMs = undefined
        request.assistantMessage.error = message
        request.assistantMessage.requestId = responseError?.requestId
        run.status = 'failed'
        run.error = message
        run.errorType = responseError?.errorType
        run.failedNodeId = responseError?.failedNodeId
        run.requestId = responseError?.requestId
      }
    } finally {
      if (controller === activeController) {
        if (
          request.assistantMessage.status !== 'running'
          && request.assistantMessage.durationMs === undefined
        ) {
          request.assistantMessage.durationMs = Date.now() - startedAt
        }
        request.assistantMessage.loadingStage = request.assistantMessage.status === 'running'
          ? request.assistantMessage.loadingStage
          : undefined
        controller = undefined
        isRunning.value = false
      }
    }
  }

  /**
   * 从持久化助手消息恢复运行投影；未提供消息时清空投影。
   *
   * @param message 最近一条持久化助手消息
   */
  function restore(message?: ChatMessage): void {
    const activeController = controller
    controller = undefined
    activeController?.abort()
    isRunning.value = false

    const preserveCurrentRun = message?.runId !== undefined
      && run.status === message.status
      && run.runId === message.runId
    if (!preserveCurrentRun) {
      resetRun(run)
    }
    if (!message || (message.runId === undefined && !message.citations.length)) {
      return
    }
    if (!preserveCurrentRun) {
      run.status = message.status === 'running' ? 'stopped' : message.status
      run.runId = message.runId
      run.durationMs = message.durationMs
      run.error = message.error
      run.requestId = message.requestId
    }
    message.citations.forEach(citation => addCitation(run.citations, citation))
  }

  /**
   * 停止当前流式运行。
   */
  async function stop(beforeAbort?: () => Promise<void>): Promise<void> {
    try {
      await beforeAbort?.()
    } finally {
      controller?.abort()
    }
  }

  return {
    isRunning,
    run,
    restore,
    start,
    stop,
  }
}

/**
 * 将未知值转换为对象。
 *
 * @param value 未知值
 * @return 普通对象
 */
function record(value: unknown): Record<string, unknown> | undefined {
  return value && typeof value === 'object' && !Array.isArray(value)
    ? value as Record<string, unknown>
    : undefined
}

/**
 * 将未知值转换为文本。
 *
 * @param value 未知值
 * @return 文本
 */
function text(value: unknown): string {
  return typeof value === 'string' || typeof value === 'number' ? String(value) : ''
}

/**
 * 将可选未知值转换为文本。
 *
 * @param value 未知值
 * @return 可选文本
 */
function optionalText(value: unknown): string | undefined {
  return text(value) || undefined
}

/**
 * 将未知值转换为数字。
 *
 * @param value 未知值
 * @return 可选数字
 */
function number(value: unknown): number | undefined {
  const parsed = typeof value === 'number' ? value : Number(value)
  return Number.isFinite(parsed) ? parsed : undefined
}

/**
 * 保留可展示的标量字段。
 *
 * @param value 未知值
 * @return 字符串或数字
 */
function scalar(value: unknown): string | number | undefined {
  return typeof value === 'string' || typeof value === 'number' ? value : undefined
}

/**
 * 将节点类型转换为用户可理解的运行标签。
 *
 * @param nodeType 节点类型
 * @return 运行标签
 */
function nodeLabel(nodeType: string): string {
  return ({
    START: '理解输入',
    KNOWLEDGE: '检索知识',
    LLM: '生成回答',
    HTTP_TOOL: '调用工具',
    CONDITION: '判断条件',
    END: '整理回复',
  }[nodeType] ?? nodeType) || '运行节点'
}

/**
 * 将节点事件转换为回答 Loading 阶段。
 *
 * @param nodeType 节点类型
 * @param completed 是否已完成节点
 * @return Loading 阶段文案
 */
function loadingStageForNode(nodeType: string, completed = false): string {
  if (nodeType === 'KNOWLEDGE') {
    return completed ? '正在整理引用' : '正在检索知识库'
  }
  if (nodeType === 'LLM') {
    return '正在生成回答'
  }
  return completed ? '正在整理回答' : `正在处理${nodeLabel(nodeType)}`
}

/**
 * 将服务端脱敏摘要转换为短文本。
 *
 * @param value 脱敏摘要
 * @return 摘要文本
 */
function outputSummary(value: unknown): string | undefined {
  const direct = optionalText(value)
  if (direct) {
    return direct
  }
  const output = record(value)
  if (!output) {
    return undefined
  }
  if (output.summary) {
    return text(output.summary)
  }
  if (typeof output.citationCount === 'number') {
    return `命中 ${output.citationCount} 条引用`
  }
  return undefined
}

/**
 * 从知识节点安全摘要中提取库级使用事实。
 *
 * @param value 知识节点输出或摘要
 * @return 知识库使用事实
 */
function knowledgeUsages(value: unknown): KnowledgeUsage[] {
  const output = record(value)
  const rawUsages = Array.isArray(output?.knowledgeBaseUsages)
    ? output.knowledgeBaseUsages
    : Array.isArray(value)
      ? value
      : []
  return rawUsages.flatMap(item => {
    const usage = record(item)
    const knowledgeBaseId = number(usage?.knowledgeBaseId)
    if (knowledgeBaseId === undefined) {
      return []
    }
    return [{
      knowledgeBaseId,
      retrievedCount: number(usage?.retrievedCount) ?? 0,
      hitCount: number(usage?.hitCount) ?? 0,
      citationCount: number(usage?.citationCount) ?? 0,
      maximumScore: number(usage?.maximumScore),
    }]
  })
}

/**
 * 新增未出现过的引用。
 *
 * @param citations 引用列表
 * @param citation 待加入引用
 */
function addCitation(citations: ChatCitation[], citation: ChatCitation): void {
  const key = citationKey(citation)
  if (!citations.some(item => citationKey(item) === key)) {
    citations.push(citation)
  }
}

/**
 * 按节点标识新增或更新运行步骤。
 *
 * @param run 运行投影
 * @param step 节点步骤
 */
function upsertRunStep(run: RunProjection, step: RunStep): void {
  const current = run.steps.find(item => item.nodeId === step.nodeId)
  if (current) {
    Object.assign(current, step)
  } else {
    run.steps.push(step)
  }
}

/**
 * 将运行投影恢复到初始状态。
 *
 * @param run 运行投影
 */
function resetRun(run: RunProjection): void {
  Object.assign(run, {
    ...createRunProjection(),
    runId: undefined,
    agentType: undefined,
    definitionVersion: undefined,
    workflowVersion: undefined,
    durationMs: undefined,
    error: undefined,
    errorType: undefined,
    failedNodeId: undefined,
    requestId: undefined,
    intent: undefined,
    knowledgeUsages: [],
    pendingToolConfirmation: undefined,
    lastToolConfirmation: undefined,
  })
}

/**
 * 读取失败响应中的安全错误信息。
 *
 * @param response Fetch 响应
 * @return 结构化运行接口异常
 */
async function responseError(response: Response): Promise<AgentRunResponseError> {
  if (!response.headers.get('content-type')?.includes('json')) {
    return new AgentRunResponseError(
      response.status,
      `运行请求失败（${response.status}）`,
    )
  }
  const body = await response.json() as Record<string, unknown>
  const message = text(body.detail ?? body.title) || `运行请求失败（${response.status}）`
  return new AgentRunResponseError(
    response.status,
    message,
    normalizedErrorType(body.errorType ?? body.type),
    optionalText(body.failedNodeId),
    optionalText(body.requestId),
  )
}

/**
 * 从 Problem Details 类型或运行错误类型中提取稳定末段。
 *
 * @param value 错误类型
 * @return 稳定错误类型
 */
function normalizedErrorType(value: unknown): string | undefined {
  const rawType = text(value)
  return rawType.split(/[:/]/).filter(Boolean).at(-1) || undefined
}
