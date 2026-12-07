import { ApiError } from './api-error'
import { http } from './http'

/**
 * POSTs a JSON body and reads the server-sent events back. `onEvent` returns a value to finish the
 * stream with it; an `error` event rejects with its message; a stream that ends early rejects with
 * `interruptedMessage`.
 */
export async function postEventStream<T>(
  url: string,
  body: unknown,
  options: { signal: AbortSignal; params?: Record<string, string>; interruptedMessage: string; timeout?: number },
  onEvent: (event: string, payload: any) => T | undefined,
): Promise<T> {
  const { data } = await http.post<ReadableStream<Uint8Array>>(url, body, {
    adapter: 'fetch',
    responseType: 'stream',
    headers: { Accept: 'text/event-stream' },
    signal: options.signal,
    params: options.params,
    timeout: options.timeout ?? 100_000,
  })
  const reader = data.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) throw new ApiError(options.interruptedMessage)
      const frames = (buffer + decoder.decode(value, { stream: true })).split(/\r?\n\r?\n/)
      buffer = frames.pop()!
      for (const frame of frames) {
        const event = frame.match(/^event: *(\w+)/m)?.[1]
        if (!event) continue
        const payload = JSON.parse(frame.match(/^data: *(.*)$/m)?.[1] ?? '')
        if (event === 'error') throw new ApiError(payload.message, payload.code)
        const result = onEvent(event, payload)
        if (result !== undefined) return result
      }
    }
  } finally {
    await reader.cancel()
  }
}
