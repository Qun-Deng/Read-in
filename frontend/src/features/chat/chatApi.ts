import { queryOptions } from '@tanstack/vue-query'

import { ApiError } from '@/shared/api/api-error'
import { apiRequest, http } from '@/shared/api/http'

export interface ChatCitation {
  label: string
  chunkId: number
  chapterTitle: string
  spineIndex: number
  chunkIndex: number
  excerpt: string
}

export interface ChatSessionSummary {
  id: number
  preview: string | null
  questionCount: number
  createdAt: string
  updatedAt: string
}

export interface ChatMessageDetail {
  id: number
  requestId: string
  role: 'USER' | 'ASSISTANT'
  content: string | null
  status: 'PENDING' | 'COMPLETED' | 'FAILED'
  reviewSpineIndex: number | null
  maxChunkIndex: number | null
  createdAt: string
  citations: ChatCitation[]
}

export interface ChatConversation {
  id: number
  bookId: number
  createdAt: string
  updatedAt: string
  messages: ChatMessageDetail[]
}

export interface ChatStreamRequest {
  sessionId?: number
  requestId: string
  question: string
  maxChunkIndex?: number
  reviewSpineIndex?: number
}

export interface ChatStreamMeta {
  sessionId: number
  requestId: string
}

export interface ChatStreamDone {
  sessionId: number
  requestId: string
  answer: string
  citations: ChatCitation[]
}

export function listChatSessions(bookId: number): Promise<ChatSessionSummary[]> {
  return apiRequest({
    method: 'GET',
    url: `/books/${bookId}/chat/sessions`,
  })
}

export function getChatConversation(bookId: number, sessionId: number): Promise<ChatConversation> {
  return apiRequest({
    method: 'GET',
    url: `/books/${bookId}/chat/sessions/${sessionId}`,
  })
}

export function chatSessionsQuery(bookId: number) {
  return queryOptions({
    queryKey: ['chat-sessions', bookId],
    queryFn: () => listChatSessions(bookId),
    staleTime: 10_000,
  })
}

export function chatConversationQuery(bookId: number, sessionId: number) {
  return queryOptions({
    queryKey: ['chat-conversation', bookId, sessionId],
    queryFn: () => getChatConversation(bookId, sessionId),
    staleTime: 30_000,
  })
}

export async function streamBookChat(
  bookId: number,
  request: ChatStreamRequest,
  signal: AbortSignal,
  handlers: {
    onMeta: (meta: ChatStreamMeta) => void
    onText: (text: string) => void
  },
): Promise<ChatStreamDone> {
  const { data } = await http.post<ReadableStream<Uint8Array>>(
    `/books/${bookId}/chat/stream`,
    request,
    {
      adapter: 'fetch',
      responseType: 'stream',
      headers: { Accept: 'text/event-stream' },
      signal,
      timeout: 100_000,
    },
  )
  const reader = data.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) throw new ApiError('书籍对话意外中断')
      const frames = (buffer + decoder.decode(value, { stream: true })).split(/\r?\n\r?\n/)
      buffer = frames.pop()!
      for (const frame of frames) {
        const event = frame.match(/^event: *(\w+)/m)?.[1]
        if (!event) continue
        const payload = JSON.parse(frame.match(/^data: *(.*)$/m)?.[1] ?? '')
        if (event === 'meta') handlers.onMeta(payload)
        if (event === 'token') handlers.onText(payload.text)
        if (event === 'error') throw new ApiError(payload.message, payload.code)
        if (event === 'done') return payload
      }
    }
  } finally {
    await reader.cancel()
  }
}
