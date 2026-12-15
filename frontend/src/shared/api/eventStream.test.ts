import { beforeEach, expect, it, vi } from 'vitest'

import { postEventStream } from './eventStream'
import { http } from './http'

vi.mock('./http', () => ({ http: { post: vi.fn() } }))
beforeEach(() => vi.resetAllMocks())

function response(body: string, close = false, split = false) {
  const cancel = vi.fn()
  const bytes = new TextEncoder().encode(body)
  const data = new ReadableStream<Uint8Array>({
    start(controller) {
      if (split) {
        for (const byte of bytes) controller.enqueue(Uint8Array.of(byte))
      } else controller.enqueue(bytes)
      if (close) controller.close()
    },
    cancel,
  })
  vi.mocked(http.post).mockResolvedValueOnce({ data })
  return { data, cancel }
}

function read(controller = new AbortController(), seen: string[] = []) {
  return postEventStream('/agent/stream', {}, { signal: controller.signal, interruptedMessage: 'missing done' },
    (event, payload) => {
      seen.push(event)
      return event === 'done' ? payload.content : undefined
    })
}

it.each([true, false])('preserves UTF-8, CRLF and event order (split bytes: %s)', async split => {
  const { data, cancel } = response([
    ': heartbeat', 'event:meta\ndata:{}', 'event:step\ndata:{}', 'event:context\ndata:{}',
    'event:token\ndata:{"text":"章节"}', 'event:done-extra\ndata:ignored',
    'event:done\ndata:{"content":"查证完成"}', 'event:error\ndata:{}', '',
  ].join('\r\n\r\n'), false, split)
  const seen: string[] = []
  await expect(read(undefined, seen)).resolves.toBe('查证完成')
  expect(seen).toEqual(['meta', 'step', 'context', 'token', 'done'])
  expect(cancel).toHaveBeenCalledOnce()
  expect(data.locked).toBe(false)
})

it.each([409, 410, 504])('preserves error %s and never retries or consumes later frames', async code => {
  const { data } = response('event:error\ndata:{"code":' + code + ',"message":"failed"}\n\nevent:done\ndata:{}\n\n')
  await expect(read()).rejects.toMatchObject({ name: 'ApiError', code, message: 'failed' })
  expect(http.post).toHaveBeenCalledOnce()
  expect(data.locked).toBe(false)
})

it('rejects EOF and invalid JSON and releases the lock on each path', async () => {
  const short = response('event:token\ndata:{}\n\n', true)
  await expect(read()).rejects.toThrow('missing done')
  expect(short.data.locked).toBe(false)
  const broken = response('event:token\ndata:{\n\n')
  await expect(read()).rejects.toBeInstanceOf(SyntaxError)
  expect(broken.cancel).toHaveBeenCalledOnce()
  expect(broken.data.locked).toBe(false)
})

it('aborts an outstanding read and releases its reader without another packet', async () => {
  const { data, cancel } = response('event:token\ndata:{}\n\n')
  const controller = new AbortController()
  const seen: string[] = []
  const result = read(controller, seen)
  await vi.waitFor(() => expect(seen).toEqual(['token']))
  controller.abort()
  await expect(result).rejects.toMatchObject({ name: 'AbortError' })
  expect(data.locked).toBe(false)
  expect(cancel).toHaveBeenCalledOnce()
  expect(http.post).toHaveBeenCalledOnce()
})
