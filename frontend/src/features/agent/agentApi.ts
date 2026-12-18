import { postEventStream } from '@/shared/api/eventStream'
import { apiRequest } from '@/shared/api/http'
import { visibleAgentStep, type AssistantCitation, type AssistantStep } from '@/features/assistant/assistantApi'
import { readerTimeZone } from '@/features/stats/statsApi'

export type ScopeLevel = 'SELECTION' | 'CHAPTER' | 'READ_SO_FAR' | 'WHOLE_BOOK' | 'LIBRARY'

export type BookDrawerScopeLevel = Exclude<ScopeLevel, 'SELECTION'>

export interface SelectionAnchor {
  quote: string
  cfi?: string | null
  beforeContext?: string | null
  afterContext?: string | null
}

export interface GraphAnchor {
  concept?: string | null
  noteId?: number | null
  linkId?: number | null
  communityId?: number | null
}

export interface ReadingScope {
  level: ScopeLevel
  bookId?: number | null
  spineIndex?: number | null
  spoilerGuard?: boolean
  chapterFraction?: number | null
  pageAnchorExcerpt?: string | null
  maxChunkIndex?: number | null
  selection?: SelectionAnchor | null
  graphAnchor?: GraphAnchor | null
  allowExternalKnowledge?: boolean
}

export interface McpServerStatus {
  key: 'webSearch' | 'tavily' | string
  label: string
  toolName: string
  enabled: boolean
  connected: boolean
  discoveredTools: number
}

export interface ReadingAgentRequest {
  replyTo?: string
  readingLink?: ReadingLink
  sessionId?: number
  requestId: string
  question: string
  intentHint?: string
  scope: ReadingScope
}

export interface ReadingLink {
  step: 'DISCOVER' | 'COMPARE' | 'DRAFT'
  originRequestId: string
  sourceBookId: number
  targetBookId?: number
  allowShelf: boolean
  useHighlights: boolean
}

export function closeReadingLink(sessionId: number) {
  return apiRequest<boolean>({ method: 'POST', url: `/agent/links/${sessionId}/close` })
}

export type AgentActionType = 'PLAN_PROPOSAL' | 'SAVE_ANNOTATION' | 'DRAFT_REFLECTION' | 'GRAPH_LINK' | string

export interface AgentActionProposal {
  type: AgentActionType
  proposalId: number | null
  summary: string | null
  payload?: Record<string, unknown>
  receipt?: ConfirmAgentProposalResult
}

export interface ReadingAgentMeta {
  sessionId: number
  requestId: string
  scopeLevel: ScopeLevel
  spoilerGuard: boolean
}

export interface ReadingAgentContextEvent {
  task?: 'LEGACY' | 'EXPLAIN_SELECTION' | 'ENTITY_RECALL' | 'CROSS_BOOK_COMPARE' | 'DIRECT_STATS' | 'HISTORY_UNAVAILABLE' | 'RESUME_READING' | 'LINKED_READING' | 'MEMORY_RECALL' | 'BOOK_QA'
  linkStep?: ReadingLink['step']
  comparisonOutcome?: 'COMPLETE' | 'PARTIAL' | 'CLARIFY' | 'ABSTAIN'
  entityOutcome?: 'EXACT' | 'CANDIDATE' | 'MENTION' | 'CLARIFY' | 'NO_POSITION' | 'EMPTY' | 'UNAVAILABLE'
  scopeLevel: ScopeLevel
  spoilerGuard: boolean
  toolCalls: number
  decisionRounds: number
  evidence: number
  hydratedEvidence?: number
  evidenceTokens?: number
}

export interface ReadingAgentTurnUsage {
  runId?: number | null
  model?: string | null
  promptTokens: number | null
  completionTokens: number | null
  totalTokens: number | null
  costUsd?: number | null
  durationMs: number
  fallbackUsed?: boolean
}

export interface ReadingAgentDone {
  sessionId: number
  requestId: string
  scopeLevel: ScopeLevel
  spoilerGuard: boolean
  content: string
  citations: AssistantCitation[]
  actions: AgentActionProposal[]
  actionReceipts?: Record<number, ConfirmAgentProposalResult>
  usage?: ReadingAgentTurnUsage | null
  choices?: string[]
}

export function getRunCosts(runId: number) {
  return apiRequest<{
    foregroundCalls: number
    backgroundCalls: number
    foregroundCostUsd: number | null
    backgroundCostUsd: number | null
  }>({ method: 'GET', url: `/ai/usage/runs/${runId}` })
}

export function formatTurnUsage(usage: ReadingAgentTurnUsage): string {
  const parts: string[] = []
  if (usage.model === 'direct-stats') {
    parts.push('直答')
  } else if (usage.model) {
    parts.push(usage.model)
  }
  parts.push(usage.totalTokens == null
    ? '用量未知'
    : `${new Intl.NumberFormat('zh-CN').format(usage.totalTokens)} tok`)
  if (usage.costUsd != null && Number.isFinite(Number(usage.costUsd)) && Number(usage.costUsd) > 0) {
    const cost = Number(usage.costUsd)
    parts.push(cost < 0.0001 ? '< $0.0001' : cost < 0.01 ? `$${cost.toFixed(4)}` : `$${cost.toFixed(2)}`)
  }
  if (usage.durationMs != null && Number.isFinite(Number(usage.durationMs)) && Number(usage.durationMs) > 0) {
    const ms = Math.round(Number(usage.durationMs))
    parts.push(ms >= 1000 ? `${(ms / 1000).toFixed(1)}s` : `${ms}ms`)
  }
  if (usage.fallbackUsed) {
    parts.push('已降级')
  }
  return parts.join(' · ')
}

export interface ScopeOption {
  value: BookDrawerScopeLevel
  label: string
  hint: string
  spoilerGuard: boolean
}

export const BOOK_SCOPE_OPTIONS: ScopeOption[] = [
  {
    value: 'READ_SO_FAR',
    label: '已读防剧透',
    hint: '仅依据你已读到的进度与笔记回答，不剧透后续情节',
    spoilerGuard: true,
  },
  {
    value: 'CHAPTER',
    label: '仅当前章',
    hint: '聚焦当前阅读章节与本页上下文',
    spoilerGuard: true,
  },
  {
    value: 'WHOLE_BOOK',
    label: '整本书',
    hint: '允许结合全书章节脉络与结构回答',
    spoilerGuard: false,
  },
  {
    value: 'LIBRARY',
    label: '联查全书架',
    hint: '串联你书架上其他书的笔记、图谱与长期记忆',
    spoilerGuard: false,
  },
]

export interface QuickPromptChip {
  id: string
  label: string
  question: string
  intentHint: string
}

export const BOOK_QUICK_PROMPTS: QuickPromptChip[] = [
  {
    id: 'catchup',
    label: '接上戏',
    question: '帮我快速回顾读到这里之前的关键情节、核心概念与人物脉络，方便我接上继续读。',
    intentHint: 'CATCHUP',
  },
  {
    id: 'quiz',
    label: '出题考考我',
    question: '请根据我目前已读的内容，出 2 道能检验深度理解的思考题（先别给答案，等我回答）。',
    intentHint: 'SOCRATIC_QUIZ',
  },
  {
    id: 'characters',
    label: '梳理已出场人物',
    question: '请严格在不剧透的前提下，梳理目前已出场的重要人物或核心概念及其关系。',
    intentHint: 'ENTITY_RECAP',
  },
  {
    id: 'reflection',
    label: '整理笔记成札记',
    question: '请结合我在这本书里的划线和批注，帮我整理成一段结构清晰的读书札记草稿。',
    intentHint: 'DRAFT_REFLECTION',
  },
]

const SCOPE_QUESTION_OVERRIDES: Record<BookDrawerScopeLevel, Partial<Record<string, string>>> = {
  READ_SO_FAR: {},
  CHAPTER: {
    catchup: '请仅回顾本章已读部分的关键情节、核心概念与人物关系，方便我接上继续读。',
    quiz: '请根据本章内容，出 2 道能检验深度理解的思考题（先别给答案，等我回答）。',
    characters: '请聚焦当前章节，梳理本章出现的重要人物、核心概念及其关系。',
    reflection: '请仅根据本章已读原文，帮我整理成一段结构清晰的读书札记草稿。',
  },
  WHOLE_BOOK: {
    catchup: '请结合全书（含后续章节与结局），从整体结构回顾关键情节、核心概念与人物脉络。',
    quiz: '请根据全书内容（含后续章节与结局），出 2 道能检验深度理解的思考题（先别给答案，等我回答）。',
    characters: '请结合全书（含后续章节与结局），梳理重要人物、核心概念及其关系。',
    reflection: '请结合我在整本书里的划线和批注，帮我整理成一段结构清晰的读书札记草稿。',
  },
  LIBRARY: {
    catchup: '请跨书回顾相关书籍的关键情节、核心概念与人物脉络。',
    quiz: '请根据书架中相关书籍，出 2 道能检验跨书理解的思考题（先别给答案，等我回答）。',
    characters: '请跨书梳理相关人物、核心概念及其关系。',
    reflection: '请结合相关书籍的划线和批注，帮我整理成一段结构清晰的跨书札记草稿。',
  },
}

export function bookQuickPromptsForScope(scope: BookDrawerScopeLevel): QuickPromptChip[] {
  const overrides = SCOPE_QUESTION_OVERRIDES[scope] ?? {}
  return BOOK_QUICK_PROMPTS.map(chip => ({
    ...chip,
    question: overrides[chip.id] ?? chip.question,
  }))
}

export const SCOPE_LEVEL_LABELS: Record<ScopeLevel, string> = {
  SELECTION: '选中片段',
  CHAPTER: '当前章',
  READ_SO_FAR: '已读防剧透',
  WHOLE_BOOK: '整本书',
  LIBRARY: '全书架',
}

export interface ConfirmAgentProposalResult {
  type: AgentActionType
  resourceId: number | null
  message: string
}

export async function getMcpStatus(): Promise<McpServerStatus[]> {
  const data = await apiRequest<McpServerStatus[]>({ method: 'GET', url: '/agent/mcp/status' })
  return Array.isArray(data) ? data : []
}

export async function confirmAgentProposal(
  type: AgentActionType,
  payload: Record<string, unknown>,
  requestId: string,
  actionIndex: number,
  editedContent?: string,
): Promise<ConfirmAgentProposalResult> {
  if (!requestId?.trim() || !Number.isSafeInteger(actionIndex) || actionIndex < 0) {
    throw new Error('缺少原提案标识，无法保存')
  }
  if (editedContent !== undefined && (type !== 'DRAFT_REFLECTION' || !editedContent.trim() || editedContent.length > 10000)) {
    throw new Error('札记正文长度应为 1 至 10000 字')
  }
  return apiRequest({
    method: 'POST',
    url: '/agent/proposals/confirm',
    data: { type, payload, requestId, actionIndex, ...(editedContent !== undefined ? { editedContent } : {}) },
  })
}

export function streamReadingAgent(
  request: ReadingAgentRequest,
  signal: AbortSignal,
  handlers: {
    onMeta?: (meta: ReadingAgentMeta) => void
    onStep?: (step: AssistantStep) => void
    onContext?: (context: ReadingAgentContextEvent) => void
    onText: (text: string) => void
  },
): Promise<ReadingAgentDone> {
  const tz = readerTimeZone()
  // An explicit stop can reach another node even while the original servlet is waiting for its first token.
  const cancel = () => {
    void apiRequest({ method: 'POST', url: `/agent/requests/${encodeURIComponent(request.requestId)}/cancel` })
      .catch(() => undefined)
  }
  signal.addEventListener('abort', cancel, { once: true })
  return postEventStream<ReadingAgentDone>(
    '/agent/stream',
    request,
    {
      signal,
      params: tz ? { tz } : undefined,
      interruptedMessage: '伴读助手的回答意外中断',
      timeout: 120_000,
    },
    (event, data) => {
      if (event === 'meta') handlers.onMeta?.(data)
      if (event === 'step' && visibleAgentStep(data?.node)) handlers.onStep?.(data)
      if (event === 'context') handlers.onContext?.(data)
      if (event === 'token' && typeof data?.text === 'string') handlers.onText(data.text)
      if (event !== 'done') return
      const done = data as ReadingAgentDone
      done.actions = (done.actions ?? []).map((action, index) => {
        const receipt = done.actionReceipts?.[index]
        return receipt?.type === action.type ? { ...action, receipt } : action
      })
      return done
    },
  ).finally(() => signal.removeEventListener('abort', cancel))
}
