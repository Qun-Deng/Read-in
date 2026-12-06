import { ApiError } from '@/shared/api/api-error'
import { http } from '@/shared/api/http'

export interface ChapterRequest {
  question: string
  requestId: string
  reviewSpineIndex: number
  maxChunkIndex?: number
  sessionId?: number
}

export interface ChapterAnswer {
  answer: string
  requestId: string
  sessionId: number
  citations: {
    label: string
    chunkId: number
    chapterTitle: string
    spineIndex: number
    chunkIndex: number
    excerpt: string
  }[]
}

export async function streamChapterReview(
  bookId: number,
  request: ChapterRequest,
  signal: AbortSignal,
  onText: (text: string) => void,
): Promise<ChapterAnswer> {
  const { data } = await http.post<ReadableStream<Uint8Array>>(
    `/books/${bookId}/chat/stream`, request, {
      adapter: 'fetch',
      responseType: 'stream',
      headers: { Accept: 'text/event-stream' },
      signal,
      timeout: 100_000,
    },
  )

  // SseEmitter sends one JSON payload per event. Network reads can split UTF-8 and frame boundaries.
  const reader = data.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) throw new ApiError('章节回顾意外中断')
      const frames = (buffer + decoder.decode(value, { stream: true })).split(/\r?\n\r?\n/)
      buffer = frames.pop()!
      for (const frame of frames) {
        const event = frame.match(/^event: *(\w+)/m)?.[1]
        if (!event || event === 'meta') continue
        const payload = JSON.parse(frame.match(/^data: *(.*)$/m)?.[1] ?? '')
        if (event === 'token') onText(payload.text)
        if (event === 'error') throw new ApiError(payload.message, payload.code)
        if (event === 'done') return payload
      }
    }
  } finally {
    await reader.cancel()
  }
}
