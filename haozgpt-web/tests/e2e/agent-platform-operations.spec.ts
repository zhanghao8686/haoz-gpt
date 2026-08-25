import { expect, test, type Page, type Route } from '@playwright/test'

interface CapturedRequests {
  paths: string[]
  conversationDraft?: Record<string, unknown>
  capabilities?: Record<string, unknown>
  channel?: Record<string, unknown>
  apiKey?: Record<string, unknown>
  feedback?: Record<string, unknown>
  feedbackHandling?: Record<string, unknown>
  evaluationSample?: Record<string, unknown>
  evaluationRun?: Record<string, unknown>
  qualityTask?: Record<string, unknown>
  customerMessage?: Record<string, unknown>
  customerNote?: Record<string, unknown>
  archivePolicy?: Record<string, unknown>
  archiveRestore?: Record<string, unknown>
}

/**
 * 返回 JSON 接口响应。
 *
 * @param route Playwright 路由
 * @param body JSON 响应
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
 * 返回 Problem Details 响应。
 *
 * @param route Playwright 路由
 * @param status HTTP 状态码
 * @param detail 错误说明
 */
async function fulfillProblem(route: Route, status: number, detail: string): Promise<void> {
  await route.fulfill({
    status,
    contentType: 'application/problem+json',
    body: JSON.stringify({
      type: 'urn:haozgpt:problem:not-found',
      title: detail,
      status,
      detail,
      requestId: 'request-e2e',
    }),
  })
}

/**
 * 在浏览器内模拟可等待人工确认的真实 SSE。
 *
 * @param page 浏览器页面
 */
async function installStreamingFetch(page: Page): Promise<void> {
  await page.addInitScript(() => {
    const nativeFetch = window.fetch.bind(window)
    let streamController: ReadableStreamDefaultController<Uint8Array> | undefined
    const encoder = new TextEncoder()
    const sendEvent = (event: string, data: Record<string, unknown>): void => {
      streamController?.enqueue(encoder.encode(
        `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`,
      ))
    }

    window.fetch = async (input, init) => {
      const url = typeof input === 'string'
        ? input
        : input instanceof URL
          ? input.toString()
          : input.url
      if (url.endsWith('/debug-conversations/51/runs')) {
        return new Response(new ReadableStream<Uint8Array>({
          start(controller) {
            streamController = controller
            queueMicrotask(() => {
              sendEvent('run_started', {
                runId: 61,
                agentType: 'CONVERSATION',
                definitionVersion: 4,
              })
              sendEvent('intent_detected', {
                intentCode: 'leave_request',
                method: 'RULE',
                targetType: 'PROCESS_HANDLING',
              })
              sendEvent('node_output', {
                nodeId: 'knowledge',
                nodeType: 'KNOWLEDGE',
                output: {
                  knowledgeBaseUsages: [{
                    knowledgeBaseId: 21,
                    retrievedCount: 6,
                    hitCount: 2,
                    citationCount: 1,
                  }],
                },
              })
              sendEvent('tool_confirmation_required', {
                nodeId: 'tool',
                toolCallId: 91,
                toolName: '提交请假申请',
                riskLevel: 'HIGH',
                summary: '将代表当前用户提交请假申请',
                confirmationToken: 'once-token',
                status: 'PENDING',
              })
            })
          },
        }), {
          headers: { 'Content-Type': 'text/event-stream' },
        })
      }
      if (url.endsWith('/api/public/v1/tool-calls/91/confirmation')) {
        sendEvent('tool_confirmation_resolved', {
          toolCallId: 91,
          decision: 'APPROVE',
          status: 'APPROVED',
        })
        sendEvent('text_delta', { delta: '请假申请已提交。' })
        sendEvent('run_completed', { runId: 61, durationMs: 480 })
        streamController?.close()
        streamController = undefined
        return new Response(JSON.stringify({
          toolCallId: 91,
          confirmationStatus: 'APPROVED',
          callStatus: 'RUNNING',
          accepted: true,
        }), {
          headers: { 'Content-Type': 'application/json' },
        })
      }
      return nativeFetch(input, init)
    }
  })
}

/**
 * 安装 M1 主流程使用的内存 API。
 *
 * @param page 浏览器页面
 * @return 捕获到的保存请求
 */
async function installApi(page: Page): Promise<CapturedRequests> {
  const captured: CapturedRequests = { paths: [] }
  let enabled = true
  let channels = [{
    id: 31,
    channelKey: 'web-key',
    name: '官网咨询',
    channelType: 'WEB',
    agentId: 7,
    publicationMode: 'CURRENT',
    publicationVersion: 4,
    status: 'ENABLED',
    accessPolicy: 'ANONYMOUS',
    welcomeMessage: '你好，我可以回答制度问题。',
    fallbackMessage: '请稍后再试。',
    rateLimitPerMinute: 30,
    dailyQuota: 1000,
    ipAllowlist: [],
    domainAllowlist: [],
    configSchemaVersion: 1,
    config: {},
    secretConfigured: false,
    selfCheckStatus: 'UNTESTED',
    knowledgeBaseIds: [21],
    createdAt: '2026-08-20T08:00:00Z',
    updatedAt: '2026-08-20T08:00:00Z',
  }]
  let apiKeys = [{
    id: 41,
    name: '生产接入',
    prefix: 'hz_live_12ab',
    scopes: ['AGENT_CHAT'],
    agentIds: [7],
    knowledgeBaseIds: [],
    rateLimitPerMinute: 60,
    dailyQuota: 1000,
    ipAllowlist: [],
    status: 'ACTIVE',
    legacy: false,
    createdAt: '2026-08-20T08:00:00Z',
  }]
  let qualityFeedback = {
    id: 91,
    messageId: 81,
    conversationId: 71,
    agentId: 7,
    channelId: 31,
    subjectKeyHash: 'a'.repeat(64),
    feedbackType: 'DISLIKE',
    category: 'INACCURATE',
    content: '发薪日期不准确',
    handlingStatus: 'PENDING',
    handlingNote: null as string | null,
    optimizationStatus: 'PENDING',
    optimizationNote: null as string | null,
    handledByUserId: null as number | null,
    handledAt: null as string | null,
    createdAt: '2026-08-20T08:00:00Z',
    updatedAt: '2026-08-20T08:00:00Z',
  }
  const evaluationDataset = {
    id: 41,
    name: '制度问答基线',
    description: '核心制度问题',
    currentVersion: 2,
    status: 'ACTIVE',
  }
  let evaluationSamples = [{
    id: 51,
    datasetId: 41,
    question: '每月几号发薪？',
    expectedAnswer: '每月十号',
    knowledgeScope: {},
    tags: ['薪酬'],
    sourceFeedbackId: null as number | null,
    enabled: true,
  }]
  let evaluationStatus = 'PENDING'
  let qualityTask = {
    id: 71,
    title: '修正发薪日回答',
    agentId: 7,
    knowledgeBaseId: 21 as number | null,
    sourceType: 'FEEDBACK',
    sourceId: 91 as number | null,
    rootCause: '样本不足' as string | null,
    handlingSuggestion: '补充制度样本' as string | null,
    baselineScore: 0.4 as number | null,
    retestScore: null as number | null,
    retestEvaluationResultId: null as number | null,
    assigneeUserId: 1 as number | null,
    priority: 'HIGH',
    dueDate: '2026-08-30' as string | null,
    status: 'WAITING_RETEST',
    acceptanceRecord: null as string | null,
  }
  let customerServiceStatus = 'WAITING_HUMAN'
  let customerAssignedUserId: number | null = null
  let archivePolicies: Array<Record<string, unknown>> = []
  let archiveBatches: Array<Record<string, unknown>> = []
  let archiveItems = [{
    id: 91,
    batchId: 11,
    resourceType: 'AGENT_RUN',
    resourceId: '501',
    restoreOrder: 10,
    archiveObjectKey: 'agent-runs/11/items/10-AGENT_RUN-501.json',
    payloadSize: 1024,
    restoreStatus: 'NOT_REQUESTED',
    createdAt: '2026-08-22T01:05:00Z',
  }, {
    id: 92,
    batchId: 11,
    resourceType: 'AGENT_RUN',
    resourceId: '502',
    restoreOrder: 10,
    archiveObjectKey: 'agent-runs/11/items/10-AGENT_RUN-502.json',
    payloadSize: 1024,
    restoreStatus: 'NOT_REQUESTED',
    createdAt: '2026-08-22T01:05:00Z',
  }]
  const customerMessages = [{
    id: 81,
    role: 'USER',
    content: '退款什么时候到账？',
    senderUserId: null as number | null,
    createdAt: '2026-08-21T08:00:00Z',
  }]
  const customerRecords: Array<Record<string, unknown>> = []
  const customerConversation = () => ({
    id: 31,
    agentId: 7,
    agentName: '售后助手',
    channelId: 21,
    title: '退款咨询',
    subjectDisplayName: '访客 001',
    serviceStatus: customerServiceStatus,
    assignedUserId: customerAssignedUserId,
    updatedAt: '2026-08-21T08:00:00Z',
  })
  const evaluationRun = () => ({
    id: 61,
    datasetId: 41,
    datasetVersion: 3,
    agentId: 7,
    publicationVersion: 4,
    evaluationType: 'RULE',
    status: evaluationStatus,
    totalCount: 2,
    completedCount: 0,
    failedCount: 0,
    aggregateScore: null,
  })

  await page.route('**/api/**', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname
    const method = request.method()
    captured.paths.push(`${method} ${path}${url.search}`)

    if (path === '/api/admin/v1/auth/session') {
      await fulfillJson(route, {
        authenticated: true,
        user: { id: 1, username: 'admin', displayName: '管理员' },
      })
      return
    }
    if (
      path === '/api/admin/v1/operations/archive-resource-types'
      && method === 'GET'
    ) {
      await fulfillJson(route, ['AGENT_RUN', 'AGENT_MESSAGE'])
      return
    }
    if (
      path === '/api/admin/v1/operations/archive-policies'
      && method === 'GET'
    ) {
      await fulfillJson(route, {
        page: Number(url.searchParams.get('page') ?? 1),
        size: 20,
        total: archivePolicies.length,
        totalPages: archivePolicies.length ? 1 : 0,
        items: archivePolicies,
      })
      return
    }
    if (
      path === '/api/admin/v1/operations/archive-policies'
      && method === 'POST'
    ) {
      captured.archivePolicy = request.postDataJSON() as Record<string, unknown>
      const archivePolicy = {
        id: 1,
        storageType: 'MINIO',
        createdAt: '2026-08-22T01:00:00Z',
        updatedAt: '2026-08-22T01:00:00Z',
        ...captured.archivePolicy,
      }
      archivePolicies = [archivePolicy]
      await fulfillJson(route, archivePolicy, 201)
      return
    }
    if (
      path === '/api/admin/v1/operations/archive-policies/1/preview'
      && method === 'POST'
    ) {
      const archiveBatch = {
        id: 11,
        policyId: 1,
        policyName: '运行归档',
        resourceType: 'AGENT_RUN',
        status: 'PREVIEWED',
        rangeStart: '2026-06-01T00:00:00Z',
        rangeEnd: '2026-07-01T00:00:00Z',
        itemCount: 8,
        estimatedBytes: 2048,
        createdAt: '2026-08-22T01:00:00Z',
      }
      archiveBatches = [archiveBatch]
      await fulfillJson(route, archiveBatch, 201)
      return
    }
    if (
      path === '/api/admin/v1/operations/archive-batches'
      && method === 'GET'
    ) {
      await fulfillJson(route, {
        page: Number(url.searchParams.get('page') ?? 1),
        size: 20,
        total: archiveBatches.length,
        totalPages: archiveBatches.length ? 1 : 0,
        items: archiveBatches,
      })
      return
    }
    if (
      path === '/api/admin/v1/operations/archive-batches/11/execute'
      && method === 'POST'
    ) {
      archiveBatches = archiveBatches.map(batch => ({
        ...batch,
        status: 'SUCCEEDED',
        manifestBucket: 'haozgpt-archive',
        manifestObjectKey: 'agent-runs/11/manifest.json',
        operationTaskId: 71,
        verifiedAt: '2026-08-22T01:10:00Z',
        completedAt: '2026-08-22T01:11:00Z',
      }))
      await fulfillJson(route, archiveBatches[0])
      return
    }
    if (
      path === '/api/admin/v1/operations/archive-batches/11/items'
      && method === 'GET'
    ) {
      await fulfillJson(route, {
        page: Number(url.searchParams.get('page') ?? 1),
        size: Number(url.searchParams.get('size') ?? 100),
        total: archiveItems.length,
        totalPages: archiveItems.length ? 1 : 0,
        items: archiveItems,
      })
      return
    }
    if (
      path === '/api/admin/v1/operations/archive-batches/11/restore'
      && method === 'POST'
    ) {
      captured.archiveRestore = request.postDataJSON() as Record<string, unknown>
      const selectedIds = captured.archiveRestore.resourceIds as string[] | null
      archiveItems = archiveItems.map(item => selectedIds?.includes(item.resourceId)
        ? {
            ...item,
            restoreStatus: 'SUCCEEDED',
            restoredAt: '2026-08-22T01:12:00Z',
          }
        : item)
      await fulfillJson(route, {
        id: 72,
        taskType: 'ARCHIVE_RESTORE',
        status: 'PENDING',
      }, 201)
      return
    }
    if (path === '/api/admin/v1/agents' && method === 'GET') {
      await fulfillJson(route, {
        page: Number(url.searchParams.get('page') ?? 1),
        size: 20,
        total: 1,
        totalPages: 1,
        items: [{
          id: 7,
          agentType: 'CONVERSATION',
          name: '制度助手',
          description: '回答制度并办理申请',
          status: 'DRAFT',
          enabled,
          modelConfigId: 11,
          systemPrompt: '可靠回答',
          draftVersion: 4,
          knowledgeBaseIds: [21],
          updatedAt: '2026-08-20T10:00:00Z',
        }],
      })
      return
    }
    if (path === '/api/admin/v1/agents/7/publication') {
      await fulfillProblem(route, 404, 'Agent 尚未发布')
      return
    }
    if (path === '/api/admin/v1/agents/7/enabled' && method === 'PUT') {
      const payload = request.postDataJSON() as { enabled: boolean }
      enabled = payload.enabled
      await fulfillJson(route, { id: 7, enabled })
      return
    }
    if (path === '/api/admin/v1/agents/7' && method === 'GET') {
      await fulfillJson(route, {
        id: 7,
        agentType: 'CONVERSATION',
        name: '制度助手',
        description: '回答制度并办理申请',
        status: 'DRAFT',
        enabled,
        modelConfigId: 11,
        systemPrompt: '可靠回答',
        draftVersion: 4,
        knowledgeBaseIds: [21],
      })
      return
    }
    if (path === '/api/admin/v1/agents/7/conversation-draft' && method === 'GET') {
      await fulfillJson(route, {
        id: 7,
        agentType: 'CONVERSATION',
        name: '制度助手',
        description: '回答制度并办理申请',
        status: 'DRAFT',
        enabled,
        modelConfigId: 11,
        systemPrompt: '可靠回答',
        draftVersion: 4,
        knowledgeBaseIds: [21],
        openingMessage: '你好，我可以回答制度问题。',
        suggestedQuestions: ['固定发薪日是几号？'],
        retrievalMode: 'HYBRID',
        minimumRelevance: 0.5,
        citationTokenBudget: 1800,
        rerankModelConfigId: 31,
        queryOptimization: true,
        temperature: 0.3,
        contextMessageCount: 8,
        topK: 6,
        sortStrategy: 'PRIORITY_WEIGHTED',
        knowledgeBindings: [{
          knowledgeBaseId: 21,
          enabled: true,
          weight: 1.5,
          priority: 10,
          filterExpression: {},
        }],
        intentRoutingEnabled: true,
        intentModelConfigId: 11,
        fallbackPolicy: 'KNOWLEDGE_FIRST',
        fallbackMessage: '当前知识库没有可靠答案。',
      })
      return
    }
    if (path === '/api/admin/v1/agents/7/conversation-draft' && method === 'PUT') {
      captured.conversationDraft = request.postDataJSON() as Record<string, unknown>
      await fulfillJson(route, {
        id: 7,
        agentType: 'CONVERSATION',
        status: 'DRAFT',
        enabled,
        draftVersion: 5,
        ...captured.conversationDraft,
      })
      return
    }
    if (path === '/api/admin/v1/model-providers') {
      await fulfillJson(route, [{
        models: [
          { id: 11, name: 'Qwen Chat', capability: 'CHAT', status: 'ENABLED' },
          { id: 31, name: 'Qwen Rerank', capability: 'RERANK', status: 'ENABLED' },
        ],
      }])
      return
    }
    if (path === '/api/admin/v1/knowledge-bases') {
      await fulfillJson(route, [{ id: 21, name: '员工制度', status: 'ACTIVE' }])
      return
    }
    if (path === '/api/admin/v1/analytics/overview' && method === 'GET') {
      await fulfillJson(route, {
        knowledgeBaseCount: 4,
        documentCount: 38,
        questionCount: 120,
        successfulAnswerCount: 102,
        hitCount: 84,
        noHitCount: 18,
        modelCallCount: 109,
        averageDurationMs: 860,
        feedbackCount: 12,
        failedRunCount: 9,
        cancelledRunCount: 9,
      })
      return
    }
    if (path === '/api/admin/v1/quality/feedback' && method === 'GET') {
      await fulfillJson(route, { items: [qualityFeedback], total: 1 })
      return
    }
    if (path === '/api/admin/v1/quality/feedback' && method === 'PUT') {
      captured.feedbackHandling = request.postDataJSON() as Record<string, unknown>
      qualityFeedback = {
        ...qualityFeedback,
        handlingStatus: String(captured.feedbackHandling.handlingStatus),
        handlingNote: captured.feedbackHandling.handlingNote as string | null,
        optimizationStatus: String(captured.feedbackHandling.optimizationStatus),
        optimizationNote: captured.feedbackHandling.optimizationNote as string | null,
        handledByUserId: 1,
        handledAt: '2026-08-21T08:10:00Z',
        updatedAt: '2026-08-21T08:10:00Z',
      }
      await fulfillJson(route, qualityFeedback)
      return
    }
    if (path === '/api/admin/v1/quality/evaluation-datasets' && method === 'GET') {
      await fulfillJson(route, [evaluationDataset])
      return
    }
    if (
      path === '/api/admin/v1/quality/evaluation-datasets/41/samples'
      && method === 'GET'
    ) {
      await fulfillJson(route, evaluationSamples)
      return
    }
    if (
      path === '/api/admin/v1/quality/evaluation-datasets/41/samples'
      && method === 'POST'
    ) {
      captured.evaluationSample = request.postDataJSON() as Record<string, unknown>
      const sample = {
        id: 52,
        datasetId: 41,
        question: String(captured.evaluationSample.question),
        expectedAnswer: captured.evaluationSample.expectedAnswer as string | null,
        knowledgeScope: {},
        tags: captured.evaluationSample.tags as string[],
        sourceFeedbackId: captured.evaluationSample.sourceFeedbackId as number | null,
        enabled: Boolean(captured.evaluationSample.enabled),
      }
      evaluationSamples = [...evaluationSamples, sample]
      await fulfillJson(route, sample, 201)
      return
    }
    if (path === '/api/admin/v1/quality/evaluation-runs' && method === 'POST') {
      captured.evaluationRun = request.postDataJSON() as Record<string, unknown>
      evaluationStatus = 'PENDING'
      await fulfillJson(route, evaluationRun(), 201)
      return
    }
    if (
      path === '/api/admin/v1/quality/evaluation-runs/61/cancel'
      && method === 'POST'
    ) {
      evaluationStatus = 'CANCELLED'
      await fulfillJson(route, evaluationRun())
      return
    }
    if (path === '/api/admin/v1/quality/tasks' && method === 'GET') {
      await fulfillJson(route, { items: [qualityTask], total: 1 })
      return
    }
    if (path === '/api/admin/v1/quality/tasks/71' && method === 'PUT') {
      captured.qualityTask = request.postDataJSON() as Record<string, unknown>
      qualityTask = {
        ...qualityTask,
        title: String(captured.qualityTask.title),
        knowledgeBaseId: captured.qualityTask.knowledgeBaseId as number | null,
        rootCause: captured.qualityTask.rootCause as string | null,
        handlingSuggestion: captured.qualityTask.handlingSuggestion as string | null,
        baselineScore: captured.qualityTask.baselineScore as number | null,
        retestScore: captured.qualityTask.retestScore as number | null,
        retestEvaluationResultId:
          captured.qualityTask.retestEvaluationResultId as number | null,
        assigneeUserId: captured.qualityTask.assigneeUserId as number | null,
        priority: String(captured.qualityTask.priority),
        dueDate: captured.qualityTask.dueDate as string | null,
        status: String(captured.qualityTask.status),
        acceptanceRecord: captured.qualityTask.acceptanceRecord as string | null,
      }
      await fulfillJson(route, qualityTask)
      return
    }
    if (
      path === '/api/admin/v1/customer-service/conversations'
      && method === 'GET'
    ) {
      const requestedStatus = url.searchParams.get('status')
      const visible = requestedStatus
        ? requestedStatus === customerServiceStatus
        : ['WAITING_HUMAN', 'HUMAN'].includes(customerServiceStatus)
      await fulfillJson(route, {
        items: visible ? [customerConversation()] : [],
        total: visible ? 1 : 0,
      })
      return
    }
    if (
      path === '/api/admin/v1/customer-service/conversations/31'
      && method === 'GET'
    ) {
      await fulfillJson(route, {
        conversation: customerConversation(),
        messages: customerMessages,
        records: customerRecords,
      })
      return
    }
    if (
      path === '/api/admin/v1/customer-service/conversations/31/claim'
      && method === 'POST'
    ) {
      customerServiceStatus = 'HUMAN'
      customerAssignedUserId = 1
      customerRecords.push({
        id: 91,
        conversationId: 31,
        actionType: 'CLAIMED',
        operatorUserId: 1,
        fromStatus: 'WAITING_HUMAN',
        toStatus: 'HUMAN',
        note: null,
        metadata: {},
        createdAt: '2026-08-21T08:01:00Z',
      })
      await fulfillJson(route, customerConversation())
      return
    }
    if (
      path === '/api/admin/v1/customer-service/conversations/31/recommendations'
      && method === 'POST'
    ) {
      customerRecords.push({
        id: 92,
        conversationId: 31,
        actionType: 'RECOMMENDATION_GENERATED',
        operatorUserId: 1,
        fromStatus: null,
        toStatus: null,
        note: null,
        metadata: {},
        createdAt: '2026-08-21T08:02:00Z',
      })
      await fulfillJson(route, { draft: '退款预计三个工作日到账。' }, 201)
      return
    }
    if (
      path === '/api/admin/v1/customer-service/conversations/31/messages'
      && method === 'POST'
    ) {
      captured.customerMessage = request.postDataJSON() as Record<string, unknown>
      const customerMessage = {
        id: 82,
        role: 'HUMAN',
        content: String(captured.customerMessage.content),
        senderUserId: 1,
        createdAt: '2026-08-21T08:03:00Z',
      }
      customerMessages.push(customerMessage)
      await fulfillJson(route, customerMessage, 201)
      return
    }
    if (
      path === '/api/admin/v1/customer-service/conversations/31/notes'
      && method === 'POST'
    ) {
      captured.customerNote = request.postDataJSON() as Record<string, unknown>
      const customerRecord = {
        id: 93,
        conversationId: 31,
        actionType: 'NOTE_ADDED',
        operatorUserId: 1,
        fromStatus: null,
        toStatus: null,
        note: String(captured.customerNote.note),
        metadata: {},
        createdAt: '2026-08-21T08:04:00Z',
      }
      customerRecords.push(customerRecord)
      await fulfillJson(route, customerRecord, 201)
      return
    }
    if (
      path === '/api/admin/v1/customer-service/conversations/31/release'
      && method === 'POST'
    ) {
      customerServiceStatus = 'BOT'
      customerAssignedUserId = null
      customerRecords.push({
        id: 94,
        conversationId: 31,
        actionType: 'RELEASED',
        operatorUserId: 1,
        fromStatus: 'HUMAN',
        toStatus: 'BOT',
        note: null,
        metadata: {},
        createdAt: '2026-08-21T08:05:00Z',
      })
      await fulfillJson(route, customerConversation())
      return
    }
    if (path === '/api/admin/v1/channels' && method === 'GET') {
      await fulfillJson(route, {
        page: Number(url.searchParams.get('page') ?? 1),
        size: 20,
        total: channels.length,
        totalPages: channels.length ? 1 : 0,
        items: channels,
      })
      return
    }
    if (path === '/api/admin/v1/channels' && method === 'POST') {
      captured.channel = request.postDataJSON() as Record<string, unknown>
      channels = [...channels, {
        id: 32,
        channelKey: 'embed-key',
        publicationVersion: 4,
        status: 'ENABLED',
        secretConfigured: false,
        selfCheckStatus: 'UNTESTED',
        createdAt: '2026-08-20T09:00:00Z',
        updatedAt: '2026-08-20T09:00:00Z',
        ...captured.channel,
      }]
      await fulfillJson(route, channels.at(-1), 201)
      return
    }
    if (path === '/api/admin/v1/channels/31/self-check' && method === 'POST') {
      channels[0] = {
        ...channels[0],
        selfCheckStatus: 'SUCCEEDED',
        lastSelfCheckedAt: '2026-08-20T09:10:00Z',
      }
      await fulfillJson(route, {
        channelId: 31,
        status: 'SUCCEEDED',
        checkedAt: '2026-08-20T09:10:00Z',
      })
      return
    }
    if (path === '/api/admin/v1/open-platform/api-keys' && method === 'GET') {
      await fulfillJson(route, {
        page: Number(url.searchParams.get('page') ?? 1),
        size: 20,
        total: apiKeys.length,
        totalPages: apiKeys.length ? 1 : 0,
        items: apiKeys,
      })
      return
    }
    if (path === '/api/admin/v1/open-platform/api-keys' && method === 'POST') {
      captured.apiKey = request.postDataJSON() as Record<string, unknown>
      const created = {
        id: 42,
        prefix: 'hz_live_34cd',
        legacy: false,
        createdAt: '2026-08-20T09:20:00Z',
        ...captured.apiKey,
      }
      apiKeys = [...apiKeys, created as typeof apiKeys[number]]
      await fulfillJson(route, {
        ...created,
        apiKey: 'hz_live_once_only_secret',
      }, 201)
      return
    }
    if (path === '/api/admin/v1/open-platform/webhooks/deliveries') {
      await fulfillJson(route, {
        page: 1,
        size: 20,
        total: 1,
        totalPages: 1,
        items: [{
          id: 71,
          subscriptionId: 61,
          eventId: 'event-71',
          eventType: 'agent.run.completed',
          status: 'FAILED',
          attemptCount: 3,
          availableAt: '2026-08-20T10:00:00Z',
          httpStatus: 503,
          errorSummary: '目标服务暂不可用',
          createdAt: '2026-08-20T09:30:00Z',
          updatedAt: '2026-08-20T09:31:00Z',
        }],
      })
      return
    }
    if (path === '/api/admin/v1/open-platform/webhooks' && method === 'GET') {
      await fulfillJson(route, {
        page: 1,
        size: 20,
        total: 1,
        totalPages: 1,
        items: [{
          id: 61,
          apiKeyId: 41,
          name: '运行完成通知',
          callbackUrl: 'https://hooks.example.com/haozgpt',
          eventTypes: ['agent.run.completed'],
          allowedHosts: ['hooks.example.com'],
          status: 'ENABLED',
          createdAt: '2026-08-20T09:00:00Z',
          updatedAt: '2026-08-20T09:00:00Z',
        }],
      })
      return
    }
    if (path === '/api/admin/v1/open-platform/access-logs' && method === 'GET') {
      await fulfillJson(route, {
        page: 1,
        size: 20,
        total: 1,
        totalPages: 1,
        items: [{
          id: 81,
          accessType: 'OPEN_API',
          apiKeyId: 41,
          requestId: 'request-open-81',
          traceId: 'trace-open-81',
          httpMethod: 'POST',
          pathTemplate: '/api/open/v1/agents/{agentId}/runs',
          responseStatus: 403,
          riskLevel: 'HIGH',
          durationMs: 18,
          errorType: 'open-api-scope-denied',
          errorSummary: '当前 Key 缺少所需 Scope',
          createdAt: '2026-08-20T09:10:00Z',
        }],
      })
      return
    }
    if (path === '/api/public/v1/channels/web-key' && method === 'GET') {
      await fulfillJson(route, {
        channelKey: 'web-key',
        name: '官网咨询',
        channelType: 'WEB',
        agentId: 7,
        agentName: '制度助手',
        description: '回答制度问题',
        welcomeMessage: '你好，我可以回答制度问题。',
        suggestedQuestions: ['固定发薪日是几号？'],
        accessPolicy: 'ANONYMOUS',
      })
      return
    }
    if (
      path === '/api/public/v1/channels/web-key/conversations'
      && method === 'POST'
    ) {
      await fulfillJson(route, {
        id: 44,
        channelKey: 'web-key',
        agentId: 7,
        agentName: '制度助手',
        publicationVersion: 4,
        title: '新对话',
        sessionToken: 'session-token',
        expiresAt: '2026-09-19T08:00:00Z',
        welcomeMessage: '你好，我可以回答制度问题。',
        suggestedQuestions: ['固定发薪日是几号？'],
        messages: [],
        createdAt: '2026-08-20T09:00:00Z',
        updatedAt: '2026-08-20T09:00:00Z',
      }, 201)
      return
    }
    if (
      path === '/api/public/v1/channels/web-key/conversations/44'
      && method === 'GET'
    ) {
      await fulfillJson(route, {
        id: 44,
        channelKey: 'web-key',
        agentId: 7,
        agentName: '制度助手',
        publicationVersion: 4,
        title: '新对话',
        sessionToken: 'session-token',
        expiresAt: '2026-09-19T08:00:00Z',
        welcomeMessage: '你好，我可以回答制度问题。',
        suggestedQuestions: ['固定发薪日是几号？'],
        messages: [{
          id: 81,
          role: 'ASSISTANT',
          content: '固定发薪日为每月 10 日。',
          status: 'completed',
          runId: 91,
          citations: [],
        }],
        createdAt: '2026-08-20T09:00:00Z',
        updatedAt: '2026-08-20T09:00:00Z',
      })
      return
    }
    if (path === '/api/public/v1/messages/81/feedback' && method === 'PUT') {
      captured.feedback = request.postDataJSON() as Record<string, unknown>
      await fulfillJson(route, {
        id: 71,
        messageId: 81,
        feedbackType: captured.feedback.feedbackType,
      })
      return
    }
    if (path === '/api/public/v1/embed/web-key/session' && method === 'POST') {
      await fulfillJson(route, {
        channel: {
          channelKey: 'web-key',
          name: '官网咨询',
          channelType: 'EMBED',
          agentId: 7,
          agentName: '制度助手',
          suggestedQuestions: [],
          accessPolicy: 'ANONYMOUS',
        },
        conversation: {
          id: 45,
          channelKey: 'web-key',
          agentId: 7,
          agentName: '制度助手',
          publicationVersion: 4,
          title: '嵌入对话',
          sessionToken: 'embed-session-token',
          expiresAt: '2026-09-19T08:00:00Z',
          suggestedQuestions: [],
          messages: [],
          createdAt: '2026-08-20T09:00:00Z',
          updatedAt: '2026-08-20T09:00:00Z',
        },
        componentVersion: '1.0.0',
      }, 201)
      return
    }
    if (path === '/api/admin/v1/tools') {
      await fulfillJson(route, [{
        id: 41,
        name: '提交请假申请',
        status: 'ENABLED',
        riskLevel: 'HIGH',
        defaultConfirmationPolicy: 'EACH_CALL',
      }])
      return
    }
    if (path === '/api/admin/v1/agents/7/capabilities' && method === 'GET') {
      await fulfillJson(route, {
        toolIds: [41],
        tools: [{
          toolId: 41,
          confirmationPolicy: 'INHERIT',
          toolOrder: 0,
        }],
        skillIds: [],
      })
      return
    }
    if (path === '/api/admin/v1/agents/7/capabilities' && method === 'PUT') {
      captured.capabilities = request.postDataJSON() as Record<string, unknown>
      await fulfillJson(route, captured.capabilities)
      return
    }
    if (path === '/api/admin/v1/agents/7/intent-routes') {
      await fulfillJson(route, [])
      return
    }
    if (path === '/api/admin/v1/agents/7/debug-conversations' && method === 'POST') {
      await fulfillJson(route, {
        id: 51,
        title: '新对话',
        agentId: 7,
        draftVersion: 5,
      }, 201)
      return
    }
    if (path === '/api/admin/v1/tool-calls') {
      await fulfillJson(route, {
        total: 1,
        items: [{
          id: 91,
          runId: 61,
          agentId: 7,
          agentName: '制度助手',
          conversationId: 51,
          toolId: 41,
          toolName: '提交请假申请',
          requestId: 'request-91',
          traceId: 'trace-91',
          callStatus: 'SUCCEEDED',
          confirmationStatus: 'APPROVED',
          securityStatus: 'PASSED',
          riskLevel: 'HIGH',
          httpStatus: 200,
          durationMs: 260,
          createdAt: '2026-08-20T10:00:00Z',
        }],
      })
      return
    }
    await fulfillProblem(route, 404, `未配置测试接口：${method} ${path}`)
  })
  return captured
}

test('管理员完成 M1 智能体配置、人工确认调试和工具审计闭环', async ({ page }) => {
  page.on('dialog', dialog => dialog.accept())
  await installStreamingFetch(page)
  const captured = await installApi(page)

  await page.goto('/workbench')
  await expect(page.getByRole('heading', { name: '工作台' })).toBeVisible()
  await expect(page.getByText('制度助手')).toBeVisible()
  await page.getByTestId('toggle-agent-7').click()
  await expect(page.getByLabel('Agent 列表').getByText('已停用')).toBeVisible()
  await page.getByTestId('toggle-agent-7').click()

  await page.getByLabel('配置 Agent 制度助手').click()
  await expect(page).toHaveURL(/\/workbench\/agents\/7\/conversation/)
  await expect(page.locator('input[name="conversationTemperature"]')).toHaveValue('0.3')
  await expect(page.locator('input[name="knowledgeWeight-21"]')).toHaveValue('1.5')
  await expect(page.locator('select[name="toolConfirmationPolicy-41"]'))
    .toHaveValue('INHERIT')

  await page.locator('input[name="knowledgeWeight-21"]').fill('2')
  await page.locator('select[name="conversationFallbackPolicy"]')
    .selectOption('STRICT_KNOWLEDGE')
  await page.locator('select[name="toolConfirmationPolicy-41"]')
    .selectOption('EACH_CALL')
  await page.getByRole('button', { name: '保存', exact: true }).click()
  await expect.poll(() => captured.conversationDraft?.fallbackPolicy)
    .toBe('STRICT_KNOWLEDGE')
  await expect.poll(() => JSON.stringify(captured.capabilities))
    .toContain('"confirmationPolicy":"EACH_CALL"')

  await page.locator('textarea[name="portalMessage"]').fill('帮我提交请假申请')
  await page.getByTestId('chat-composer-form').getByRole('button', { name: '发送消息' }).click()
  await expect(page.getByTestId('tool-confirmation')).toContainText('提交请假申请')
  await page.getByTestId('approve-tool-call').click()
  await expect(page.getByText('请假申请已提交。')).toBeVisible()
  await expect(page.locator('.run-transparency__facts').getByText(/leave_request/))
    .toBeVisible()
  await expect(page.getByText(/知识库 #21/)).toBeVisible()

  await page.goto('/workbench/tools/audit')
  await expect(page.getByText('request-91')).toBeVisible()
  await expect(page.getByText('trace-91')).toBeVisible()
  await expect(page.getByText('HTTP 200')).toBeVisible()

  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/workbench/agents/7/conversation')
  await expect(page.getByRole('button', { name: '配置', exact: true })).toBeVisible()
  await page.getByRole('button', { name: '调试', exact: true }).click()
  await expect(page.getByTestId('conversation-debug-pane')).toBeVisible()
  const viewport = await page.evaluate(() => ({
    clientWidth: document.documentElement.clientWidth,
    scrollWidth: document.documentElement.scrollWidth,
  }))
  expect(viewport.scrollWidth).toBeLessThanOrEqual(viewport.clientWidth)

  expect(captured.paths.some(path => path.includes('GET /api/admin/v1/agents?page=1&size=20')))
    .toBe(true)
})

test('管理员完成 M2 渠道、开放平台和公开接入主流程', async ({ page }, testInfo) => {
  page.on('dialog', dialog => dialog.accept())
  const captured = await installApi(page)

  await page.goto('/workbench/agents/7/channels')
  await expect(page.getByRole('heading', { name: '渠道管理' })).toBeVisible()
  await expect(page.getByText('官网咨询')).toBeVisible()
  await expect(page.getByText('员工制度')).toBeVisible()

  await page.getByTestId('create-channel').click()
  await page.locator('input[name="channelName"]').fill('嵌入咨询')
  await page.locator('select[name="channelType"]').selectOption('EMBED')
  await page.locator('textarea[name="channelDomainAllowlist"]').fill('help.example.com')
  await page.locator('input[name="channelKnowledge-21"]').check()
  await page.getByTestId('channel-form').getByRole('button', { name: '保存渠道' }).click()
  await expect.poll(() => captured.channel?.channelType).toBe('EMBED')
  await expect.poll(() => JSON.stringify(captured.channel)).toContain('help.example.com')
  await expect(page.getByText('嵌入咨询')).toBeVisible()

  await page.getByTestId('self-check-channel-31').click()
  await expect(page.getByText('自检通过')).toBeVisible()

  await page.goto('/account/open-platform')
  await expect(page.getByRole('heading', { name: '开放平台' })).toBeVisible()
  await expect(page.getByText('生产接入')).toBeVisible()
  await page.getByTestId('create-api-key').click()
  await page.locator('input[name="apiKeyName"]').fill('数据团队')
  await page.locator('input[name="apiKeyScope-AGENT_CHAT"]').check()
  await page.locator('input[name="apiKeyAgentIds"]').fill('7')
  await page.getByTestId('api-key-form').getByRole('button', { name: '保存 API Key' }).click()
  await expect.poll(() => captured.apiKey?.name).toBe('数据团队')
  await expect(page.getByText('hz_live_once_only_secret')).toBeVisible()
  await page.getByTestId('close-secret').click()
  await expect(page.getByText('hz_live_once_only_secret')).toHaveCount(0)

  await page.getByTestId('open-platform-tab-webhooks').click()
  await expect(page.getByText('运行完成通知')).toBeVisible()
  await expect(page.getByText('已尝试 3 次')).toBeVisible()
  await expect(page.getByText('HTTP 503')).toBeVisible()

  await page.getByTestId('open-platform-tab-logs').click()
  await expect(page.getByText('request-open-81')).toBeVisible()
  await expect(page.getByText('trace-open-81')).toBeVisible()
  await page.locator('input[name="accessLogRequestId"]').fill('request-open-81')
  await page.getByTestId('access-log-filter').getByRole('button', { name: '查询' }).click()
  await expect.poll(() => captured.paths.some(path =>
    path.includes('requestId=request-open-81'))).toBe(true)
  await expect(page.getByText('request-open-81')).toBeVisible()
  await page.screenshot({
    path: testInfo.outputPath('open-platform-desktop.png'),
    fullPage: true,
  })

  await page.getByTestId('open-platform-tab-docs').click()
  await expect(page.getByRole('heading', { name: '开放平台接入' })).toBeVisible()
  await expect(page.getByRole('link', { name: 'SSE 客户端' })).toBeVisible()

  await page.goto('/c/web-key')
  await expect(page.locator('h1')).toHaveText('制度助手')
  await expect(page.getByTestId('chat-composer-form')).toBeVisible()
  const suggestionBox = await page.getByTestId('suggested-question-0').boundingBox()
  const composerBox = await page.getByTestId('chat-composer-form').boundingBox()
  expect(suggestionBox).not.toBeNull()
  expect(composerBox).not.toBeNull()
  expect(suggestionBox!.x).toBeGreaterThan(80)
  expect(suggestionBox!.y + suggestionBox!.height).toBeLessThan(composerBox!.y)
  await page.screenshot({
    path: testInfo.outputPath('public-chat-desktop.png'),
    fullPage: true,
  })
  await page.reload()
  await expect(page.getByText('固定发薪日为每月 10 日。')).toBeVisible()
  await page.getByTestId('like-message-81').click()
  await expect.poll(() => captured.feedback?.feedbackType).toBe('LIKE')
  await expect(page.getByTestId('like-message-81')).toHaveAttribute('aria-pressed', 'true')
  await page.evaluate(() => localStorage.clear())
  await page.goto('/embed/web-key')
  await expect(page.locator('h1')).toHaveText('制度助手')
  await expect(page.getByTestId('chat-composer-form')).toBeVisible()

  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/account/open-platform?tab=logs')
  await expect(page.getByText('request-open-81')).toBeVisible()
  const viewport = await page.evaluate(() => ({
    clientWidth: document.documentElement.clientWidth,
    scrollWidth: document.documentElement.scrollWidth,
  }))
  expect(viewport.scrollWidth).toBeLessThanOrEqual(viewport.clientWidth)
  await page.screenshot({
    path: testInfo.outputPath('open-platform-mobile.png'),
    fullPage: true,
  })
})

test('运营人员完成 M3 统计、质量优化和人工客服闭环', async ({ page }, testInfo) => {
  page.on('dialog', dialog => dialog.accept())
  const captured = await installApi(page)

  await page.goto('/operations/analytics')
  await expect(page.getByRole('heading', { name: '问答统计' })).toBeVisible()
  await expect(page.getByText('120', { exact: true })).toBeVisible()
  await page.locator('input[name="agentId"]').fill('7')
  await page.locator('input[name="channelId"]').fill('31')
  await page.locator('input[name="knowledgeBaseId"]').fill('21')
  await page.getByTestId('analytics-filter').getByRole('button', { name: '筛选' }).click()
  await expect.poll(() => captured.paths.some(path =>
    path.includes('agentId=7')
    && path.includes('channelId=31')
    && path.includes('knowledgeBaseId=21'))).toBe(true)

  await page.goto('/operations/quality/feedback')
  await expect(page.getByText('发薪日期不准确')).toBeVisible()
  await page.getByTestId('handle-feedback-91').click()
  await page.locator('select[name="feedbackHandlingStatus"]').selectOption('RESOLVED')
  await page.locator('textarea[name="feedbackHandlingNote"]').fill('已核对制度原文')
  await page.locator('select[name="feedbackOptimizationStatus"]').selectOption('IN_PROGRESS')
  await page.locator('textarea[name="feedbackOptimizationNote"]').fill('补充发薪日样本')
  await page.getByTestId('feedback-handling-form')
    .getByRole('button', { name: '保存处理' }).click()
  await expect.poll(() => captured.feedbackHandling?.handlingStatus).toBe('RESOLVED')
  await expect(page.getByRole('cell', { name: '优化中' })).toBeVisible()

  await page.goto('/operations/quality/datasets')
  await expect(page.getByText('每月几号发薪？')).toBeVisible()
  await page.getByTestId('create-evaluation-sample').click()
  await page.locator('textarea[name="sampleQuestion"]').fill('年假如何计算？')
  await page.locator('textarea[name="sampleExpectedAnswer"]').fill('按司龄计算')
  await page.locator('input[name="sampleTags"]').fill('休假,制度')
  await page.getByTestId('evaluation-sample-form')
    .getByRole('button', { name: '保存样本' }).click()
  await expect.poll(() => captured.evaluationSample?.question).toBe('年假如何计算？')
  await expect(page.getByText('年假如何计算？')).toBeVisible()

  await page.goto('/operations/quality/evaluations')
  await page.locator('select[name="evaluationDatasetId"]').selectOption('41')
  await page.locator('input[name="evaluationAgentId"]').fill('7')
  await page.locator('input[name="evaluationPublicationVersion"]').fill('4')
  await page.getByTestId('evaluation-run-form')
    .getByRole('button', { name: '启动评测' }).click()
  await expect.poll(() => captured.evaluationRun?.datasetId).toBe(41)
  await expect(page.getByText('0 / 2')).toBeVisible()
  await page.getByTestId('cancel-evaluation-61').click()
  await expect(page.getByText('已取消')).toBeVisible()

  await page.goto('/operations/quality/tasks')
  await expect(page.getByText('修正发薪日回答')).toBeVisible()
  await page.getByTestId('edit-quality-task-71').click()
  await page.locator('input[name="qualityRetestScore"]').fill('0.92')
  await page.locator('input[name="qualityRetestResultId"]').fill('101')
  await page.locator('select[name="qualityTaskStatus"]').selectOption('COMPLETED')
  await page.locator('textarea[name="qualityAcceptanceRecord"]').fill('复测通过')
  await page.getByTestId('quality-task-form')
    .getByRole('button', { name: '保存任务' }).click()
  await expect.poll(() => captured.qualityTask?.status).toBe('COMPLETED')
  await expect(page.getByText('复测通过')).toBeVisible()

  await page.goto('/operations/customer-service')
  await expect(page.getByRole('heading', { name: '退款咨询' })).toBeVisible()
  await expect(page.locator('.conversation-detail__header .status')).toHaveText('等待人工')
  await page.getByTestId('claim-conversation-31').click()
  await expect(page.locator('.conversation-detail__header .status')).toHaveText('人工接管')
  await page.getByTestId('recommend-conversation-31').click()
  await expect(page.locator('textarea[name="customerMessage"]'))
    .toHaveValue('退款预计三个工作日到账。')
  await page.getByTestId('customer-message-form')
    .getByRole('button', { name: '发送人工回复' }).click()
  await expect.poll(() => captured.customerMessage?.content)
    .toBe('退款预计三个工作日到账。')
  await page.locator('textarea[name="customerNote"]').fill('用户希望短信通知')
  await page.getByTestId('customer-note-form')
    .getByRole('button', { name: '添加客服备注' }).click()
  await expect.poll(() => captured.customerNote?.note).toBe('用户希望短信通知')
  await expect(page.getByText('用户希望短信通知')).toBeVisible()
  await page.getByTestId('release-conversation-31').click()
  await expect(page.locator('.conversation-detail__header .status')).toHaveText('机器人服务')

  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/operations/customer-service')
  await expect(page.getByRole('heading', { name: '人工客服' })).toBeVisible()
  const viewport = await page.evaluate(() => ({
    clientWidth: document.documentElement.clientWidth,
    scrollWidth: document.documentElement.scrollWidth,
  }))
  expect(viewport.scrollWidth).toBeLessThanOrEqual(viewport.clientWidth)
  await page.screenshot({
    path: testInfo.outputPath('operations-customer-service-mobile.png'),
    fullPage: true,
  })
})

test('管理员完成 M4 归档预览、执行和选择恢复闭环', async ({ page }, testInfo) => {
  page.on('dialog', dialog => dialog.accept())
  const captured = await installApi(page)

  await page.goto('/account/operations/archive')
  await expect(page.getByRole('heading', { name: '归档与恢复' })).toBeVisible()
  await page.getByTestId('create-archive-policy').click()
  await page.locator('input[name="policyName"]').fill('运行归档')
  await page.locator('select[name="resourceType"]').selectOption('AGENT_RUN')
  await page.locator('input[name="retentionDays"]').fill('30')
  await page.locator('input[name="archiveBucket"]').fill('haozgpt-archive')
  await page.locator('input[name="archivePrefix"]').fill('agent-runs')
  await page.locator('input[name="archiveLimit"]').fill('500')
  await page.getByTestId('archive-policy-form')
    .getByRole('button', { name: '创建' }).click()
  await expect(page.getByText('运行归档')).toBeVisible()

  await page.getByTestId('preview-archive-policy-1').click()
  await page.getByTestId('archive-tab-batches').click()
  await expect(page.getByText('8 条')).toBeVisible()
  await page.getByTestId('execute-archive-batch-11').click()
  await page.getByTestId('inspect-archive-batch-11').click()
  await expect(page.getByText('资源 #501')).toBeVisible()
  await page.getByRole('checkbox', { name: '选择资源 501' }).check()
  await page.getByTestId('restore-selected-archive-items').click()

  await expect.poll(() => captured.paths.some(path =>
    path === 'POST /api/admin/v1/operations/archive-batches/11/restore',
  )).toBe(true)

  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/account/operations/archive')
  await page.getByTestId('archive-tab-batches').click()
  const viewport = await page.evaluate(() => ({
    clientWidth: document.documentElement.clientWidth,
    scrollWidth: document.documentElement.scrollWidth,
  }))
  expect(viewport.scrollWidth).toBeLessThanOrEqual(viewport.clientWidth)
  await page.screenshot({
    path: testInfo.outputPath('archive-operations-mobile.png'),
    fullPage: true,
  })
})
