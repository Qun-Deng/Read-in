import { beforeEach, expect, it, vi } from 'vitest'

import { apiRequest, http } from '@/shared/api/http'
import {
  getChatConversation,
  listChatSessions,
  streamBookChat,
} from './chatApi'

vi.mock('@/shared/api/http', () => ({
  apiRequest: vi.fn(),
  http: { post: vi.fn() },
}))
beforeEach(() => vi.resetAllMocks())

it('loads owned sessions and one conversation', async () => {
  vi.mocked(apiRequest).mockResolvedValue({})

  await listChatSessions(7)
  await getChatConversation(7, 11)

  expect(apiRequest).toHaveBeenNthCalledWith(1, {
    method: 'GET',
    url: '/books/7/chat/sessions',
  })
  expect(apiRequest).toHaveBeenNthCalledWith(2, {
    method: 'GET',
    url: '/books/7/chat/sessions/11',
  })
})

it('streams meta, tokens and the validated final answer', async () => {
  const body = [
    'event:meta\ndata:{"sessionId":11,"requestId":"request-1"}\n\n',
    'event:token\ndata:{"text":"思考"}\n\n',
    'event:done\ndata:{"sessionId":11,"requestId":"request-1","answer":"思考 [C1]","citations":[]}\n\n',
  ].join('')
  const bytes = new TextEncoder().encode(body)
  const data = new ReadableStream({
    start(controller) {
      for (const byte of bytes) controller.enqueue(Uint8Array.of(byte))
      controller.close()
    },
  })
  vi.mocked(http.post).mockResolvedValue({ data })
  const onMeta = vi.fn()
  const onText = vi.fn()
  const controller = new AbortController()

  const result = await streamBookChat(
    7,
    { requestId: 'request-1', question: '为什么？' },
    controller.signal,
    { onMeta, onText },
  )

  expect(http.post).toHaveBeenCalledWith(
    '/books/7/chat/stream',
    { requestId: 'request-1', question: '为什么？' },
    expect.objectContaining({ signal: controller.signal, responseType: 'stream' }),
  )
  expect(onMeta).toHaveBeenCalledWith({ sessionId: 11, requestId: 'request-1' })
  expect(onText).toHaveBeenCalledWith('思考')
  expect(result.answer).toBe('思考 [C1]')
})

it('maps an SSE error event to ApiError', async () => {
  const bytes = new TextEncoder().encode('event:error\ndata:{"code":504,"message":"timeout"}\n\n')
  const data = new ReadableStream({
    start(controller) {
      controller.enqueue(bytes)
      controller.close()
    },
  })
  vi.mocked(http.post).mockResolvedValue({ data })

  await expect(streamBookChat(
    7,
    { requestId: 'request-1', question: '为什么？' },
    new AbortController().signal,
    { onMeta: vi.fn(), onText: vi.fn() },
  )).rejects.toMatchObject({ code: 504 })
})
