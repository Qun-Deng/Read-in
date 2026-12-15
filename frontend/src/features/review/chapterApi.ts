import { postEventStream } from '@/shared/api/eventStream'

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
  return postEventStream<ChapterAnswer>(
    `/books/${bookId}/chat/stream`,
    request,
    { signal, interruptedMessage: '章节回顾意外中断', timeout: 100_000, events: ['token', 'done'] },
    (event, payload) => {
      if (event === 'token') onText(payload.text)
      return event === 'done' ? payload : undefined
    },
  )
}
