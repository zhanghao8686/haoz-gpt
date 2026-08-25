import { pathToFileURL } from 'node:url'
import { openApiFetch } from './open-api-client.mjs'

function requiredEnvironment(name) {
  const value = process.env[name]
  if (!value) {
    throw new Error(`缺少环境变量 ${name}`)
  }
  return value
}

function decodeEvent(block) {
  let event = 'message'
  const data = []
  for (const line of block.split(/\r?\n/)) {
    if (line.startsWith('event:')) {
      event = line.slice(6).trim()
    } else if (line.startsWith('data:')) {
      data.push(line.slice(5).trimStart())
    }
  }
  if (data.length === 0) {
    return null
  }
  const rawData = data.join('\n')
  try {
    return { event, data: JSON.parse(rawData) }
  } catch {
    return { event, data: rawData }
  }
}

export async function* readSse(response) {
  if (!response.ok) {
    const problem = await response.json()
    throw new Error(
      `${problem.type ?? 'open-api-error'}`
        + `: ${problem.detail ?? response.status}`,
    )
  }
  if (!response.body) {
    throw new Error('SSE 响应缺少正文')
  }

  const reader = response.body
    .pipeThrough(new TextDecoderStream())
    .getReader()
  let buffer = ''
  while (true) {
    const { value, done } = await reader.read()
    buffer += value ?? ''
    const blocks = buffer.split(/\r?\n\r?\n/)
    buffer = blocks.pop() ?? ''
    for (const block of blocks) {
      const event = decodeEvent(block)
      if (event) {
        yield event
      }
    }
    if (done) {
      const event = decodeEvent(buffer)
      if (event) {
        yield event
      }
      return
    }
  }
}

export async function streamAgentRun(
  agentId,
  conversationId,
  message,
  signal,
) {
  const response = await openApiFetch(
    `/api/open/v1/agents/${agentId}`
      + `/conversations/${conversationId}/runs`,
    {
      method: 'POST',
      headers: { Accept: 'text/event-stream' },
      json: { message },
      signal,
    },
  )
  for await (const event of readSse(response)) {
    if (event.event === 'text_delta') {
      process.stdout.write(event.data.delta ?? event.data.text ?? '')
    } else {
      console.log(`\n[${event.event}]`, event.data)
    }
  }
}

async function main() {
  await streamAgentRun(
    requiredEnvironment('HAOZGPT_AGENT_ID'),
    requiredEnvironment('HAOZGPT_CONVERSATION_ID'),
    process.env.HAOZGPT_MESSAGE ?? '请介绍你的能力',
  )
}

const isMain = process.argv[1]
  && import.meta.url === pathToFileURL(process.argv[1]).href
if (isMain) {
  main().catch((error) => {
    console.error(error.message)
    process.exitCode = 1
  })
}
