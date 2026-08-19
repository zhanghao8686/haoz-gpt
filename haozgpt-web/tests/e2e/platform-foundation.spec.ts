import { expect, test, type Page, type Route } from '@playwright/test'
import { mkdir } from 'node:fs/promises'
import { resolve } from 'node:path'

interface Model {
  id: number
  name: string
  capability: 'CHAT' | 'EMBEDDING' | 'RERANK'
  modelName: string
  embeddingDimension?: number
  status: 'ENABLED'
}

interface Provider {
  id: number
  name: string
  providerType: 'OPENAI_COMPATIBLE'
  baseUrl: string
  apiKeyConfigured: boolean
  status: 'ENABLED'
  models: Model[]
}

interface KnowledgeBase {
  id: number
  name: string
  description: string
  embeddingModelConfigId: number
  embeddingModelName: string
  status: 'ACTIVE'
  activeIndexVersion?: number
  embeddingRebuildStatus: 'IDLE'
}

interface KnowledgeDocument {
  id: number
  knowledgeBaseId: number
  fileName: string
  contentType: string
  contentSize: number
  processingStatus: 'AVAILABLE'
  retryable: false
  chunkCount: number
  activeIndexVersion: number
  attemptCount: number
  maxAttempts: number
  updatedAt: string
}

interface Agent {
  id: number
  name: string
  description: string
  status: 'DRAFT'
  modelConfigId: number
  systemPrompt: string
  draftVersion: number
  knowledgeBaseIds: number[]
  updatedAt: string
}

interface Publication {
  id: number
  agentId: number
  name: string
  description: string
  versionNo: number
  draftWorkflowVersion: number
  status: 'PUBLISHED'
  publishedAt: string
}

interface Citation {
  documentId: number
  documentName: string
  headingPath: string
  chunkId: number
  position: number
  indexVersion: number
}

interface ConversationMessage {
  id: number
  role: 'USER' | 'ASSISTANT'
  content: string
  createdAt: string
  runId?: number
  citations: Citation[]
}

interface Conversation {
  id: number
  title: string
  agentId: number
  agentName: string
  publicationVersion: number
  createdAt: string
  updatedAt: string
  messages: ConversationMessage[]
}

interface UsageRecord {
  id: number
  agentId: number
  agentName: string
  workflowSource: 'DRAFT' | 'PUBLISHED'
  workflowVersion: number
  status: 'SUCCEEDED'
  startedAt: string
  durationMs: number
  requestId: string
}

interface ApiState {
  loggedIn: boolean
  logoutShouldFail?: boolean
  profile: {
    id: number
    username: string
    displayName: string
    status: 'ENABLED'
    createdAt: string
    lastLoginAt: string
  }
  provider?: Provider
  knowledgeBase?: KnowledgeBase
  documents: KnowledgeDocument[]
  agent?: Agent
  workflow?: Record<string, unknown>
  publication?: Publication
  conversations: Conversation[]
  usageRecords: UsageRecord[]
  apiTokens: Record<string, unknown>[]
  nextConversationId: number
  nextMessageId: number
  nextRunId: number
  adminSessionRequests: number
  requestedPaths: string[]
  failNextPortalRun?: boolean
}

const savedWorkflow = {
  schemaVersion: 1,
  nodes: [
    {
      id: 'start',
      type: 'START',
      name: '流程开始',
      position: { x: 90, y: 270 },
      config: { inputVariables: [] },
    },
    {
      id: 'knowledge',
      type: 'KNOWLEDGE',
      name: '知识库检索',
      position: { x: 390, y: 270 },
      config: {
        knowledgeBaseIds: [11],
        retrievalMode: 'HYBRID',
        queryOptimization: true,
        citationTokenBudget: 3000,
      },
    },
    {
      id: 'llm',
      type: 'LLM',
      name: '生成回答',
      position: { x: 690, y: 270 },
      config: {
        modelConfigId: 7,
        prompt: '根据知识库上下文回答。',
        temperature: 0.3,
        stream: true,
      },
    },
    {
      id: 'end',
      type: 'END',
      name: '回复用户',
      position: { x: 990, y: 270 },
      config: { outputTemplate: '{{llm.output}}' },
    },
  ],
  edges: [
    {
      id: 'edge-start-knowledge',
      sourceNodeId: 'start',
      sourcePort: 'output',
      targetNodeId: 'knowledge',
      targetPort: 'input',
    },
    {
      id: 'edge-knowledge-llm',
      sourceNodeId: 'knowledge',
      sourcePort: 'output',
      targetNodeId: 'llm',
      targetPort: 'input',
    },
    {
      id: 'edge-llm-end',
      sourceNodeId: 'llm',
      sourcePort: 'output',
      targetNodeId: 'end',
      targetPort: 'input',
    },
  ],
}

const citation: Citation = {
  documentId: 51,
  documentName: 'guide.md',
  headingPath: '快速开始',
  chunkId: 42,
  position: 3,
  indexVersion: 1,
}

/**
 * 返回 JSON 接口响应。
 *
 * @param route Playwright 路由
 * @param body 响应体
 * @param status HTTP 状态码
 */
async function fulfillJson(route: Route, body: unknown, status = 200): Promise<void> {
  await route.fulfill({
    status,
    contentType: 'application/json',
    body: JSON.stringify(body),
  })
}

/**
 * 返回 Problem Details 错误。
 *
 * @param route Playwright 路由
 * @param status HTTP 状态码
 * @param type 稳定错误类型
 * @param detail 错误说明
 */
async function fulfillProblem(
  route: Route,
  status: number,
  type: string,
  detail: string,
): Promise<void> {
  await fulfillJson(route, {
    type,
    title: detail,
    status,
    detail,
    requestId: `e2e-${status}`,
  }, status)
}

/**
 * 返回完整 SSE 事件流。
 *
 * @param route Playwright 路由
 * @param events 事件名称和数据
 */
async function fulfillSse(
  route: Route,
  events: Array<[string, Record<string, unknown>]>,
): Promise<void> {
  const body = events
    .map(([event, data]) => `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`)
    .join('')
  await route.fulfill({
    status: 200,
    contentType: 'text/event-stream',
    body,
  })
}

/**
 * 创建空白管理 API 状态。
 *
 * @return 管理 API 状态
 */
function createApiState(): ApiState {
  return {
    loggedIn: false,
    profile: {
      id: 1,
      username: 'admin',
      displayName: '管理员',
      status: 'ENABLED',
      createdAt: '2026-08-01T08:00:00Z',
      lastLoginAt: '2026-08-18T08:00:00Z',
    },
    documents: [],
    conversations: [],
    usageRecords: [],
    apiTokens: [],
    nextConversationId: 101,
    nextMessageId: 1001,
    nextRunId: 5001,
    adminSessionRequests: 0,
    requestedPaths: [],
  }
}

/**
 * 为路由恢复和响应式测试预置完整平台数据。
 *
 * @return 已发布且存在历史会话的 API 状态
 */
function createCompleteApiState(): ApiState {
  const state = createApiState()
  state.loggedIn = true
  state.provider = {
    id: 1,
    name: '主模型服务',
    providerType: 'OPENAI_COMPATIBLE',
    baseUrl: 'https://models.example.com/v1',
    apiKeyConfigured: true,
    status: 'ENABLED',
    models: [
      {
        id: 7,
        name: '对话模型',
        capability: 'CHAT',
        modelName: 'qwen-plus',
        status: 'ENABLED',
      },
      {
        id: 8,
        name: '知识向量',
        capability: 'EMBEDDING',
        modelName: 'text-embedding-v3',
        embeddingDimension: 1024,
        status: 'ENABLED',
      },
    ],
  }
  state.knowledgeBase = {
    id: 11,
    name: '产品手册',
    description: '产品使用与排障资料',
    embeddingModelConfigId: 8,
    embeddingModelName: '知识向量',
    status: 'ACTIVE',
    activeIndexVersion: 1,
    embeddingRebuildStatus: 'IDLE',
  }
  state.documents = [{
    id: 51,
    knowledgeBaseId: 11,
    fileName: 'guide.md',
    contentType: 'text/markdown',
    contentSize: 28,
    processingStatus: 'AVAILABLE',
    retryable: false,
    chunkCount: 1,
    activeIndexVersion: 1,
    attemptCount: 1,
    maxAttempts: 3,
    updatedAt: '2026-08-18T08:10:00Z',
  }]
  state.agent = {
    id: 3,
    name: '客服助手',
    description: '回答产品问题',
    status: 'DRAFT',
    modelConfigId: 7,
    systemPrompt: '只根据可靠信息回答',
    draftVersion: 1,
    knowledgeBaseIds: [11],
    updatedAt: '2026-08-18T08:20:00Z',
  }
  state.workflow = savedWorkflow
  state.publication = {
    id: 21,
    agentId: 3,
    name: '客服助手',
    description: '回答产品问题',
    versionNo: 1,
    draftWorkflowVersion: 1,
    status: 'PUBLISHED',
    publishedAt: '2026-08-18T08:30:00Z',
  }
  state.conversations = [{
    id: 100,
    title: '产品怎么使用？',
    agentId: 3,
    agentName: '客服助手',
    publicationVersion: 1,
    createdAt: '2026-08-18T08:40:00Z',
    updatedAt: '2026-08-18T08:41:00Z',
    messages: [
      {
        id: 901,
        role: 'USER',
        content: '产品怎么使用？',
        citations: [],
        createdAt: '2026-08-18T08:40:00Z',
      },
      {
        id: 902,
        role: 'ASSISTANT',
        content: '## 可靠回答\n\n请先上传文档。',
        runId: 4900,
        citations: [citation],
        createdAt: '2026-08-18T08:41:00Z',
      },
    ],
  }]
  state.usageRecords = [{
    id: 4900,
    agentId: 3,
    agentName: '客服助手',
    workflowSource: 'PUBLISHED',
    workflowVersion: 1,
    status: 'SUCCEEDED',
    startedAt: '2026-08-18T08:40:00Z',
    durationMs: 64,
    requestId: 'portal-request-4900',
  }]
  return state
}

/**
 * 为本次运行返回真实节点、文本与去重引用事件。
 *
 * @param route Playwright 路由
 * @param runId 运行主键
 */
async function fulfillAgentRun(route: Route, runId: number): Promise<void> {
  await fulfillSse(route, [
    ['run_started', { runId, workflowVersion: 1 }],
    ['node_started', { nodeId: 'knowledge', nodeType: 'KNOWLEDGE' }],
    ['citation', { citation }],
    ['citation', { citation }],
    ['node_output', {
      nodeId: 'knowledge',
      nodeType: 'KNOWLEDGE',
      outputSummary: '命中 1 条可靠引用',
      durationMs: 18,
    }],
    ['node_started', { nodeId: 'llm', nodeType: 'LLM' }],
    ['text_delta', { nodeId: 'llm', delta: '## 可靠回答\n\n' }],
    ['text_delta', { nodeId: 'llm', delta: '请先上传文档。<script>alert(1)</script>' }],
    ['node_output', {
      nodeId: 'llm',
      nodeType: 'LLM',
      outputSummary: '已生成回答',
      durationMs: 42,
    }],
    ['run_completed', {
      runId,
      finalOutput: { output: '## 可靠回答\n\n请先上传文档。<script>alert(1)</script>' },
      durationMs: 64,
    }],
  ])
}

/**
 * 安装平台主流程使用的内存 API。
 *
 * @param page 浏览器页面
 * @param initialState 可选预置状态
 * @return 可供断言的接口状态
 */
async function installAdminApi(
  page: Page,
  initialState: ApiState = createApiState(),
): Promise<ApiState> {
  const state = initialState

  await page.route('**/api/**', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname
    const method = request.method()
    state.requestedPaths.push(`${method} ${path}`)

    if (path === '/api/admin/v1/auth/session') {
      state.adminSessionRequests += 1
      if (!state.loggedIn) {
        await fulfillProblem(route, 401, 'unauthenticated', '请先登录')
        return
      }
      await fulfillJson(route, {
        authenticated: true,
        user: {
          id: state.profile.id,
          username: state.profile.username,
          displayName: state.profile.displayName,
        },
      })
      return
    }

    if (path === '/api/admin/v1/auth/login' && method === 'POST') {
      state.loggedIn = true
      await fulfillJson(route, {
        authenticated: true,
        user: {
          id: state.profile.id,
          username: state.profile.username,
          displayName: state.profile.displayName,
        },
      })
      return
    }

    if (path === '/api/admin/v1/auth/logout' && method === 'POST') {
      if (state.logoutShouldFail) {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: '{',
        })
        return
      }
      state.loggedIn = false
      await route.fulfill({ status: 204 })
      return
    }

    if (path === '/api/admin/v1/account/profile' && method === 'GET') {
      await fulfillJson(route, state.profile)
      return
    }

    if (path === '/api/admin/v1/account/profile' && method === 'PUT') {
      const payload = request.postDataJSON() as { displayName: string }
      state.profile.displayName = payload.displayName
      await fulfillJson(route, state.profile)
      return
    }

    if (path === '/api/admin/v1/account/usage' && method === 'GET') {
      const range = url.searchParams.get('range') ?? '30D'
      const pageNumber = Number(url.searchParams.get('page') ?? 1)
      const size = Number(url.searchParams.get('size') ?? 20)
      await fulfillJson(route, {
        range,
        summary: {
          totalRuns: state.usageRecords.length,
          succeededRuns: state.usageRecords.length,
          failedRuns: 0,
          cancelledRuns: 0,
          averageDurationMs: state.usageRecords.length ? 64 : 0,
        },
        page: pageNumber,
        size,
        total: state.usageRecords.length,
        totalPages: state.usageRecords.length ? 1 : 0,
        records: state.usageRecords,
      })
      return
    }

    if (path === '/api/admin/v1/model-providers' && method === 'GET') {
      await fulfillJson(route, state.provider ? [state.provider] : [])
      return
    }

    if (path === '/api/admin/v1/model-providers' && method === 'POST') {
      state.provider = {
        id: 1,
        name: '本地模型服务',
        providerType: 'OPENAI_COMPATIBLE',
        baseUrl: 'https://models.example.com/v1',
        apiKeyConfigured: true,
        status: 'ENABLED',
        models: [],
      }
      await fulfillJson(route, state.provider, 201)
      return
    }

    if (path === '/api/admin/v1/model-providers/1/models' && method === 'POST') {
      const payload = request.postDataJSON() as Omit<Model, 'id' | 'status'>
      const model: Model = {
        id: payload.capability === 'CHAT' ? 7 : 8,
        ...payload,
        status: 'ENABLED',
      }
      state.provider?.models.push(model)
      await fulfillJson(route, model, 201)
      return
    }

    const modelTestMatch = path.match(/^\/api\/admin\/v1\/model-configs\/(\d+)\/test$/)
    if (modelTestMatch && method === 'POST') {
      const modelId = Number(modelTestMatch[1])
      const model = state.provider?.models.find(item => item.id === modelId)
      await fulfillJson(route, {
        success: true,
        detail: model?.capability === 'EMBEDDING'
          ? 'Embedding 模型连接成功'
          : '对话模型连接成功',
        ...(model?.embeddingDimension
          ? { actualEmbeddingDimension: model.embeddingDimension }
          : {}),
      })
      return
    }

    if (path === '/api/admin/v1/knowledge-bases' && method === 'GET') {
      await fulfillJson(route, state.knowledgeBase ? [state.knowledgeBase] : [])
      return
    }

    if (path === '/api/admin/v1/knowledge-bases' && method === 'POST') {
      const payload = request.postDataJSON() as {
        name: string
        description: string
        embeddingModelConfigId: number
      }
      state.knowledgeBase = {
        id: 11,
        ...payload,
        embeddingModelName: '知识向量',
        status: 'ACTIVE',
        embeddingRebuildStatus: 'IDLE',
      }
      await fulfillJson(route, state.knowledgeBase, 201)
      return
    }

    if (path === '/api/admin/v1/knowledge-bases/11' && method === 'GET') {
      if (!state.knowledgeBase) {
        await fulfillProblem(route, 404, 'knowledge-not-found', '知识库不存在')
        return
      }
      await fulfillJson(route, state.knowledgeBase)
      return
    }

    if (path === '/api/admin/v1/knowledge-bases/11/documents' && method === 'GET') {
      await fulfillJson(route, state.documents)
      return
    }

    if (path === '/api/admin/v1/knowledge-bases/11/documents' && method === 'POST') {
      const document: KnowledgeDocument = {
        id: 51,
        knowledgeBaseId: 11,
        fileName: 'guide.md',
        contentType: 'text/markdown',
        contentSize: 28,
        processingStatus: 'AVAILABLE',
        retryable: false,
        chunkCount: 1,
        activeIndexVersion: 1,
        attemptCount: 1,
        maxAttempts: 3,
        updatedAt: '2026-08-18T08:10:00Z',
      }
      state.documents = [document]
      if (state.knowledgeBase) {
        state.knowledgeBase.activeIndexVersion = 1
      }
      await fulfillJson(route, document, 201)
      return
    }

    if (path === '/api/admin/v1/knowledge-search' && method === 'POST') {
      await fulfillJson(route, {
        insufficient: false,
        citations: [{
          ...citation,
          content: 'HaozGPT 使用知识库为 Agent 提供可靠上下文。',
          tokenCount: 18,
          semanticScore: 0.92,
          keywordScore: 0.81,
          rrfScore: 0.032,
          finalScoreType: 'RRF',
        }],
      })
      return
    }

    if (path === '/api/admin/v1/agents' && method === 'GET') {
      await fulfillJson(route, state.agent ? [state.agent] : [])
      return
    }

    if (path === '/api/admin/v1/agents' && method === 'POST') {
      const payload = request.postDataJSON() as Omit<
        Agent,
        'id' | 'status' | 'draftVersion' | 'updatedAt'
      >
      state.agent = {
        id: 3,
        ...payload,
        status: 'DRAFT',
        draftVersion: 0,
        updatedAt: '2026-08-18T08:20:00Z',
      }
      await fulfillJson(route, state.agent, 201)
      return
    }

    if (path === '/api/admin/v1/agents/3' && method === 'GET') {
      if (!state.agent) {
        await fulfillProblem(route, 404, 'agent-not-found', 'Agent 不存在')
        return
      }
      await fulfillJson(route, state.agent)
      return
    }

    if (path === '/api/admin/v1/agents/3' && method === 'PUT') {
      state.agent = {
        ...state.agent!,
        ...(request.postDataJSON() as Partial<Agent>),
        updatedAt: '2026-08-18T08:22:00Z',
      }
      await fulfillJson(route, state.agent)
      return
    }

    if (path === '/api/admin/v1/tools' && method === 'GET') {
      await fulfillJson(route, [])
      return
    }

    if (path === '/api/admin/v1/skills' && method === 'GET') {
      await fulfillJson(route, [])
      return
    }

    if (path === '/api/admin/v1/agents/3/capabilities') {
      await fulfillJson(route, method === 'PUT'
        ? request.postDataJSON()
        : { toolIds: [], skillIds: [] })
      return
    }

    if (path === '/api/admin/v1/agents/3/workflow-draft' && method === 'GET') {
      if (!state.workflow) {
        await fulfillProblem(route, 404, 'workflow-not-found', '工作流草稿不存在')
        return
      }
      await fulfillJson(route, {
        version: state.agent?.draftVersion ?? 1,
        schemaVersion: 1,
        workflow: state.workflow,
      })
      return
    }

    if (path === '/api/admin/v1/agents/3/workflow-drafts' && method === 'POST') {
      const payload = request.postDataJSON() as { workflow: Record<string, unknown> }
      state.workflow = payload.workflow
      if (state.agent) {
        state.agent.draftVersion = 1
      }
      await fulfillJson(route, {
        version: 1,
        schemaVersion: 1,
        workflow: state.workflow,
      }, 201)
      return
    }

    if (path === '/api/admin/v1/agents/3/debug-runs' && method === 'POST') {
      const runId = state.nextRunId++
      state.usageRecords.unshift({
        id: runId,
        agentId: 3,
        agentName: state.agent?.name ?? '客服助手',
        workflowSource: 'DRAFT',
        workflowVersion: 1,
        status: 'SUCCEEDED',
        startedAt: '2026-08-18T08:25:00Z',
        durationMs: 64,
        requestId: `debug-request-${runId}`,
      })
      await fulfillAgentRun(route, runId)
      return
    }

    if (path === '/api/admin/v1/agents/3/publication' && method === 'GET') {
      if (!state.publication) {
        await fulfillProblem(route, 404, 'publication-not-found', 'Agent 尚未发布')
        return
      }
      await fulfillJson(route, state.publication)
      return
    }

    if (path === '/api/admin/v1/agents/3/publications' && method === 'POST') {
      state.publication = {
        id: 21,
        agentId: 3,
        name: state.agent?.name ?? '客服助手',
        description: state.agent?.description ?? '回答产品问题',
        versionNo: 1,
        draftWorkflowVersion: state.agent?.draftVersion ?? 1,
        status: 'PUBLISHED',
        publishedAt: '2026-08-18T08:30:00Z',
      }
      await fulfillJson(route, state.publication, 201)
      return
    }

    if (path === '/api/admin/v1/agents/3/api-tokens' && method === 'GET') {
      await fulfillJson(route, state.apiTokens)
      return
    }

    if (path === '/api/admin/v1/agents/3/api-tokens' && method === 'POST') {
      const created = {
        id: 31,
        agentId: 3,
        name: '验收 Token',
        prefix: 'hzg_acceptan',
        status: 'ACTIVE',
        createdAt: '2026-08-18T08:35:00Z',
        token: 'hzg_acceptance_plain_token',
      }
      state.apiTokens = [{ ...created, token: undefined }]
      await fulfillJson(route, created, 201)
      return
    }

    if (path === '/api/admin/v1/portal/agents' && method === 'GET') {
      await fulfillJson(route, state.publication ? [{
        id: state.publication.id,
        agentId: state.publication.agentId,
        name: state.publication.name,
        description: state.publication.description,
        versionNo: state.publication.versionNo,
        status: state.publication.status,
        publishedAt: state.publication.publishedAt,
      }] : [])
      return
    }

    if (path === '/api/admin/v1/portal/conversations' && method === 'GET') {
      await fulfillJson(route, {
        page: 1,
        size: 20,
        total: state.conversations.length,
        totalPages: state.conversations.length ? 1 : 0,
        items: [...state.conversations]
          .sort((left, right) => right.updatedAt.localeCompare(left.updatedAt))
          .map(({ messages: _messages, ...conversation }) => conversation),
      })
      return
    }

    if (path === '/api/admin/v1/portal/conversations' && method === 'POST') {
      if (!state.publication) {
        await fulfillProblem(route, 422, 'publication-unavailable', 'Agent 尚未发布')
        return
      }
      const now = `2026-08-18T08:${40 + state.conversations.length}:00Z`
      const conversation: Conversation = {
        id: state.nextConversationId++,
        title: '新对话',
        agentId: state.publication.agentId,
        agentName: state.publication.name,
        publicationVersion: state.publication.versionNo,
        createdAt: now,
        updatedAt: now,
        messages: [],
      }
      state.conversations.push(conversation)
      await fulfillJson(route, conversation, 201)
      return
    }

    const conversationMatch = path.match(
      /^\/api\/admin\/v1\/portal\/conversations\/(\d+)$/,
    )
    if (conversationMatch && method === 'GET') {
      const conversation = state.conversations.find(
        item => item.id === Number(conversationMatch[1]),
      )
      if (!conversation) {
        await fulfillProblem(route, 404, 'conversation-not-found', '会话不存在')
        return
      }
      await fulfillJson(route, conversation)
      return
    }

    if (conversationMatch && method === 'DELETE') {
      state.conversations = state.conversations.filter(
        item => item.id !== Number(conversationMatch[1]),
      )
      await route.fulfill({ status: 204 })
      return
    }

    const conversationRunMatch = path.match(
      /^\/api\/admin\/v1\/portal\/conversations\/(\d+)\/runs$/,
    )
    if (conversationRunMatch && method === 'POST') {
      const conversation = state.conversations.find(
        item => item.id === Number(conversationRunMatch[1]),
      )
      if (!conversation) {
        await fulfillProblem(route, 404, 'conversation-not-found', '会话不存在')
        return
      }
      const payload = request.postDataJSON() as { message: string }
      const runId = state.nextRunId++
      if (state.failNextPortalRun) {
        state.failNextPortalRun = false
        await fulfillSse(route, [
          ['run_started', { runId, workflowVersion: conversation.publicationVersion }],
          ['run_failed', {
            runId,
            errorType: 'model-unavailable',
            message: '模型服务暂时不可用',
            requestId: `retry-request-${runId}`,
            durationMs: 20,
          }],
        ])
        return
      }
      const createdAt = '2026-08-18T08:50:00Z'
      conversation.title = conversation.messages.length
        ? conversation.title
        : payload.message.slice(0, 40)
      conversation.updatedAt = createdAt
      conversation.messages.push(
        {
          id: state.nextMessageId++,
          role: 'USER',
          content: payload.message,
          citations: [],
          createdAt,
        },
        {
          id: state.nextMessageId++,
          role: 'ASSISTANT',
          content: '## 可靠回答\n\n请先上传文档。<script>alert(1)</script>',
          runId,
          citations: [citation],
          createdAt,
        },
      )
      state.usageRecords.unshift({
        id: runId,
        agentId: conversation.agentId,
        agentName: conversation.agentName,
        workflowSource: 'PUBLISHED',
        workflowVersion: conversation.publicationVersion,
        status: 'SUCCEEDED',
        startedAt: createdAt,
        durationMs: 64,
        requestId: `portal-request-${runId}`,
      })
      await fulfillAgentRun(route, runId)
      return
    }

    await fulfillProblem(route, 404, 'not-found', `未配置测试接口：${method} ${path}`)
  })

  return state
}

/**
 * 安装公开聊天页面使用的匿名 API。
 *
 * @param page 浏览器页面
 * @return 管理会话请求计数读取器
 */
async function installPublicApi(page: Page): Promise<() => number> {
  let adminSessionRequests = 0
  await page.route('**/api/**', async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path === '/api/admin/v1/auth/session') {
      adminSessionRequests += 1
    }
    if (path === '/api/public/v1/chat/3' && request.method() === 'GET') {
      await fulfillJson(route, {
        agentId: 3,
        name: '客服助手',
        description: '回答产品问题',
        versionNo: 1,
      })
      return
    }
    if (path === '/api/public/v1/chat/3/runs' && request.method() === 'POST') {
      await fulfillAgentRun(route, 7001)
      return
    }
    await fulfillProblem(route, 404, 'not-found', `未配置公开测试接口：${path}`)
  })
  return () => adminSessionRequests
}

/**
 * 使用测试管理员登录。
 *
 * @param page 浏览器页面
 */
async function login(page: Page): Promise<void> {
  await page.getByLabel('用户名').fill('admin')
  await page.getByLabel('密码').fill('acceptance-password')
  await page.getByRole('button', { name: '登录' }).click()
}

/**
 * 断言页面没有页面级横向溢出。
 *
 * @param page 浏览器页面
 */
async function expectNoPageOverflow(page: Page): Promise<void> {
  const metrics = await page.evaluate(() => ({
    clientWidth: document.documentElement.clientWidth,
    scrollWidth: document.documentElement.scrollWidth,
  }))
  expect(metrics.scrollWidth).toBeLessThanOrEqual(metrics.clientWidth)
}

test('管理员完成模型、知识库、Agent、门户和使用记录闭环', async ({ page }) => {
  const state = await installAdminApi(page)
  await page.goto('/')

  await expect(page.getByRole('heading', { name: '登录 HaozGPT' })).toBeVisible()
  await login(page)
  await expect(page).toHaveURL(/\/portal$/)
  await expect(page.getByRole('heading', { name: '开始一段新对话' })).toBeVisible()
  await expect(page.getByTestId('nav-portal')).toHaveAttribute('aria-current', 'page')

  await page.getByTestId('nav-account').click()
  await expect(page).toHaveURL(/\/account\/profile$/)
  const profileForm = page.getByTestId('profile-form')
  await profileForm.locator('input[name="displayName"]').fill('张浩')
  await profileForm.getByRole('button', { name: '保存资料' }).click()
  await expect(page.getByText('个人资料已保存')).toBeVisible()

  await page.getByTestId('account-nav-models').click()
  await expect(page.getByRole('heading', { name: '模型配置' })).toBeVisible()
  const providerForm = page.getByTestId('provider-form')
  await providerForm.locator('input[name="providerName"]').fill('本地模型服务')
  await providerForm.locator('input[name="baseUrl"]').fill('https://models.example.com/v1')
  await providerForm.locator('input[name="apiKey"]').fill('sk-acceptance-placeholder')
  await providerForm.getByRole('button', { name: '创建供应商' }).click()
  await expect(page.getByText('API Key 已配置')).toBeVisible()

  const modelForm = page.getByTestId('model-form')
  await modelForm.locator('input[name="modelName"]').fill('对话模型')
  await modelForm.locator('input[name="remoteModelName"]').fill('qwen-plus')
  await modelForm.getByRole('button', { name: '创建模型' }).click()
  await page.getByTestId('test-model-7').click()
  await expect(page.getByText('对话模型连接成功')).toBeVisible()

  await modelForm.locator('input[name="modelName"]').fill('知识向量')
  await modelForm.locator('select[name="capability"]').selectOption('EMBEDDING')
  await modelForm.locator('input[name="remoteModelName"]').fill('text-embedding-v3')
  await modelForm.locator('input[name="embeddingDimension"]').fill('1024')
  await modelForm.getByRole('button', { name: '创建模型' }).click()
  await page.getByTestId('test-model-8').click()
  await expect(page.getByText(/Embedding 模型连接成功.*实际维度 1024/)).toBeVisible()

  await page.getByTestId('nav-knowledge').click()
  await expect(page.getByRole('heading', { name: '知识库' })).toBeVisible()
  await page.getByTestId('new-knowledge-button').click()
  const knowledgeForm = page.getByTestId('knowledge-create-form')
  await knowledgeForm.locator('input[name="knowledgeName"]').fill('产品手册')
  await knowledgeForm.locator('textarea[name="knowledgeDescription"]')
    .fill('产品使用与排障资料')
  await knowledgeForm.locator('select[name="embeddingModelConfigId"]').selectOption('8')
  await knowledgeForm.getByRole('button', { name: '创建并导入文档' }).click()
  await expect(page).toHaveURL(/\/knowledge\/11\/datasets$/)

  await page.getByLabel('选择文档').setInputFiles({
    name: 'guide.md',
    mimeType: 'text/markdown',
    buffer: Buffer.from('# 快速开始\n\nHaozGPT 使用知识库回答问题。'),
  })
  await page.getByTestId('upload-form').getByRole('button', { name: '上传文档' }).click()
  await expect(page.getByRole('row').filter({ hasText: 'guide.md' })).toContainText('可用')
  await expect(page.getByRole('row').filter({ hasText: 'guide.md' })).toContainText('1')

  await page.getByTestId('knowledge-nav-search').click()
  await expect(page).toHaveURL(/\/knowledge\/11\/search$/)
  const retrievalForm = page.getByTestId('retrieval-form')
  await retrievalForm.locator('textarea[name="retrievalQuery"]').fill('HaozGPT 怎么使用知识库？')
  await retrievalForm.getByRole('button', { name: '开始检索' }).click()
  await expect(page.getByText('HaozGPT 使用知识库为 Agent 提供可靠上下文。')).toBeVisible()
  await expect(page.getByText('RRF 0.032').first()).toBeVisible()

  await page.getByTestId('nav-workbench').click()
  await expect(page.getByRole('heading', { name: '工作台' })).toBeVisible()
  await page.getByRole('link', { name: '创建 Agent' }).click()
  const agentForm = page.getByTestId('agent-create-form')
  await agentForm.locator('input[name="agentName"]').fill('客服助手')
  await agentForm.locator('input[name="agentDescription"]').fill('回答产品问题')
  await agentForm.locator('select[name="agentModelConfigId"]').selectOption('7')
  await agentForm.locator('textarea[name="agentSystemPrompt"]').fill('只根据可靠信息回答')
  await agentForm.getByRole('checkbox', { name: '产品手册' }).check()
  await agentForm.getByRole('button', { name: '创建并继续配置' }).click()
  await expect(page).toHaveURL(/\/workbench\/agents\/3\/settings$/)

  const configurationForm = page.getByTestId('agent-config-form')
  await configurationForm.locator('input[name="configAgentDescription"]')
    .fill('回答产品与售后问题')
  await configurationForm.getByRole('button', { name: '保存配置' }).click()
  await expect(page.getByText('Agent 配置已保存')).toBeVisible()

  await page.getByTestId('agent-nav-workflow').click()
  await expect(page).toHaveURL(/\/workbench\/agents\/3\/workflow$/)
  await expect(page.getByLabel('工作流画布')).toBeVisible()
  await expect(page.getByTestId('save-workflow-button')).toBeEnabled()
  await page.getByTestId('save-workflow-button').click()
  await expect(page.getByText('草稿 v1')).toBeVisible()

  await page.getByTestId('agent-nav-debug').click()
  await expect(page).toHaveURL(/\/workbench\/agents\/3\/debug$/)
  await page.getByLabel('输入消息').fill('怎么使用知识库？')
  await page.getByRole('button', { name: '发送消息' }).click()
  await expect(page.locator('.chat-markdown h2', { hasText: '可靠回答' })).toBeVisible()
  await expect(page.getByTestId('run-panel')).toContainText('检索知识')
  await expect(page.getByTestId('run-panel')).toContainText('18 ms')
  await expect(page.getByText('guide.md').first()).toBeVisible()
  await expect(page.locator('.chat-markdown script')).toHaveCount(0)

  await page.getByTestId('agent-nav-publish').click()
  await expect(page).toHaveURL(/\/workbench\/agents\/3\/publish$/)
  await page.getByRole('button', { name: '发布当前草稿' }).click()
  await expect(page.getByText('线上版本 v1')).toBeVisible()
  await page.getByLabel('Token 名称').fill('验收 Token')
  await page.getByTestId('api-token-form').getByRole('button', { name: '创建 Token' }).click()
  await expect(page.getByText('hzg_acceptance_plain_token')).toBeVisible()

  await page.getByTestId('nav-portal').click()
  await page.getByTestId('create-conversation-3').click()
  await expect(page).toHaveURL(/\/portal\/chats\/101$/)
  await expect(page.getByText('发布版本 v1')).toBeVisible()
  await page.getByLabel('输入消息').fill('正式门户如何使用知识库？')
  await page.getByRole('button', { name: '发送消息' }).click()
  await expect(page.locator('.chat-markdown h2', { hasText: '可靠回答' })).toBeVisible()
  await expect(page.getByTestId('run-panel')).toContainText('2 / 2 节点')
  await expect(page.getByText('guide.md').first()).toBeVisible()

  await page.reload()
  await expect(page).toHaveURL(/\/portal\/chats\/101$/)
  await expect(page.locator('.chat-message--user .chat-plain-text'))
    .toHaveText('正式门户如何使用知识库？')
  await expect(
    page.getByRole('article')
      .filter({ hasText: '可靠回答' })
      .getByRole('list', { name: '回答引用' }),
  ).toContainText('guide.md')

  await page.getByRole('link', { name: '新建对话' }).click()
  await page.getByTestId('create-conversation-3').click()
  await expect(page).toHaveURL(/\/portal\/chats\/102$/)
  await page.getByLabel('输入消息').fill('第二个会话')
  await page.getByRole('button', { name: '发送消息' }).click()
  await expect(page.getByRole('navigation', { name: '最近会话' })).toContainText('第二个会话')
  expect(state.conversations).toHaveLength(2)
  expect(state.conversations.every(item => item.publicationVersion === 1)).toBe(true)

  await page.getByTestId('nav-account').click()
  await page.getByTestId('account-nav-usage').click()
  await expect(page.getByRole('heading', { name: '使用记录' })).toBeVisible()
  await expect(page.getByLabel('运行汇总')).toContainText('3')
  await expect(page.getByRole('row').filter({ hasText: '客服助手' }).first())
    .toContainText('正式发布')
  await expect(page.getByRole('main')).not.toContainText('费用')
  await expect(page.getByRole('main')).not.toContainText('Token 用量')
})

test('深层路由登录回跳、刷新和浏览器前进后退保持资源上下文', async ({ page }) => {
  const state = createCompleteApiState()
  state.loggedIn = false
  await installAdminApi(page, state)

  await page.goto('/knowledge/11/search')
  await expect(page).toHaveURL(/\/login\?redirect=/)
  await login(page)
  await expect(page).toHaveURL(/\/knowledge\/11\/search$/)
  await expect(page.getByRole('heading', { name: '知识检索测试' })).toBeVisible()

  await page.goto('/workbench/agents/3/workflow')
  await expect(page.getByLabel('工作流画布')).toBeVisible()
  await page.reload()
  await expect(page).toHaveURL(/\/workbench\/agents\/3\/workflow$/)
  await expect(page.getByLabel('工作流画布')).toBeVisible()

  await page.getByTestId('agent-nav-debug').click()
  await expect(page).toHaveURL(/\/workbench\/agents\/3\/debug$/)
  await page.goBack()
  await expect(page).toHaveURL(/\/workbench\/agents\/3\/workflow$/)
  await page.goForward()
  await expect(page).toHaveURL(/\/workbench\/agents\/3\/debug$/)

  await page.goto('/workbench/agents/not-a-number/workflow')
  await expect(page.getByRole('heading', { name: '页面不存在' })).toBeVisible()
})

test('键盘主路径、减少动画和按路由请求范围保持可用', async ({ page }) => {
  const state = createCompleteApiState()
  await installAdminApi(page, state)
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/portal/chats/100')

  const workbenchNavigation = page.getByTestId('nav-workbench')
  await workbenchNavigation.focus()
  await expect(workbenchNavigation).toBeFocused()
  await expect(workbenchNavigation).toHaveCSS('outline-style', 'solid')
  await page.keyboard.press('Enter')
  await expect(page).toHaveURL(/\/workbench$/)

  state.requestedPaths.length = 0
  await page.goto('/account/profile')
  await expect(page.getByRole('heading', { name: '个人信息' })).toBeVisible()
  expect(state.requestedPaths).toContain('GET /api/admin/v1/account/profile')
  expect(state.requestedPaths.some(path =>
    path.includes('/agents')
    || path.includes('/knowledge-bases')
    || path.includes('/portal/conversations'),
  )).toBe(false)

  await page.goto('/portal/chats/100')
  const sidebarTransition = await page.locator('.portal-conversations').evaluate(element =>
    getComputedStyle(element).transitionDuration)
  expect(sidebarTransition).toBe('0s')

  const composer = page.getByLabel('输入消息')
  await composer.focus()
  await expect(composer).toBeFocused()
  await composer.fill('键盘发送测试')
  const sendButton = page.getByRole('button', { name: '发送消息' })
  await sendButton.focus()
  await expect(sendButton).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(page.locator('.chat-message--user .chat-plain-text').last())
    .toHaveText('键盘发送测试')
})

test('门户回答失败后保留请求标识并可从原问题重试', async ({ page }) => {
  const state = createCompleteApiState()
  state.failNextPortalRun = true
  await installAdminApi(page, state)
  await page.goto('/portal/chats/100')

  await page.getByLabel('输入消息').fill('先失败再重试')
  await page.getByRole('button', { name: '发送消息' }).click()
  const failure = page.locator('.chat-message__failure', { hasText: '模型服务暂时不可用' })
  await expect(failure).toContainText('retry-request-')

  const successfulAnswers = page.locator('.chat-message--assistant .chat-markdown h2', {
    hasText: '可靠回答',
  })
  const answerCountBeforeRetry = await successfulAnswers.count()
  await failure.getByRole('button', { name: '重试' }).click()
  await expect(successfulAnswers).toHaveCount(answerCountBeforeRetry + 1)
  await expect(successfulAnswers.last()).toBeVisible()
  await expect(page.locator('.chat-message--user .chat-plain-text').last())
    .toHaveText('先失败再重试')
})

const platformViewports = [
  { name: 'desktop-wide', width: 1440, height: 1024 },
  { name: 'desktop-compact', width: 1280, height: 800 },
  { name: 'mobile', width: 390, height: 844 },
]

for (const viewport of platformViewports) {
  test(`四区平台在 ${viewport.width}x${viewport.height} 保持可达且无页面级溢出`, async ({
    page,
  }, testInfo) => {
    const consoleErrors: string[] = []
    page.on('console', (message) => {
      if (message.type() === 'error') {
        consoleErrors.push(message.text())
      }
    })
    const apiState = createCompleteApiState()
    apiState.logoutShouldFail = viewport.width <= 720
    await installAdminApi(page, apiState)
    await page.setViewportSize({ width: viewport.width, height: viewport.height })

    const visualOutputDirectory = process.env.HAOZGPT_VISUAL_OUTPUT_DIR
      ? resolve(process.env.HAOZGPT_VISUAL_OUTPUT_DIR)
      : testInfo.outputPath('platform-experience')
    await mkdir(visualOutputDirectory, { recursive: true })

    const routes = [
      {
        path: '/portal/chats/100',
        testId: 'nav-portal',
        selector: '.portal-chat__header strong',
        expectedText: '客服助手',
      },
      {
        path: '/workbench',
        testId: 'nav-workbench',
        selector: '.workbench-home h1',
        expectedText: '工作台',
      },
      {
        path: '/knowledge/11/datasets',
        testId: 'nav-knowledge',
        selector: '.datasets-page h1',
        expectedText: '数据集',
      },
      {
        path: '/account/profile',
        testId: 'nav-account',
        selector: '.profile-page h1',
        expectedText: '个人信息',
      },
    ]

    for (const route of routes) {
      await page.goto(route.path)
      await expect(page.getByTestId(route.testId)).toHaveAttribute('aria-current', 'page')
      await expect(page.locator(route.selector)).toHaveText(route.expectedText)
      await expectNoPageOverflow(page)
    }

    await page.goto('/portal/chats/100')
    if (viewport.width <= 1100) {
      await expect(page.getByTestId('run-panel')).toBeHidden()
      await page.getByTestId('open-run-panel').click()
      await expect(page.getByTestId('run-panel')).toBeVisible()
      await page.getByRole('button', { name: '关闭运行详情' }).click()
      await expect(page.getByTestId('run-panel')).toBeHidden()
    } else {
      await expect(page.getByTestId('run-panel')).toBeVisible()
    }

    if (viewport.width <= 720) {
      await page.goto('/account/profile')
      const logoutButton = page.getByTestId('account-logout-button')
      await expect(logoutButton).toBeVisible()
      const logoutButtonBox = await logoutButton.boundingBox()
      expect(logoutButtonBox).not.toBeNull()
      expect(logoutButtonBox!.x).toBeGreaterThanOrEqual(0)
      expect(logoutButtonBox!.x + logoutButtonBox!.width).toBeLessThanOrEqual(viewport.width)

      await logoutButton.click()
      const logoutError = page.getByRole('alert')
      await expect(logoutError).toContainText('退出失败，请稍后重试')
      const logoutErrorBox = await logoutError.boundingBox()
      expect(logoutErrorBox).not.toBeNull()
      expect(logoutErrorBox!.x).toBeGreaterThanOrEqual(0)
      expect(logoutErrorBox!.x + logoutErrorBox!.width).toBeLessThanOrEqual(viewport.width)
      await expectNoPageOverflow(page)

      await page.goto('/portal/chats/100')
      const composerBox = await page.locator('.chat-composer').boundingBox()
      expect(composerBox).not.toBeNull()
      expect(composerBox!.y + composerBox!.height)
        .toBeGreaterThanOrEqual(viewport.height - 1)
      const conversationDrawer = page.getByRole('complementary', { name: '门户会话' })
      await expect(conversationDrawer).toBeHidden()
      await page.getByTestId('open-conversations').click()
      await expect(conversationDrawer).toBeVisible()
      await page.getByRole('button', { name: '关闭会话列表' }).first().click()
      await expect(conversationDrawer).toBeHidden()

      await page.goto('/workbench/agents/3/workflow')
      await page.getByTestId('mobile-workflow-panel-library').click()
      await expect(page.getByLabel('工作流节点库')).toBeVisible()
      await page.getByTestId('mobile-workflow-panel-canvas').click()
      await expect(page.getByLabel('工作流画布')).toBeVisible()
      await page.getByTestId('mobile-workflow-panel-inspector').click()
      await expect(page.getByLabel('节点配置')).toBeVisible()
      await expectNoPageOverflow(page)
    }

    await page.goto('/portal/chats/100')
    await page.screenshot({
      path: resolve(visualOutputDirectory, `${viewport.name}-portal.png`),
      fullPage: true,
    })
    await page.goto('/workbench/agents/3/workflow')
    await page.screenshot({
      path: resolve(visualOutputDirectory, `${viewport.name}-workflow.png`),
      fullPage: true,
    })

    expect(consoleErrors).toEqual([])
  })
}

test('公开聊天匿名运行并复用 Markdown、真实节点和引用展示', async ({ page }) => {
  const getAdminSessionRequests = await installPublicApi(page)
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/chat/3')

  await expect(page.getByRole('heading', { name: '客服助手', level: 1 })).toBeVisible()
  await expect(page.getByTestId('platform-shell')).toHaveCount(0)
  expect(getAdminSessionRequests()).toBe(0)

  await page.getByLabel('输入消息').fill('怎么使用知识库？')
  await page.getByRole('button', { name: '发送消息' }).click()
  await expect(page.locator('.chat-markdown h2', { hasText: '可靠回答' })).toBeVisible()
  await expect(page.locator('.chat-markdown script')).toHaveCount(0)
  await expect(page.getByText('guide.md').first()).toBeVisible()

  await page.getByRole('button', { name: '打开运行详情' }).click()
  await expect(page.getByTestId('run-panel')).toHaveClass(/run-transparency--open/)
  await expect(page.getByTestId('run-panel')).toContainText('检索知识')
  await expect(page.getByTestId('run-panel')).toContainText('18 ms')
  await expect(page.locator('.citation-list').first().getByRole('listitem')).toHaveCount(1)
  await expectNoPageOverflow(page)
})
