export interface DebugServerEvent {
  event: string
  data: Record<string, unknown>
}

/**
 * 消费 SSE 字节流，并将完整事件交给调用方。
 *
 * @param stream Fetch 返回的响应流
 * @param signal 终止信号
 * @param onEvent 事件处理函数
 */
export async function consumeDebugEventStream(
  stream: ReadableStream<Uint8Array>,
  signal: AbortSignal,
  onEvent: (event: DebugServerEvent) => void,
): Promise<void> {
  const reader = stream.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  const cancelReader = (): void => {
    void reader.cancel()
  }
  signal.addEventListener('abort', cancelReader, { once: true })

  try {
    while (!signal.aborted) {
      const { done, value } = await reader.read()
      if (done) {
        break
      }
      buffer = (buffer + decoder.decode(value, { stream: true })).replaceAll('\r\n', '\n')
      let boundary = buffer.indexOf('\n\n')
      while (boundary >= 0) {
        emitEvent(buffer.slice(0, boundary), onEvent)
        buffer = buffer.slice(boundary + 2)
        boundary = buffer.indexOf('\n\n')
      }
    }
  } finally {
    signal.removeEventListener('abort', cancelReader)
    reader.releaseLock()
  }
}

/**
 * 解析并发送一个完整 SSE 事件块。
 *
 * @param block SSE 事件文本
 * @param onEvent 事件处理函数
 */
function emitEvent(
  block: string,
  onEvent: (event: DebugServerEvent) => void,
): void {
  let event = 'message'
  const dataLines: string[] = []

  for (const line of block.split('\n')) {
    if (line.startsWith('event:')) {
      event = line.slice(6).trim()
    } else if (line.startsWith('data:')) {
      dataLines.push(line.slice(5).trimStart())
    }
  }

  if (!dataLines.length) {
    return
  }

  const data = JSON.parse(dataLines.join('\n')) as unknown
  if (data && typeof data === 'object' && !Array.isArray(data)) {
    onEvent({ event, data: data as Record<string, unknown> })
  }
}
