import { queryOptions } from '@tanstack/vue-query'

import { apiRequest } from '@/shared/api/http'
import { postEventStream } from '@/shared/api/eventStream'
import type { AgentTraceStep } from '@/features/assistant/assistantApi'
import type { ReadingAgentTurnUsage } from '@/features/agent/agentApi'

export interface ChatCitation {
  bookId?: number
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
  usage?: ReadingAgentTurnUsage | null
  id: number
  requestId: string
  role: 'USER' | 'ASSISTANT'
  content: string | null
  status: 'PENDING' | 'COMPLETED' | 'FAILED'
  reviewSpineIndex: number | null
  maxChunkIndex: number | null
  createdAt: string
  citations: ChatCitation[]
  steps?: AgentTraceStep[]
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

export function deleteChatSession(bookId: number, sessionId: number): Promise<void> {
  return apiRequest({
    method: 'DELETE',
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

export function streamBookChat(
  bookId: number,
  request: ChatStreamRequest,
  signal: AbortSignal,
  handlers: {
    onMeta: (meta: ChatStreamMeta) => void
    onText: (text: string) => void
  },
): Promise<ChatStreamDone> {
  return postEventStream<ChatStreamDone>(
    `/books/${bookId}/chat/stream`,
    request,
    { signal, interruptedMessage: '书籍对话意外中断' },
    (event, payload) => {
      if (event === 'meta') handlers.onMeta(payload)
      if (event === 'token') handlers.onText(payload.text)
      return event === 'done' ? payload : undefined
    },
  )
}
