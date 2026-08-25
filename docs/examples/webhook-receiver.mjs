import { createHmac, timingSafeEqual } from 'node:crypto'
import { createServer } from 'node:http'
import { pathToFileURL } from 'node:url'

const MAX_BODY_BYTES = 1024 * 1024
const MAX_AGE_SECONDS = 5 * 60

function requiredEnvironment(name) {
  const value = process.env[name]
  if (!value) {
    throw new Error(`缺少环境变量 ${name}`)
  }
  return value
}

function sameText(left, right) {
  const leftBytes = Buffer.from(left)
  const rightBytes = Buffer.from(right)
  return leftBytes.length === rightBytes.length
    && timingSafeEqual(leftBytes, rightBytes)
}

export function verifyWebhookSignature({
  body,
  signature,
  timestamp,
  secret,
  nowSeconds = Math.floor(Date.now() / 1000),
}) {
  const sentAt = Number(timestamp)
  if (!Number.isSafeInteger(sentAt)
      || Math.abs(nowSeconds - sentAt) > MAX_AGE_SECONDS) {
    return false
  }
  const expected = `v1=${createHmac('sha256', secret)
    .update(`${timestamp}.`)
    .update(body)
    .digest('hex')}`
  return typeof signature === 'string' && sameText(expected, signature)
}

async function readBody(request) {
  const chunks = []
  let size = 0
  for await (const chunk of request) {
    size += chunk.length
    if (size > MAX_BODY_BYTES) {
      throw new Error('Webhook 请求正文过大')
    }
    chunks.push(chunk)
  }
  return Buffer.concat(chunks)
}

function respond(response, statusCode, body) {
  response.writeHead(statusCode, { 'Content-Type': 'text/plain' })
  response.end(body)
}

export function createWebhookServer(secret) {
  return createServer(async (request, response) => {
    if (request.method !== 'POST') {
      respond(response, 405, 'method not allowed')
      return
    }
    try {
      const body = await readBody(request)
      const valid = verifyWebhookSignature({
        body,
        signature: request.headers['x-haozgpt-signature'],
        timestamp: request.headers['x-haozgpt-timestamp'],
        secret,
      })
      if (!valid) {
        respond(response, 401, 'invalid signature')
        return
      }
      console.log(JSON.stringify({
        deliveryId: request.headers['x-haozgpt-delivery'],
        eventType: request.headers['x-haozgpt-event'],
        accepted: true,
      }))
      respond(response, 204, '')
    } catch (error) {
      console.error(error.message)
      respond(response, 400, 'invalid request')
    }
  })
}

function main() {
  const port = Number(process.env.PORT ?? '8787')
  const server = createWebhookServer(
    requiredEnvironment('HAOZGPT_WEBHOOK_SECRET'),
  )
  server.listen(port, () => {
    console.log(`Webhook receiver listening on http://localhost:${port}`)
  })
}

const isMain = process.argv[1]
  && import.meta.url === pathToFileURL(process.argv[1]).href
if (isMain) {
  main()
}
