import { pathToFileURL } from 'node:url'
import { randomUUID } from 'node:crypto'

const baseUrl = (process.env.HAOZGPT_BASE_URL ?? 'http://localhost:8080')
  .replace(/\/+$/, '')

function requiredEnvironment(name) {
  const value = process.env[name]
  if (!value) {
    throw new Error(`缺少环境变量 ${name}`)
  }
  return value
}

export async function openApiFetch(path, options = {}) {
  const requestId = options.requestId ?? randomUUID()
  const headers = new Headers(options.headers)
  headers.set(
    'Authorization',
    `Bearer ${requiredEnvironment('HAOZGPT_API_KEY')}`,
  )
  headers.set('X-Request-Id', requestId)
  headers.set('X-Trace-Id', options.traceId ?? requestId)
  if (options.json !== undefined) {
    headers.set('Content-Type', 'application/json')
  }
  if (options.idempotencyKey) {
    headers.set('Idempotency-Key', options.idempotencyKey)
  }

  return fetch(`${baseUrl}${path}`, {
    method: options.method ?? 'GET',
    headers,
    body: options.json === undefined
      ? options.body
      : JSON.stringify(options.json),
    signal: options.signal,
  })
}

export async function requestJson(path, options = {}) {
  const response = await openApiFetch(path, {
    ...options,
    headers: {
      Accept: 'application/json',
      ...options.headers,
    },
  })
  const body = await response.json()
  if (!response.ok) {
    throw new Error(
      `${body.type ?? 'open-api-error'}: ${body.detail ?? response.status}`,
    )
  }
  return body
}

export function createConversation(agentId, title) {
  return requestJson(`/api/open/v1/agents/${agentId}/conversations`, {
    method: 'POST',
    idempotencyKey: randomUUID(),
    json: {
      externalConversationId: randomUUID(),
      title,
    },
  })
}

export function runAgentJson(agentId, conversationId, message) {
  return requestJson(
    `/api/open/v1/agents/${agentId}`
      + `/conversations/${conversationId}/runs`,
    {
      method: 'POST',
      json: { message },
    },
  )
}

async function main() {
  const agentId = requiredEnvironment('HAOZGPT_AGENT_ID')
  const conversation = await createConversation(agentId, '开放 API 示例')
  const answer = await runAgentJson(
    agentId,
    conversation.id,
    process.env.HAOZGPT_MESSAGE ?? '请介绍你的能力',
  )
  console.log(JSON.stringify({
    conversationId: conversation.id,
    runId: answer.runId,
    status: answer.status,
    answer: answer.answer,
    requestId: answer.requestId,
    traceId: answer.traceId,
  }, null, 2))
}

const isMain = process.argv[1]
  && import.meta.url === pathToFileURL(process.argv[1]).href
if (isMain) {
  main().catch((error) => {
    console.error(error.message)
    process.exitCode = 1
  })
}
