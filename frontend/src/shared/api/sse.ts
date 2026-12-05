export interface SseEvent {
  event: string
  data: string
  id?: string
}

export type SseEventParser = (event: SseEvent) => void

export async function consumeSse(
  response: Response,
  onEvent: SseEventParser,
  signal?: AbortSignal,
): Promise<void> {
  if (!response.body) {
    throw new Error('响应流不可用')
  }

  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''

  try {
    while (true) {
      if (signal?.aborted) {
        return
      }
      const { done, value } = await reader.read()
      if (done) {
        break
      }
      buffer += decoder.decode(value, { stream: true })
      buffer = buffer.replace(/\r\n/g, '\n')

      let boundary = buffer.indexOf('\n\n')
      while (boundary >= 0) {
        const block = buffer.slice(0, boundary)
        buffer = buffer.slice(boundary + 2)
        parseEventBlock(block, onEvent)
        boundary = buffer.indexOf('\n\n')
      }
    }

    if (buffer.trim()) {
      parseEventBlock(buffer, onEvent)
    }
  } finally {
    reader.releaseLock()
  }
}

function parseEventBlock(block: string, onEvent: SseEventParser): void {
  let event = 'message'
  let id: string | undefined
  const data: string[] = []

  for (const line of block.split('\n')) {
    if (!line || line.startsWith(':')) {
      continue
    }
    const colon = line.indexOf(':')
    const field = colon < 0 ? line : line.slice(0, colon)
    let value = colon < 0 ? '' : line.slice(colon + 1)
    if (value.startsWith(' ')) {
      value = value.slice(1)
    }
    if (field === 'event') {
      event = value
    } else if (field === 'id') {
      id = value
    } else if (field === 'data') {
      data.push(value)
    }
  }

  if (data.length > 0) {
    onEvent({ event, data: data.join('\n'), ...(id ? { id } : {}) })
  }
}
