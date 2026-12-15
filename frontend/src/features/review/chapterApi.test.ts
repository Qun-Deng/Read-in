import { expect, it, vi } from 'vitest'

import { http } from '@/shared/api/http'
import { streamChapterReview } from './chapterApi'

vi.mock('@/shared/api/http', () => ({ http: { post: vi.fn() } }))

it('keeps chapter request, timeout and validated answer distinct from Agent content', async () => {
  const request = { question: '为什么？', requestId: 'one', sessionId: 4, reviewSpineIndex: 2, maxChunkIndex: 8 }
  const answer = { sessionId: 4, requestId: 'one', answer: '结论', citations: [] }
  const data = new ReadableStream({
    start(controller) {
      controller.enqueue(new TextEncoder().encode(
        'event:meta\ndata:{}\n\nevent:step\ndata:ignored\n\nevent:token\ndata:{"text":"部分"}\n\n'
        + 'event:done\ndata:' + JSON.stringify(answer) + '\n\n',
      ))
    },
  })
  vi.mocked(http.post).mockResolvedValueOnce({ data })
  const { signal } = new AbortController()
  const onText = vi.fn()
  await expect(streamChapterReview(5, request, signal, onText)).resolves.toEqual(answer)
  expect(onText).toHaveBeenCalledWith('部分')
  expect(http.post).toHaveBeenCalledWith('/books/5/chat/stream', request, expect.objectContaining({
    signal, timeout: 100_000, responseType: 'stream', headers: { Accept: 'text/event-stream' },
  }))
  expect(data.locked).toBe(false)
})
