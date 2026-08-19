import { createServer } from 'node:http'

const port = Number(process.env.PORT ?? 8080)
const embeddingDimension = Number(process.env.EMBEDDING_DIMENSION ?? 3)
const streamChunkDelayMs = Number(process.env.STREAM_CHUNK_DELAY_MS ?? 750)

function sendJson(response, status, body) {
  response.writeHead(status, { 'Content-Type': 'application/json' })
  response.end(JSON.stringify(body))
}

async function readJson(request) {
  const chunks = []
  for await (const chunk of request) {
    chunks.push(chunk)
  }
  return JSON.parse(Buffer.concat(chunks).toString('utf8'))
}

createServer(async (request, response) => {
  if (request.method === 'GET' && request.url === '/healthz') {
    response.writeHead(200, { 'Content-Type': 'text/plain' })
    response.end('ok\n')
    return
  }

  try {
    const body = await readJson(request)
    if (request.method === 'POST' && request.url === '/v1/chat/completions') {
      if (body.stream) {
        response.writeHead(200, {
          'Content-Type': 'text/event-stream',
          'Cache-Control': 'no-cache',
        })
        response.write('data: {"choices":[{"delta":{"content":"真实全栈"}}]}\n\n')
        await new Promise(resolve => setTimeout(resolve, streamChunkDelayMs))
        response.write('data: {"choices":[{"delta":{"content":"回答"}}]}\n\n')
        response.end('data: [DONE]\n\n')
        return
      }
      sendJson(response, 200, {
        choices: [{ message: { content: 'pong' } }],
      })
      return
    }

    if (request.method === 'POST' && request.url === '/v1/embeddings') {
      const inputs = Array.isArray(body.input) ? body.input : []
      sendJson(response, 200, {
        data: inputs.map((_, index) => ({
          index,
          embedding: Array.from(
            { length: embeddingDimension },
            (__, dimension) => (dimension + 1) / embeddingDimension,
          ),
        })),
      })
      return
    }

    sendJson(response, 404, { error: 'not found' })
  } catch {
    sendJson(response, 400, { error: 'invalid request' })
  }
}).listen(port, '0.0.0.0')
