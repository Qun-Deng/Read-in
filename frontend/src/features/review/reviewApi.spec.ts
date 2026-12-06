import { QueryClient } from '@tanstack/vue-query'
import { beforeEach, expect, it, vi } from 'vitest'

import { apiRequest, http } from '@/shared/api/http'
import { streamChapterReview } from './chapterApi'
import { generateReview, patternsQuery } from './reviewApi'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn(), http: { post: vi.fn() } }))
beforeEach(() => vi.resetAllMocks())

it('isolates periods, sends only calendar fields and never generates on a read', async () => {
  const cache = new QueryClient()
  const input = { period: 'DAY' as const, date: '2026-12-06', userId: 42 }
  vi.mocked(apiRequest).mockResolvedValueOnce({ totalSeconds: 30 }).mockResolvedValueOnce({ totalSeconds: 60 })
  await cache.fetchQuery(patternsQuery(input))
  await cache.fetchQuery(patternsQuery({ ...input, period: 'WEEK' }))
  expect(cache.getQueryData(patternsQuery(input).queryKey)).toEqual({ totalSeconds: 30 })
  expect(apiRequest).toHaveBeenCalledTimes(2)
  expect(apiRequest).toHaveBeenCalledWith(expect.objectContaining({
    method: 'GET', url: '/reading/stats/patterns', params: { period: 'DAY', date: input.date },
  }))
  await generateReview(input)
  expect(apiRequest).toHaveBeenLastCalledWith(expect.objectContaining({
    method: 'POST', url: '/reading/reviews', data: { period: 'DAY', date: input.date },
  }))
  cache.clear()
})

const question = { question: '为什么', requestId: 'one', reviewSpineIndex: 2 }

function respond(body: string) {
  const bytes = new TextEncoder().encode(body)
  const data = new ReadableStream({
    start(controller) {
      for (const byte of bytes) controller.enqueue(Uint8Array.of(byte))
      controller.close()
    },
  })
  vi.mocked(http.post).mockResolvedValue({ data })
}

it('decodes split Unicode and uses the final validated answer', async () => {
  respond('event:meta\ndata:{}\n\nevent:token\r\ndata:{"text":"思考"}\r\n\r\nevent:done\ndata:{"answer":"思考 [C1]","citations":[]}\n\n')
  const onText = vi.fn()
  const { signal } = new AbortController()
  const result = await streamChapterReview(5, question, signal, onText)
  expect(http.post).toHaveBeenCalledWith('/books/5/chat/stream', question, expect.objectContaining({ signal }))
  expect(onText).toHaveBeenCalledWith('思考')
  expect(result.answer).toBe('思考 [C1]')
})

it('distinguishes a model error from a stream without done', async () => {
  const signal = new AbortController().signal
  respond('event:error\ndata:{"code":504,"message":"timeout"}\n\n')
  await expect(streamChapterReview(5, question, signal, vi.fn())).rejects.toMatchObject({ code: 504 })
  respond('event:token\ndata:{"text":"partial"}\n\n')
  await expect(streamChapterReview(5, question, signal, vi.fn())).rejects.toThrow('中断')
})
