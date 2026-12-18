<script setup lang="ts">
import { useDraft } from '@/shared/useDraft'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import {
  ArrowDown,
  ArrowUpRight,
  BookOpen,
  CalendarClock,
  Globe,
  Library,
  LoaderCircle,
  MessageSquarePlus,
  RefreshCw,
  Send,
  ShieldCheck,
  Sparkles,
  Square,
  Trash2,
  X,
} from 'lucide-vue-next'
import { useQuery, useQueryClient } from '@tanstack/vue-query'

import {
  BOOK_SCOPE_OPTIONS,
  bookQuickPromptsForScope,
  confirmAgentProposal,
  getMcpStatus,
  SCOPE_LEVEL_LABELS,
  streamReadingAgent,
  type AgentActionProposal,
  type BookDrawerScopeLevel,
  type QuickPromptChip,
  type ReadingAgentDone,
  type ReadingAgentRequest,
  type ReadingScope,
} from '@/features/agent/agentApi'
import TurnUsageMeta from '@/features/agent/TurnUsageMeta.vue'
import AgentTraceBar from '@/features/agent/AgentTraceBar.vue'
import type { AssistantCitation, AssistantStep } from '@/features/assistant/assistantApi'
import { citationBasisLabel, hasExternalSearchStep, traceStepsToAgentSteps } from '@/features/assistant/assistantApi'
import type { ParseJobStatus } from '@/features/book/types'
import { confirmPlanProposal, rejectPlanProposal } from '@/features/plan/planApi'
import type { SelectionAskRequest } from '@/features/reader/components/HighlightPopover.vue'
import QuickReadingAnswer from '@/features/reader/components/QuickReadingAnswer.vue'
import LinkedReadingPanel, { type LinkOrigin } from './LinkedReadingPanel.vue'
import AnswerDraft from '@/features/reflection/AnswerDraft.vue'
import ReflectionEditor from '@/features/reflection/ReflectionEditor.vue'
import { confirmEdited } from '@/features/reflection/reflectionApi'
import { savedScope, type ReadingBrief, type ReadingSource } from '@/features/reader/readingBrief'
import { ApiError } from '@/shared/api/api-error'
import ConfirmModal from '@/shared/components/ConfirmModal.vue'
import MarkdownContent from '@/shared/markdown/MarkdownContent.vue'

import {
  chatSessionsQuery,
  deleteChatSession,
  getChatConversation,
  type ChatCitation,
  type ChatConversation,
  type ChatMessageDetail,
} from './chatApi'

const props = defineProps<{
  bookId: number
  parseStatus: ParseJobStatus | null
  parseRetrying?: boolean
  spineIndex?: number
  chapterFraction?: number
  pageAnchorExcerpt?: string
  selectionAsk?: SelectionAskRequest | null
  brief?: ReadingBrief | null
}>()
const emit = defineEmits<{
  linkMode: [enabled: boolean]
  close: []
  expand: []
  preview: [source: ReadingSource]
  consumeSelectionAsk: []
  retryParse: []
}>()

const queryClient = useQueryClient()
const briefAnswer = shallowRef<ReadingAgentDone | null>(null)
const selectedSessionId = ref<number | null>(null)
const selectedScope = ref<BookDrawerScopeLevel>(props.brief ? 'READ_SO_FAR' : savedScope(props.bookId))
watch(selectedScope, (value) => {
  try {
    window.sessionStorage.setItem(`readin.bookChat.scope.${props.bookId}`, value)
  } catch {
    // Ignore storage unavailability
  }
})
const allowExternalKnowledge = ref(false)
const activeSelection = ref<SelectionAskRequest['selection'] | null>(null)
const { text: question } = useDraft(() => 'bookChat.' + props.bookId + '.' + (selectedSessionId.value ?? 'new'))
const pendingQuestion = ref('')
const partial = ref('')
const streamNote = ref('')
const streamSteps = ref<AssistantStep[]>([])
const streamEvidenceCount = ref(0)
const streamError = ref('')
const attemptEnded = ref(false)
const active = shallowRef<AbortController>()
const scrollArea = ref<HTMLElement | null>(null)
const followAnswer = ref(true)
const requestMode = ref<BookDrawerScopeLevel>('READ_SO_FAR')
const requestWeb = ref(false)
const retryScopeChanged = computed(() => requestMode.value !== selectedScope.value
  || requestWeb.value !== allowExternalKnowledge.value)
const waitingForRetry = ref(false)
const composer = ref<HTMLTextAreaElement>()

function trackScroll() {
  const area = scrollArea.value
  if (!area?.clientHeight) return
  followAnswer.value = area.scrollHeight - area.scrollTop - area.clientHeight < 48
}

function latest() {
  followAnswer.value = true
  if (scrollArea.value) scrollArea.value.scrollTop = scrollArea.value.scrollHeight
}
const messageActions = ref<Record<string, AgentActionProposal[]>>({})
const messageCitationsMeta = ref<Record<string, ReadingSource[]>>({})
const messageTraces = ref<Record<string, { steps: AssistantStep[]; evidenceCount: number }>>({})
const deletingSession = ref(false)
const deleteBusy = ref(false)
const deleteError = ref('')
const proposalState = ref<Record<number, 'confirming' | 'confirmed' | 'rejected' | 'error'>>({})
const actionCardState = ref<Record<string, { status: 'confirming' | 'confirmed' | 'rejected' | 'error'; message?: string }>>({})
let lastRequest: ReadingAgentRequest | null = null
// A brief owns one new turn. Never attach a late session-list response to it.
let initializedSelection = Boolean(props.brief)

const sessions = useQuery(chatSessionsQuery(props.bookId))
const mcpStatusQuery = useQuery({
  queryKey: ['agent-mcp-status'],
  queryFn: async () => {
    try {
      return await getMcpStatus()
    } catch {
      return []
    }
  },
  staleTime: 60_000,
})
const enabledMcpServers = computed(() => (
  (mcpStatusQuery.data.value ?? []).filter((item) => item.enabled)
))
function toggleExternalKnowledge(): void {
  allowExternalKnowledge.value = !allowExternalKnowledge.value
}
const externalKnowledgeHint = computed(() => {
  const names = enabledMcpServers.value.map((item) => item.label).join('、')
  return names ? `允许调用外部 MCP（${names}）查询书外背景知识` : '允许联网查询书外背景知识'
})
const conversation = useQuery({
  queryKey: computed(() => ['chat-conversation', props.bookId, selectedSessionId.value]),
  queryFn: () => getChatConversation(props.bookId, selectedSessionId.value!),
  enabled: computed(() => selectedSessionId.value !== null),
  staleTime: 30_000,
})
const messages = computed(() => conversation.data.value?.messages ?? [])
const linkOrigin = ref<LinkOrigin | null>(null)
watch(linkOrigin, value => emit('linkMode', Boolean(value)))
const explainedSelection = props.brief?.kind === 'explain' ? props.brief.selection.quoteText : ''
const linkable = computed(() => {
  const answer = messages.value.at(-1)
  if (answer?.role !== 'ASSISTANT' || answer.status !== 'COMPLETED') return
  const source = citationsForMessage(answer).find(c => /^C\d+$/.test(c.label)
    && (!c.bookId || c.bookId === props.bookId) && c.excerpt)
  const excerpt = source?.excerpt || (answer.requestId === briefAnswer.value?.requestId ? explainedSelection : '')
  if (excerpt && selectedScope.value !== 'LIBRARY') return { bookId: props.bookId, requestId: answer.requestId, excerpt }
})

function beginLink(prompt = '') {
  const anchor = linkable.value
  if (!anchor) return
  linkOrigin.value = { ...anchor, question: prompt }
  if (props.brief) emit('expand')
}
const streaming = computed(() => Boolean(active.value))
const hasUnresolvedRequest = computed(() => (
  Boolean(pendingQuestion.value) && Boolean(streamError.value)
))
const ready = computed(() => props.parseStatus === 'READY')
const canSend = computed(() => (
  ready.value
  && !streaming.value
  && !hasUnresolvedRequest.value
  && question.value.trim().length > 0
))
const activeScopeOption = computed(() => (
  BOOK_SCOPE_OPTIONS.find((item) => item.value === selectedScope.value) ?? BOOK_SCOPE_OPTIONS[0]!
))
const quickPrompts = computed(() => bookQuickPromptsForScope(selectedScope.value))
const effectiveSpoilerGuard = computed(() => (
  activeSelection.value
    ? selectedScope.value !== 'WHOLE_BOOK'
    : activeScopeOption.value.spoilerGuard
))
const scopeEmptyHint = computed(() => {
  if (selectedScope.value === 'WHOLE_BOOK') return '已切换为「整本书」范围，可结合全书与结局作答'
  if (selectedScope.value === 'CHAPTER') return '当前仅聚焦本章内容与本页上下文'
  if (selectedScope.value === 'LIBRARY') return '已切换为「全书架」范围，会跨书联查，且可能包含未读章节'
  return '默认仅检索你已读进度，避免剧透后续内容'
})
const sessionsError = computed(() => (
  sessions.error.value instanceof ApiError
    ? sessions.error.value.userMessage
    : '对话记录暂时无法加载'
))
const conversationError = computed(() => (
  conversation.error.value instanceof ApiError
    ? conversation.error.value.userMessage
    : '这段对话暂时无法加载'
))

watch(() => sessions.data.value, (items) => {
  if (initializedSelection || selectedSessionId.value !== null || !items?.length) return
  selectedSessionId.value = items[0]!.id
  initializedSelection = true
}, { immediate: true })

watch(
  () => [messages.value.length, pendingQuestion.value, partial.value, streamSteps.value.length, streamError.value],
  () => { if (followAnswer.value) latest() },
  { flush: 'post' },
)

watch(
  () => [props.selectionAsk, ready.value] as const,
  ([incoming, isReady]) => {
    if (!incoming) return
    activeSelection.value = incoming.selection
    if (incoming.autoSend && isReady && !streaming.value && !hasUnresolvedRequest.value) {
      const req = buildRequest(incoming.question, incoming.intentHint, incoming.selection)
      activeSelection.value = null
      emit('consumeSelectionAsk')
      lastRequest = req
      void runStream(req)
    } else if (!incoming.autoSend) {
      question.value = incoming.question
      emit('consumeSelectionAsk')
    } else if (!isReady) {
      question.value = incoming.question
      emit('consumeSelectionAsk')
    }
  },
  { immediate: true },
)

onMounted(() => {
  const brief = props.brief
  if (brief?.kind !== 'resume') return
  const question = brief.days >= 7
    ? '我有一周以上没读这本书了，请从前文的重要人物、概念和最近进展帮我接上。'
    : '我有几天没读这本书了，请简短回顾断点前最重要的进展。'
  const request = buildRequest(question, 'RESUME_READING')
  request.scope.pageAnchorExcerpt = brief.beforePage ?? null
  lastRequest = request
  void runStream(request)
})

function sessionLabel(preview: string | null, updatedAt: string): string {
  const date = new Intl.DateTimeFormat('zh-CN', {
    month: 'numeric',
    day: 'numeric',
  }).format(new Date(updatedAt))
  const text = preview?.replace(/\s+/g, ' ').trim() || '空白对话'
  return `${date} · ${text.length > 36 ? `${text.slice(0, 36)}…` : text}`
}

function selectSession(): void {
  followAnswer.value = true
  pendingQuestion.value = ''
  partial.value = ''
  streamNote.value = ''
  streamSteps.value = []
  streamError.value = ''
  lastRequest = null
}

function startNewConversation(): void {
  if (streaming.value) return
  followAnswer.value = true
  initializedSelection = true
  selectedSessionId.value = null
  pendingQuestion.value = ''
  partial.value = ''
  streamNote.value = ''
  streamSteps.value = []
  streamError.value = ''
  lastRequest = null
}

function traceStepsFor(message: ChatMessageDetail): AssistantStep[] {
  if (message.steps?.length) return traceStepsToAgentSteps(message.steps)
  return messageTraces.value[message.requestId]?.steps ?? []
}

function traceEvidenceFor(message: ChatMessageDetail): number | undefined {
  return messageTraces.value[message.requestId]?.evidenceCount
}

function requestDeleteSession(): void {
  if (selectedSessionId.value === null || streaming.value) return
  deleteError.value = ''
  deletingSession.value = true
}

async function confirmDeleteSession(): Promise<void> {
  const sessionId = selectedSessionId.value
  if (sessionId === null) return
  deleteBusy.value = true
  deleteError.value = ''
  try {
    await deleteChatSession(props.bookId, sessionId)
    await queryClient.invalidateQueries({ queryKey: ['chat-sessions', props.bookId] })
    queryClient.removeQueries({ queryKey: ['chat-conversation', props.bookId, sessionId] })
    deletingSession.value = false
    startNewConversation()
  } catch (cause) {
    deleteError.value = cause instanceof ApiError ? cause.userMessage : '删除对话失败，请重试'
  } finally {
    deleteBusy.value = false
  }
}

function clearActiveSelection(): void {
  activeSelection.value = null
}

function streamMessage(cause: unknown): string {
  if (!(cause instanceof ApiError)) return '生成中断，请重试'
  if (cause.code === 0) return '网络连接中断，可重试本次提问'
  if (cause.code === 504) return '生成超时，可重试本次提问'
  if (cause.code === 410) return '上次生成已结束，未保存回答。重新生成将发起新的请求。'
  if (cause.code === 409) return '这次提问状态已变化，请开始新对话'
  if ([500, 502, 503].includes(cause.code)) return '本次未能完成查证，请稍后重试'
  return cause.userMessage || '生成中断，请重试'
}

function buildScope(
  selectionOverride?: SelectionAskRequest['selection'] | null,
  scopeOverride?: BookDrawerScopeLevel,
): ReadingScope {
  const selection = selectionOverride ?? activeSelection.value
  const level = scopeOverride ?? selectedScope.value
  if (selection) {
    const wholeBookSelection = level === 'WHOLE_BOOK'
    return {
      level: wholeBookSelection ? 'WHOLE_BOOK' : 'SELECTION',
      bookId: props.bookId,
      spineIndex: wholeBookSelection ? null : (props.spineIndex ?? null),
      spoilerGuard: !wholeBookSelection,
      chapterFraction: wholeBookSelection ? null : (props.chapterFraction ?? null),
      pageAnchorExcerpt: wholeBookSelection ? null : ((selection.beforeContext ?? '') + selection.quoteText).slice(-220),
      selection: {
        quote: selection.quoteText,
        cfi: selection.cfiRange,
        beforeContext: selection.beforeContext ?? null,
        ...(wholeBookSelection ? { afterContext: selection.afterContext ?? null } : {}),
      },
      ...(allowExternalKnowledge.value ? { allowExternalKnowledge: true } : {}),
    }
  }
  const option = BOOK_SCOPE_OPTIONS.find((item) => item.value === level) ?? BOOK_SCOPE_OPTIONS[0]!
  return {
    level,
    bookId: props.bookId,
    spineIndex: level === 'WHOLE_BOOK' ? null : (props.spineIndex ?? null),
    spoilerGuard: option.spoilerGuard,
    chapterFraction: level === 'WHOLE_BOOK' ? null : (props.chapterFraction ?? null),
    pageAnchorExcerpt: level === 'WHOLE_BOOK' ? null : (props.pageAnchorExcerpt ?? null),
    ...(allowExternalKnowledge.value ? { allowExternalKnowledge: true } : {}),
  }
}

function buildRequest(
  text: string,
  intentHint?: string,
  selectionOverride?: SelectionAskRequest['selection'] | null,
  scopeOverride?: BookDrawerScopeLevel,
): ReadingAgentRequest {
  const request: ReadingAgentRequest = {
    requestId: crypto.randomUUID(),
    question: text,
    scope: buildScope(selectionOverride, scopeOverride),
  }
  if (selectedSessionId.value !== null) {
    request.sessionId = selectedSessionId.value
  }
  if (intentHint) {
    request.intentHint = intentHint
  }
  return request
}

function toChatCitations(citations: AssistantCitation[]): ChatCitation[] {
  return citations.map((item) => ({
    label: item.label,
    chunkId: item.refId,
    bookId: item.bookId,
    chapterTitle: item.chapterTitle ?? item.bookTitle ?? '',
    spineIndex: item.spineIndex ?? 1,
    chunkIndex: 0,
    excerpt: item.excerpt,
  }))
}

function toDisplayCitations(citations: AssistantCitation[]): ReadingSource[] {
  return citations.map((item) => ({
    label: item.label,
    chapterTitle: item.chapterTitle
      ? (item.bookTitle && item.bookId !== props.bookId ? `${item.bookTitle} · ${item.chapterTitle}` : item.chapterTitle)
      : (item.bookTitle ?? '原文依据'),
    spineIndex: item.spineIndex,
    cfi: item.cfi,
    bookId: item.bookId,
    bookTitle: item.bookTitle,
    excerpt: item.excerpt,
  }))
}

function citationsForMessage(message: ChatMessageDetail): ReadingSource[] {
  if (message.role !== 'ASSISTANT') return []
  const enriched = messageCitationsMeta.value[message.requestId]
  if (enriched) return enriched
  return message.citations.map((item) => ({
    label: item.label,
    bookId: item.bookId ?? props.bookId,
    cfi: null,
    chapterTitle: item.chapterTitle,
    spineIndex: item.spineIndex,
    excerpt: item.excerpt,
  }))
}

function canPreview(source: ReadingSource): boolean {
  if (source.bookId !== props.bookId || streaming.value) return false
  if (source.spineIndex && props.spineIndex && source.spineIndex > props.spineIndex && effectiveSpoilerGuard.value) return false
  return !!(source.cfi || source.spineIndex)
}

function sourceByLabel(message: ChatMessageDetail, label: string) {
  return citationsForMessage(message).find(source => source.label === label && canPreview(source))
}

function previewLabel(message: ChatMessageDetail, label: string) {
  const source = sourceByLabel(message, label)
  if (source) emit('preview', source)
}

function userMessage(request: ReadingAgentRequest): ChatMessageDetail {
  return {
    id: -Date.now(),
    requestId: request.requestId,
    role: 'USER',
    content: request.question,
    status: 'COMPLETED',
    reviewSpineIndex: null,
    maxChunkIndex: null,
    createdAt: new Date().toISOString(),
    citations: [],
  }
}

function assistantMessage(
  request: ReadingAgentRequest,
  answer: string,
  citations: ChatCitation[],
): ChatMessageDetail {
  return {
    id: -Date.now() - 1,
    requestId: request.requestId,
    role: 'ASSISTANT',
    content: answer,
    status: 'COMPLETED',
    reviewSpineIndex: null,
    maxChunkIndex: null,
    createdAt: new Date().toISOString(),
    citations,
  }
}

async function runStream(request: ReadingAgentRequest, retrying = false): Promise<void> {
  if (active.value) return
  const controller = new AbortController()
  active.value = controller
  if (!retrying) {
    requestMode.value = selectedScope.value
    requestWeb.value = !!request.scope.allowExternalKnowledge
    partial.value = ''
  }
  followAnswer.value = true
  waitingForRetry.value = retrying && !!partial.value
  // Retain the interrupted fragment until replacement text actually arrives.
  let received = ''
  let timer: number | undefined
  function publish() {
    timer = undefined
    if (received && active.value === controller) {
      waitingForRetry.value = false
      partial.value = received
    }
  }
  pendingQuestion.value = request.question
  attemptEnded.value = false
  streamNote.value = `正在「${SCOPE_LEVEL_LABELS[request.scope.level]}」范围内检索…`
  streamSteps.value = []
  streamEvidenceCount.value = 0
  streamError.value = ''
  try {
    const done = await streamReadingAgent(request, controller.signal, {
      onMeta: (meta) => {
        if (lastRequest) lastRequest.sessionId = meta.sessionId
      },
      onStep: (step) => {
        if (controller.signal.aborted) return
        streamSteps.value = [...streamSteps.value, step]
        streamNote.value = step.summary || step.label
      },
      onContext: (context) => {
        if (controller.signal.aborted) return
        const effectiveEvidence = context.hydratedEvidence ?? context.evidence
        streamEvidenceCount.value = effectiveEvidence
        streamNote.value = effectiveEvidence > 0
          ? `已整理 ${effectiveEvidence} 条依据，正在生成回答…`
          : '正在生成回答…'
      },
      onText: (text) => {
        if (controller.signal.aborted || !text) return
        const first = !received
        received += text
        if (first) {
          streamNote.value = '正在生成回答…'
          publish()
        } else if (timer === undefined) timer = window.setTimeout(publish, 50)
      },
    })
    window.clearTimeout(timer)
    if (controller.signal.aborted) throw new DOMException('Stopped', 'AbortError')
    if (props.brief) briefAnswer.value = done
    const resolvedCitations = done.citations ?? []
    const resolvedActions = done.actions ?? []
    const answerText = done.content ?? ''
    if (streamSteps.value.length > 0) {
      messageTraces.value = {
        ...messageTraces.value,
        [request.requestId]: {
          steps: [...streamSteps.value],
          evidenceCount: streamEvidenceCount.value,
        },
      }
    }
    if (resolvedCitations.length > 0) {
      messageCitationsMeta.value = {
        ...messageCitationsMeta.value,
        [request.requestId]: toDisplayCitations(resolvedCitations),
      }
    }
    if (resolvedActions.length > 0) {
      messageActions.value = {
        ...messageActions.value,
        [request.requestId]: resolvedActions,
      }
    }
    const current = queryClient.getQueryData<ChatConversation>([
      'chat-conversation',
      props.bookId,
      done.sessionId,
    ])
    const conversationValue: ChatConversation = current ?? {
      id: done.sessionId,
      bookId: props.bookId,
      createdAt: new Date().toISOString(),
      updatedAt: new Date().toISOString(),
      messages: [],
    }
    queryClient.setQueryData<ChatConversation>(
      ['chat-conversation', props.bookId, done.sessionId],
      {
        ...conversationValue,
        updatedAt: new Date().toISOString(),
        messages: [
          ...conversationValue.messages.filter(message => message.requestId !== request.requestId),
          userMessage(request),
          { ...assistantMessage(request, answerText, toChatCitations(resolvedCitations)), usage: done.usage },
        ],
      },
    )
    selectedSessionId.value = done.sessionId
    initializedSelection = true
    pendingQuestion.value = ''
    partial.value = ''
    streamNote.value = ''
    streamSteps.value = []
    lastRequest = null
    await queryClient.invalidateQueries({ queryKey: ['chat-sessions', props.bookId] })
  } catch (cause) {
    window.clearTimeout(timer)
    publish()
    streamNote.value = ''
    attemptEnded.value = cause instanceof ApiError && [410, 422].includes(cause.code)
    streamError.value = controller.signal.aborted ? '已停止生成' : streamMessage(cause)
  } finally {
    waitingForRetry.value = false
    if (active.value === controller) active.value = undefined
  }
}

function submit(): void {
  const text = question.value.trim()
  if (!text || streaming.value || !ready.value || hasUnresolvedRequest.value) return
  if (!activeSelection.value && linkable.value
      && /跨书联想|(?:其他书|其它书|别的书|另一本|别本|以前读|读过的书|书架上).*(?:类似|相似|呼应|相同|关联|像他|像她|这样的)|(?:类似|相似|呼应).*(?:其他书|别的书|另一本|书架)/.test(text)) {
    question.value = ''
    beginLink(text)
    return
  }
  lastRequest = buildRequest(text)
  question.value = ''
  activeSelection.value = null
  void runStream(lastRequest)
}

function triggerQuickPrompt(chip: QuickPromptChip): void {
  if (!ready.value || streaming.value || hasUnresolvedRequest.value) return
  // The prompt text follows the selected scope; never silently change the reader's range.
  const targetScope = selectedScope.value
  activeSelection.value = null
  lastRequest = buildRequest(chip.question, chip.intentHint, null, targetScope)
  void runStream(lastRequest)
}

function retry(): void {
  if (!lastRequest || streaming.value || retryScopeChanged.value) return
  // An interrupted connection may hide a committed answer. Only start a new attempt
  // after the server confirms the previous request is terminal and the reader agrees.
  if (attemptEnded.value) lastRequest = { ...lastRequest, requestId: crypto.randomUUID() }
  void runStream(lastRequest, true)
}

async function editInterruptedQuestion() {
  if (streaming.value || question.value.trim()) return
  question.value = pendingQuestion.value
  discardPending()
  await nextTick()
  composer.value?.focus()
}

function discardPending(): void {
  pendingQuestion.value = ''
  partial.value = ''
  streamNote.value = ''
  streamSteps.value = []
  streamError.value = ''
  lastRequest = null
}

function stop(): void {
  active.value?.abort()
}

function handleComposerKeydown(event: KeyboardEvent): void {
  if (event.key !== 'Enter' || event.shiftKey || event.isComposing) return
  event.preventDefault()
  submit()
}

function actionLabel(type: string): string {
  if (type === 'PLAN_PROPOSAL') return '阅读计划调整建议'
  if (type === 'SAVE_ANNOTATION') return '建议保存为批注'
  if (type === 'DRAFT_REFLECTION') return '读书札记草稿'
  if (type === 'GRAPH_LINK') return '建议建立跨书关联'
  return '伴读行动建议'
}

async function decidePlanProposal(action: AgentActionProposal, accept: boolean): Promise<void> {
  if (action.proposalId == null) return
  proposalState.value[action.proposalId] = 'confirming'
  try {
    if (accept) await confirmPlanProposal(action.proposalId)
    else await rejectPlanProposal(action.proposalId)
    proposalState.value[action.proposalId] = accept ? 'confirmed' : 'rejected'
    await queryClient.invalidateQueries({ queryKey: ['active-reading-plan'] })
  } catch {
    proposalState.value[action.proposalId] = 'error'
  }
}

function isConfirmableAction(action: AgentActionProposal): boolean {
  return (
    action.type === 'SAVE_ANNOTATION'
    || action.type === 'DRAFT_REFLECTION'
    || action.type === 'GRAPH_LINK'
  ) && Boolean(action.payload && Object.keys(action.payload).length > 0)
}

function actionCardKey(requestId: string, action: AgentActionProposal, idx: number): string {
  return `${requestId}-${action.type}-${action.proposalId ?? idx}`
}

const editingCard = ref<string>()
function draftFor(requestId: string, action: AgentActionProposal, index: number) {
  return {
    key: 'card.' + requestId + '.' + index,
    initial: String(action.payload?.content ?? ''),
    submit: async (content: string) => (await confirmEdited(requestId, index, action.payload!, content)).resourceId,
  }
}

function cardSaved(key: string) {
  editingCard.value = undefined
  actionCardState.value[key] = { status: 'confirmed', message: '读后札记已保存' }
  for (const name of ['reflections', 'materials', 'home']) void queryClient.invalidateQueries({ queryKey: [name] })
}

async function confirmActionCard(requestId: string, action: AgentActionProposal, index: number): Promise<void> {
  if (!requestId || !action.payload || action.receipt) return
  const key = actionCardKey(requestId, action, index)
  if (actionCardState.value[key] && actionCardState.value[key]?.status !== 'error') return
  actionCardState.value[key] = { status: 'confirming' }
  try {
    const result = await confirmAgentProposal(action.type, action.payload, requestId, index)
    actionCardState.value[key] = { status: 'confirmed', message: result.message || '已保存' }
    if (action.type === 'SAVE_ANNOTATION') {
      await queryClient.invalidateQueries({ queryKey: ['book-notes', props.bookId] })
    } else if (action.type === 'DRAFT_REFLECTION') {
      cardSaved(key)
    } else if (action.type === 'GRAPH_LINK') {
      await queryClient.invalidateQueries({ queryKey: ['knowledge-graph'] })
    }
  } catch (error) {
    actionCardState.value[key] = {
      status: 'error',
      message: error instanceof ApiError ? error.userMessage : '保存失败，请稍后重试',
    }
  }
}

function rejectActionCard(key: string): void {
  actionCardState.value[key] = { status: 'rejected' }
}

onBeforeUnmount(() => active.value?.abort())
</script>

<template>
  <QuickReadingAnswer
    v-if="brief"
    :brief="brief"
    :book-id="bookId"
    :answer="briefAnswer"
    :partial="partial"
    :error="streamError"
    :ended="attemptEnded"
    @close="emit('close')"
    @preview="emit('preview', $event)"
    @link="beginLink()"
    @expand="emit('expand')"
    @retry="retry"
  />
  <LinkedReadingPanel v-else-if="linkOrigin" :origin="linkOrigin" @back="linkOrigin = null" />
  <div v-else class="flex min-h-0 flex-1 flex-col">
    <div class="flex shrink-0 items-center gap-2 border-b border-[#E5E2DC] px-5 py-3">
      <label class="min-w-0 flex-1">
        <span class="sr-only">选择对话</span>
        <select
          v-model="selectedSessionId"
          class="focus-ring h-9 w-full min-w-0 border border-[#E5E2DC] bg-transparent px-2 text-xs text-[#5F5C56] disabled:opacity-50"
          :disabled="streaming"
          @change="selectSession"
        >
          <option :value="null">新对话</option>
          <option v-for="session in sessions.data.value ?? []" :key="session.id" :value="session.id">
            {{ sessionLabel(session.preview, session.updatedAt) }}
          </option>
        </select>
      </label>
      <button
        v-if="selectedSessionId !== null"
        type="button"
        class="focus-ring grid size-9 shrink-0 place-items-center border border-[#E5E2DC] text-[#7A7770] hover:text-[#8B4940] disabled:opacity-50"
        aria-label="删除当前对话"
        :disabled="streaming"
        @click="requestDeleteSession"
      >
        <Trash2 :size="15" aria-hidden="true" />
      </button>
      <button
        type="button"
        class="focus-ring grid size-9 shrink-0 place-items-center border border-[#E5E2DC] text-[#7A7770] hover:text-[#1A1918] disabled:opacity-50"
        aria-label="开始新对话"
        :disabled="streaming"
        @click="startNewConversation"
      >
        <MessageSquarePlus :size="16" aria-hidden="true" />
      </button>
    </div>

    <div ref="scrollArea" data-chat-scroll class="min-h-0 flex-1 overflow-y-auto px-5 py-5" @scroll="trackScroll">
      <div v-if="sessions.isPending.value || (selectedSessionId !== null && conversation.isPending.value)" class="grid min-h-48 place-items-center" role="status">
        <LoaderCircle class="animate-spin text-[#7A7770]" :size="20" aria-hidden="true" />
      </div>
      <div v-else-if="sessions.isError.value" class="py-10 text-center" role="alert">
        <p class="text-sm text-[#7A7770]">{{ sessionsError }}</p>
        <button type="button" class="focus-ring mt-4 text-xs underline underline-offset-4" @click="sessions.refetch()">重新加载</button>
      </div>
      <div v-else-if="conversation.isError.value" class="py-10 text-center" role="alert">
        <p class="text-sm text-[#7A7770]">{{ conversationError }}</p>
        <button type="button" class="focus-ring mt-4 text-xs underline underline-offset-4" @click="conversation.refetch()">重新加载</button>
      </div>

      <div v-else-if="!messages.length && !pendingQuestion" class="grid min-h-64 place-items-center text-center">
        <div class="w-full max-w-sm">
          <BookOpen class="mx-auto text-[#9A968F]" :size="28" :stroke-width="1.2" aria-hidden="true" />
          <p class="mt-4 font-serif text-xl">和这本书聊点什么</p>
          <p class="mt-1.5 text-xs text-[#8C8881]">{{ scopeEmptyHint }}</p>
          <div v-if="ready" class="mt-5 grid grid-cols-2 gap-2" data-testid="book-quick-prompts">
            <button
              v-for="chip in quickPrompts"
              :key="chip.id"
              type="button"
              class="focus-ring rounded border border-[#E5E2DC] bg-[#FCFBF9] px-3 py-2 text-left text-xs text-[#3F3D39] transition-colors hover:border-[#B8894A] hover:bg-[#FBF6EC]"
              @click="triggerQuickPrompt(chip)"
            >
              {{ chip.label }}
            </button>
          </div>
          <div
            v-else
            class="mt-5 inline-flex flex-col items-center gap-2 rounded-lg border border-[#E5E2DC] bg-[#F7F5F0] px-4 py-3 text-xs text-[#6F6C65]"
            data-testid="book-parse-pending-card"
          >
            <span class="inline-flex items-center gap-1.5">
              <LoaderCircle v-if="parseStatus !== 'FAILED'" :size="13" class="animate-spin text-[#B8894A]" aria-hidden="true" />
              {{ parseStatus === 'FAILED' ? '书籍解析失败，重新解析后即可开始提问' : '正在解析书籍章节，完成后即可提问…' }}
            </span>
            <button
              v-if="parseStatus === 'FAILED' || parseStatus === 'PENDING'"
              type="button"
              class="focus-ring inline-flex items-center gap-1 rounded border border-[#D8D4CC] bg-[#FCFBF9] px-3 py-1 text-[11px] text-[#1A1918] transition-colors hover:border-[#B8894A] disabled:opacity-50"
              :disabled="parseRetrying"
              data-testid="book-retry-parse-btn"
              @click="emit('retryParse')"
            >
              <RefreshCw :size="11" :class="parseRetrying ? 'animate-spin' : ''" aria-hidden="true" />
              {{ parseRetrying ? '正在提交解析…' : '重新解析' }}
            </button>
          </div>
        </div>
      </div>

      <div v-else class="space-y-6">
        <article
          v-for="message in messages"
          :key="message.id"
          class="min-w-0"
          :class="message.role === 'USER' ? 'ml-8 border-r-2 border-[#D8D4CC] pr-3 text-right' : 'mr-4'"
        >
          <p class="text-[10px] tracking-[0.08em] text-[#9A968F]">{{ message.role === 'USER' ? '你' : '伴读' }}</p>
          <div v-if="message.role === 'ASSISTANT' && traceStepsFor(message).length" data-testid="book-agent-steps">
            <AgentTraceBar
              :steps="traceStepsFor(message)"
              :evidence-count="traceEvidenceFor(message)"
              test-id="book-agent-trace"
            />
          </div>
          <MarkdownContent
            v-if="message.role === 'ASSISTANT' && message.content"
            :content="message.content"
            :resolve-citation="label => sourceByLabel(message, label) ? { ariaLabel: '查看依据 ' + label } : undefined"
            @citation-click="previewLabel(message, $event)"
            size="compact"
            class="mt-2"
          />
          <p v-else class="mt-2 whitespace-pre-wrap text-sm leading-7 [overflow-wrap:anywhere]">
            {{ message.content }}
          </p>
          <div
            v-if="message.role === 'ASSISTANT' && message.content"
            class="mt-2 flex flex-wrap items-center justify-between gap-x-3 gap-y-1 text-[10px] text-[#9A968F]"
          >
            <p :data-testid="message.citations.length ? 'answer-basis-cited' : 'answer-basis-general'">
              依据：{{ citationBasisLabel(message.citations, hasExternalSearchStep(traceStepsFor(message))) }}
            </p>
            <TurnUsageMeta v-if="message.usage" :usage="message.usage" />
          </div>
          <div v-if="citationsForMessage(message).length" class="mt-3 space-y-2 text-left">
            <button
              v-for="citation in citationsForMessage(message)"
              :key="citation.label"
              type="button"
              class="focus-ring block w-full border-l-2 border-[#C9C3B9] pl-3 text-left hover:border-[#777168]"
              :disabled="!canPreview(citation)"
              @click="emit('preview', citation)"
            >
              <span class="flex items-center gap-1 text-xs text-[#625F58]">
                [{{ citation.label }}] {{ citation.chapterTitle }}
                <ArrowUpRight v-if="canPreview(citation)" :size="12" aria-hidden="true" />
                <span v-else-if="citation.bookId !== bookId">其他书籍</span>
                <span v-else-if="!streaming">当前范围无法定位</span>
              </span>
              <span class="mt-1 block line-clamp-3 text-xs leading-5 text-[#6F6A62]">{{ citation.excerpt }}</span>
            </button>
          </div>

          <AnswerDraft v-if="message.role === 'ASSISTANT' && message.status === 'COMPLETED' && message.content
            && !messageActions[message.requestId]?.some(a => a.type === 'DRAFT_REFLECTION')"
            :key="message.requestId" :request-id="message.requestId" :book-id="bookId"
            :content="message.content" :sources="citationsForMessage(message)" />
          <button v-if="message.role === 'ASSISTANT' && message.requestId === linkable?.requestId && !streaming && !hasUnresolvedRequest"
            class="focus-ring mt-3 inline-flex items-center gap-1.5 text-xs text-[#365f50] hover:underline" type="button"
            @click="beginLink()">
            <Library :size="14" />跨书联想
          </button>
          <div
            v-for="(action, idx) in (message.role === 'ASSISTANT' ? (messageActions[message.requestId] ?? []) : [])"
            :key="`${message.requestId}-${action.type}-${action.proposalId ?? idx}`"
            class="mt-3 rounded border border-[#E8D9BF] bg-[#FBF6EC] p-3 text-left"
            data-testid="book-agent-proposal"
          >
            <p class="flex items-center gap-1.5 text-[11px] font-medium text-[#7A5A2E]">
              <CalendarClock v-if="action.type === 'PLAN_PROPOSAL'" :size="13" aria-hidden="true" />
              <Sparkles v-else :size="13" aria-hidden="true" />
              {{ actionLabel(action.type) }}
            </p>
            <p v-if="action.summary" class="mt-1.5 text-xs leading-5 text-[#3F3D39]">{{ action.summary }}</p>
            <template v-if="action.type === 'PLAN_PROPOSAL' && action.proposalId != null">
              <p v-if="proposalState[action.proposalId] === 'confirmed'" class="mt-2 text-xs text-[#5F7F6A]">已采用，新计划已生效。</p>
              <p v-else-if="proposalState[action.proposalId] === 'rejected'" class="mt-2 text-xs text-[#7A7770]">已保留原计划。</p>
              <template v-else>
                <p v-if="proposalState[action.proposalId] === 'error'" role="alert" class="mt-1.5 text-xs text-[#8B4940]">操作失败，请到阅读进程查看。</p>
                <div class="mt-2.5 flex items-center gap-2">
                  <button
                    type="button"
                    class="focus-ring h-7 rounded bg-[#1A1918] px-3 text-xs text-white disabled:opacity-60"
                    :disabled="proposalState[action.proposalId] === 'confirming'"
                    @click="decidePlanProposal(action, true)"
                  >
                    采用调整
                  </button>
                  <button
                    type="button"
                    class="focus-ring h-7 rounded border border-[#D8D4CC] px-3 text-xs text-[#5F5C56]"
                    :disabled="proposalState[action.proposalId] === 'confirming'"
                    @click="decidePlanProposal(action, false)"
                  >
                    保留原计划
                  </button>
                </div>
              </template>
            </template>
            <p v-else-if="action.receipt" role="status" class="mt-2 text-xs text-[#5F7F6A]"
              data-testid="book-agent-proposal-confirmed">{{ action.receipt.message }}</p>
            <template v-else-if="message.status === 'COMPLETED' && message.requestId && isConfirmableAction(action)">
              <p
                v-if="actionCardState[actionCardKey(message.requestId, action, idx)]?.status === 'confirmed'"
                class="mt-2 text-xs text-[#5F7F6A]"
                data-testid="book-agent-proposal-confirmed"
              >
                {{ actionCardState[actionCardKey(message.requestId, action, idx)]?.message ?? '已保存' }}
              </p>
              <p
                v-else-if="actionCardState[actionCardKey(message.requestId, action, idx)]?.status === 'rejected'"
                class="mt-2 text-xs text-[#7A7770]"
              >
                已忽略此建议。
              </p>
              <template v-else>
                <p
                  v-if="actionCardState[actionCardKey(message.requestId, action, idx)]?.status === 'error'"
                  role="alert"
                  class="mt-1.5 text-xs text-[#8B4940]"
                >
                  {{ actionCardState[actionCardKey(message.requestId, action, idx)]?.message ?? '保存失败，请稍后重试' }}
                </p>
                <div class="mt-2.5 flex items-center gap-2">
                  <template v-if="action.type === 'DRAFT_REFLECTION' && action.payload">
                    <button class="focus-ring text-xs underline" type="button"
                      :disabled="actionCardState[actionCardKey(message.requestId, action, idx)]?.status === 'confirming'"
                      @click="editingCard = actionCardKey(message.requestId, action, idx)">编辑草稿</button>
                    <ReflectionEditor v-if="editingCard === actionCardKey(message.requestId, action, idx)"
                      book-title="本书" :book-id="bookId" :draft="draftFor(message.requestId, action, idx)"
                      :spine-index="typeof action.payload.spineIndex === 'number' ? action.payload.spineIndex : null"
                      @close="editingCard = undefined" @confirmed="cardSaved(actionCardKey(message.requestId, action, idx))">
                      <template #sources>
                        <p v-for="s in citationsForMessage(message)" :key="s.label">[{{ s.label }}] {{ s.chapterTitle }} · {{ s.excerpt }}</p>
                      </template>
                    </ReflectionEditor>
                  </template>
                  <button
                    type="button"
                    class="focus-ring h-7 rounded bg-[#1A1918] px-3 text-xs text-white disabled:opacity-60"
                    :disabled="actionCardState[actionCardKey(message.requestId, action, idx)]?.status === 'confirming'"
                    data-testid="book-agent-proposal-confirm"
                    @click="confirmActionCard(message.requestId, action, idx)"
                  >
                    {{ actionCardState[actionCardKey(message.requestId, action, idx)]?.status === 'confirming' ? '保存中…' : '确认保存' }}
                  </button>
                  <button
                    type="button"
                    class="focus-ring h-7 rounded border border-[#D8D4CC] px-3 text-xs text-[#5F5C56]"
                    :disabled="actionCardState[actionCardKey(message.requestId, action, idx)]?.status === 'confirming'"
                    @click="rejectActionCard(actionCardKey(message.requestId, action, idx))"
                  >
                    忽略
                  </button>
                </div>
              </template>
            </template>
          </div>
        </article>

        <article v-if="pendingQuestion" class="ml-8 border-r-2 border-[#D8D4CC] pr-3 text-right">
          <p class="text-[10px] tracking-[0.08em] text-[#9A968F]">你</p>
          <p class="mt-2 whitespace-pre-wrap text-sm leading-7 [overflow-wrap:anywhere]">{{ pendingQuestion }}</p>
        </article>
        <article v-if="streaming || partial" class="mr-4">
          <p class="text-[10px] tracking-[0.08em] text-[#9A968F]">伴读</p>
          <AgentTraceBar
            :steps="streamSteps"
            :streaming="streaming"
            :live-note="streamNote"
            :evidence-count="streamEvidenceCount"
            test-id="book-agent-status"
          />
          <p v-if="waitingForRetry" class="mt-2 text-xs text-[#716855]">上次收到的片段</p>
          <p v-if="partial" data-testid="book-partial" class="mt-2 whitespace-pre-wrap break-words text-sm leading-7">{{ partial }}</p>
        </article>

        <div v-if="streamError" class="border-l-2 border-[#8B4940] pl-3 text-xs text-[#8B4940]" role="alert">
          <p>{{ streamError }}</p>
          <p v-if="retryScopeChanged" class="mt-2 leading-5">原提问范围：{{ SCOPE_LEVEL_LABELS[requestMode] }} · {{ requestWeb ? '允许联网' : '不联网' }}。请恢复原范围后重试。</p>
          <div class="mt-2 flex flex-wrap items-center gap-4">
            <button v-if="lastRequest && !streaming && !retryScopeChanged" type="button" class="focus-ring underline underline-offset-4" @click="retry">
              {{ attemptEnded ? '重新生成' : '重试' }}
            </button>
            <button v-if="!question.trim()" type="button" class="focus-ring underline underline-offset-4" @click="editInterruptedQuestion">修改问题</button>
            <button type="button" class="focus-ring underline underline-offset-4" @click="discardPending">放弃本次</button>
          </div>
        </div>
      </div>
    </div>

    <form class="relative shrink-0 border-t border-[#E5E2DC] p-4" @submit.prevent="submit">
      <button v-if="!followAnswer" type="button" class="focus-ring absolute bottom-full left-1/2 mb-2 inline-flex -translate-x-1/2 items-center gap-1 rounded border border-[#D4DAD4] bg-white px-3 py-2 text-xs text-[#365F50] shadow-sm" @click="latest">
        <ArrowDown :size="14" />回到最新
      </button>
      <p v-if="ready" class="mb-2 text-[11px] text-[#8C8881]">
        想了解作者、时代背景或书籍资料？可以直接问；我会区分书内原文、个人笔记与外部资料。
      </p>
      <div v-if="!ready" class="mb-3 flex items-center justify-between gap-2 text-xs text-[#7A7770]" role="status">
        <span>
          {{ parseStatus === 'FAILED' ? '书籍解析失败，暂时无法提问。' : '书籍解析完成后即可提问。' }}
        </span>
        <button
          v-if="parseStatus === 'FAILED' || parseStatus === 'PENDING'"
          type="button"
          class="focus-ring inline-flex shrink-0 items-center gap-1 text-[11px] text-[#7A5A2E] underline underline-offset-4 hover:text-[#1A1918] disabled:opacity-50"
          :disabled="parseRetrying"
          @click="emit('retryParse')"
        >
          <RefreshCw :size="11" :class="parseRetrying ? 'animate-spin' : ''" aria-hidden="true" />
          {{ parseRetrying ? '提交中…' : '重新解析' }}
        </button>
      </div>

      <div
        v-if="activeSelection"
        class="mb-2.5 flex items-start justify-between gap-2 rounded border border-[#E8D9BF] bg-[#FBF6EC] px-2.5 py-2 text-xs"
        data-testid="book-selection-banner"
      >
        <div class="min-w-0">
          <p class="text-[10px] font-medium text-[#7A5A2E]">
            {{ effectiveSpoilerGuard ? '针对选中片段提问（防剧透）' : '针对选中片段提问（整本书范围）' }}
          </p>
          <p class="mt-0.5 line-clamp-2 text-xs text-[#3F3D39]">「{{ activeSelection.quoteText }}」</p>
        </div>
        <button
          type="button"
          class="focus-ring grid size-6 shrink-0 place-items-center rounded text-[#7A5A2E] hover:bg-[#F3EBDD]"
          aria-label="取消选中片段"
          @click="clearActiveSelection"
        >
          <X :size="12" aria-hidden="true" />
        </button>
      </div>

      <div class="mb-2 flex flex-wrap items-center justify-between gap-1.5">
        <div class="flex flex-wrap items-center gap-1" role="radiogroup" aria-label="检索范围" data-testid="book-scope-switcher">
          <button
            v-for="option in BOOK_SCOPE_OPTIONS"
            :key="option.value"
            type="button"
            role="radio"
            :aria-checked="selectedScope === option.value"
            :title="option.hint"
            class="focus-ring rounded-full border px-2.5 py-0.5 text-[11px] transition-colors disabled:opacity-50"
            :class="selectedScope === option.value
              ? 'border-[#B8894A] bg-[#F3EBDD] text-[#7A5A2E]'
              : 'border-[#E5E2DC] bg-transparent text-[#6F6C65] hover:border-[#C9C4BA]'"
            @click="selectedScope = option.value"
          >
            {{ option.label }}
          </button>
        </div>
        <div class="flex items-center gap-2">
          <button
            v-if="enabledMcpServers.length > 0"
            type="button"
            role="switch"
            :aria-checked="allowExternalKnowledge"
            :title="externalKnowledgeHint"
            :disabled="streaming"
            class="focus-ring inline-flex items-center gap-1 rounded-full border px-2 py-0.5 text-[10px] transition-colors disabled:opacity-50"
            :class="allowExternalKnowledge
              ? 'border-[#4F6D8B] bg-[#EEF3F7] text-[#35526E]'
              : 'border-[#E5E2DC] bg-transparent text-[#6F6C65] hover:border-[#C9C4BA]'"
            data-testid="external-knowledge-toggle"
            @click="toggleExternalKnowledge"
          >
            <Globe :size="10" aria-hidden="true" />
            联网查背景
          </button>
          <span
            v-if="effectiveSpoilerGuard"
            class="inline-flex items-center gap-1 text-[10px] text-[#5F7F6A]"
            data-testid="spoiler-guard-badge"
          >
            <ShieldCheck :size="11" aria-hidden="true" />
            防剧透
          </span>
        </div>
        <p v-if="streaming" class="w-full text-[10px] text-[#9A968F]">范围切换将在下一轮生效</p>
      </div>

      <div v-if="ready && messages.length > 0 && !streaming" class="mb-2 flex flex-wrap gap-1.5">
        <button
          v-for="chip in quickPrompts"
          :key="chip.id"
          type="button"
          class="focus-ring rounded border border-[#EFECE6] bg-[#F7F5F0] px-2 py-0.5 text-[11px] text-[#5F5C56] hover:border-[#B8894A] hover:text-[#1A1918]"
          @click="triggerQuickPrompt(chip)"
        >
          {{ chip.label }}
        </button>
      </div>

      <label class="block">
        <span class="sr-only">向书籍提问</span>
        <textarea
          ref="composer"
          v-model="question"
          rows="3"
          maxlength="2000"
          class="focus-ring block w-full resize-none border border-[#E5E2DC] bg-transparent p-3 text-sm leading-6 placeholder:text-[#8C8881] disabled:opacity-50"
          placeholder="向这本书提问"
          :disabled="!ready || streaming || hasUnresolvedRequest"
          @keydown="handleComposerKeydown"
        />
      </label>
      <div class="mt-3 flex items-center justify-between gap-3">
        <span class="text-[10px] tabular-nums text-[#9A968F]">{{ question.length }}/2000</span>
        <button v-if="streaming" type="button" class="focus-ring inline-flex h-9 items-center gap-2 rounded border border-[#D8D4CC] px-4 text-xs" @click="stop">
          <Square :size="13" aria-hidden="true" />
          停止生成
        </button>
        <button v-else type="submit" class="focus-ring inline-flex h-9 items-center gap-2 rounded bg-[#1A1918] px-4 text-xs text-white disabled:opacity-40" :disabled="!canSend">
          <Send :size="13" aria-hidden="true" />
          发送
        </button>
      </div>
    </form>

    <ConfirmModal
      contained
      :open="deletingSession"
      title="删除这条对话？"
      description="这条对话及其中的全部问答、引用都会被永久删除，无法恢复。"
      confirm-label="删除"
      :busy="deleteBusy"
      :error="deleteError"
      @cancel="deletingSession = false"
      @confirm="confirmDeleteSession"
    />
  </div>
</template>
