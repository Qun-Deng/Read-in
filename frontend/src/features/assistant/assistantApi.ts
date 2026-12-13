import type { RouteLocationRaw } from 'vue-router'

import { apiRequest } from '@/shared/api/http'
import { postEventStream } from '@/shared/api/eventStream'
import { readerTimeZone } from '@/features/stats/statsApi'

export type CitationType = 'NOTE' | 'REFLECTION' | 'PASSAGE'

export type AssistantMode = 'AUTO' | 'FACT_QA' | 'IDEA_SYNTHESIS' | 'SOCRATIC_DIALOGUE' | 'PLAN_COACH'

export interface AssistantStep {
  node: string
  label: string
  summary: string
  durationMs?: number
}

export interface AgentTraceStep {
  stepIndex: number
  nodeName: string
  summary: string
  durationMs: number
  createdAt?: string
}

export function traceStepsToAgentSteps(steps?: AgentTraceStep[]): AssistantStep[] {
  return (steps ?? []).map(step => ({
    node: step.nodeName,
    label: '',
    summary: step.summary,
    durationMs: step.durationMs,
  }))
}

export interface AssistantContextEvent {
  toolCalls: number
  evidence: number
  mode?: AssistantMode
  modeLabel?: string
  reflectionRounds?: number
}

export function citationBasisLabel(citations: readonly unknown[], hasExternalSource = false): string {
  let base = '书内原文'
  if (!citations || citations.length === 0) {
    base = '未引用书内资料 · 含通识或推断'
  } else {
    const types = new Set<string>()
    for (const citation of citations) {
      if (citation && typeof citation === 'object' && 'type' in citation) {
        const type = (citation as { type?: unknown }).type
        if (typeof type === 'string' && type) types.add(type)
      }
    }
    const hasPassage = types.size === 0 || types.has('PASSAGE')
    const hasNotes = types.has('NOTE') || types.has('REFLECTION')
    base = hasPassage && hasNotes ? '书内原文 + 读者笔记' : hasNotes ? '读者笔记' : '书内原文'
  }
  if (!hasExternalSource) return base
  return base.startsWith('未引用') ? '联网资料' : `${base} + 联网资料`
}

export function hasExternalSearchStep(steps?: AssistantStep[]): boolean {
  return (steps ?? []).some(step => (step.node ?? '').includes('search_web'))
}

export interface AssistantCitation {
  /** N#, R# or C#, as written in the answer. */
  label: string
  type: CitationType
  refId: number
  bookId: number
  bookTitle: string
  chapterTitle: string | null
  excerpt: string
  cfi: string | null
  spineIndex: number | null
}

export interface AssistantAction {
  type: 'PLAN_PROPOSAL'
  proposalId: number
  summary: string | null
}

export interface AssistantMessage {
  id: number
  requestId: string
  role: 'USER' | 'ASSISTANT'
  content: string | null
  status: 'PENDING' | 'COMPLETED' | 'FAILED'
  createdAt: string
  citations: AssistantCitation[]
  actions: AssistantAction[]
  steps?: AgentTraceStep[]
}

export interface AssistantSession {
  id: number
  title: string | null
  preview: string | null
  questionCount: number
  createdAt: string
  updatedAt: string
}

export interface AssistantConversation {
  id: number
  title: string | null
  createdAt: string
  updatedAt: string
  messages: AssistantMessage[]
}

export interface AssistantAnswer {
  sessionId: number
  requestId: string
  answer: string
  citations: AssistantCitation[]
  actions: AssistantAction[]
}

export function listAssistantSessions(): Promise<AssistantSession[]> {
  return apiRequest({ method: 'GET', url: '/assistant/sessions' })
}

export function getAssistantConversation(sessionId: number): Promise<AssistantConversation> {
  return apiRequest({ method: 'GET', url: `/assistant/sessions/${sessionId}` })
}

export function renameAssistantSession(sessionId: number, title: string): Promise<AssistantSession> {
  return apiRequest({
    method: 'PATCH',
    url: `/assistant/sessions/${sessionId}`,
    data: { title },
  })
}

export function deleteAssistantSession(sessionId: number): Promise<null> {
  return apiRequest({
    method: 'DELETE',
    url: `/assistant/sessions/${sessionId}`,
  })
}

export function sessionDisplayTitle(session: Pick<AssistantSession, 'title' | 'preview'>): string {
  const custom = session.title?.trim()
  if (custom) return custom
  const preview = session.preview?.replace(/\s+/g, ' ').trim()
  return preview || '未命名对话'
}

export function askAssistant(
  request: { sessionId?: number; requestId: string; question: string; mode?: AssistantMode },
  signal: AbortSignal,
  handlers: {
    onMeta: (meta: { sessionId: number; requestId: string }) => void
    onStep?: (step: AssistantStep) => void
    onContext: (context: AssistantContextEvent) => void
    onText: (text: string) => void
  },
): Promise<AssistantAnswer> {
  const tz = readerTimeZone()
  const payload = request.mode && request.mode !== 'AUTO'
    ? request
    : { sessionId: request.sessionId, requestId: request.requestId, question: request.question }
  return postEventStream<AssistantAnswer>(
    '/assistant/stream',
    payload,
    { signal, params: tz ? { tz } : undefined, interruptedMessage: '伴读助手的回答意外中断', timeout: 120_000 },
    (event, data) => {
      if (event === 'meta') handlers.onMeta(data)
      if (event === 'step') handlers.onStep?.(data)
      if (event === 'context') handlers.onContext(data)
      if (event === 'token') handlers.onText(data.text)
      return event === 'done' ? data : undefined
    },
  )
}

export const CITATION_TYPE_LABELS: Record<CitationType, string> = {
  NOTE: '划线',
  REFLECTION: '札记',
  PASSAGE: '原文',
}

export function citationLocation(citation: AssistantCitation): RouteLocationRaw {
  if (citation.type === 'NOTE' && citation.cfi) {
    return { name: 'reader', params: { bookId: citation.bookId }, query: { cfi: citation.cfi } }
  }
  if (citation.type === 'REFLECTION') {
    return { name: 'book', params: { bookId: citation.bookId }, query: { tab: 'reflections' } }
  }
  return {
    name: 'reader',
    params: { bookId: citation.bookId },
    query: citation.spineIndex ? { spine: String(citation.spineIndex) } : {},
  }
}

export type AnswerPart = { kind: 'text'; text: string } | { kind: 'cite'; label: string }

/** Splits an answer into text and [N1]-style markers so the markers can be rendered as links. */
export function splitCitations(text: string): AnswerPart[] {
  const parts: AnswerPart[] = []
  let last = 0
  for (const match of text.matchAll(/\[([CNR][1-9]\d{0,3})]/g)) {
    if (match.index! > last) parts.push({ kind: 'text', text: text.slice(last, match.index) })
    parts.push({ kind: 'cite', label: match[1]! })
    last = match.index! + match[0].length
  }
  if (last < text.length) parts.push({ kind: 'text', text: text.slice(last) })
  return parts
}
