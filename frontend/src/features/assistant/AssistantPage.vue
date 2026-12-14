<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import {
  ArrowUp,
  CalendarClock,
  Check,
  Copy,
  Globe,
  MessageSquarePlus,
  PanelLeftClose,
  PanelLeftOpen,
  Pencil,
  Sparkles,
  Square,
  Trash2,
  X,
} from 'lucide-vue-next'
import { useQuery, useQueryClient } from '@tanstack/vue-query'
import { useRoute, useRouter } from 'vue-router'

import { ApiError } from '@/shared/api/api-error'
import AppShell from '@/shared/components/AppShell.vue'
import ConfirmModal from '@/shared/components/ConfirmModal.vue'
import PageHeader from '@/shared/components/PageHeader.vue'
import MarkdownContent from '@/shared/markdown/MarkdownContent.vue'
import type { ResolvedCitation } from '@/shared/markdown/MarkdownInlineNodes.vue'
import {
  confirmAgentProposal,
  getMcpStatus,
  streamReadingAgent,
  type AgentActionProposal,
  type GraphAnchor,
  type ReadingAgentTurnUsage,
} from '@/features/agent/agentApi'
import TurnUsageMeta from '@/features/agent/TurnUsageMeta.vue'
import AgentTraceBar from '@/features/agent/AgentTraceBar.vue'
import { listBooks } from '@/features/book/book-api'
import type { Book } from '@/features/book/types'
import { confirmPlanProposal, rejectPlanProposal } from '@/features/plan/planApi'

import {
  CITATION_TYPE_LABELS,
  citationBasisLabel,
  citationLocation,
  deleteAssistantSession,
  getAssistantConversation,
  hasExternalSearchStep,
  listAssistantSessions,
  renameAssistantSession,
  sessionDisplayTitle,
  type AssistantCitation,
  type AssistantSession,
  type AssistantStep,
  traceStepsToAgentSteps,
} from './assistantApi'

interface Turn {
  key: string
  role: 'USER' | 'ASSISTANT'
  content: string
  status: 'PENDING' | 'COMPLETED' | 'FAILED'
  citations: AssistantCitation[]
  actions: AgentActionProposal[]
  note?: string
  steps?: AssistantStep[]
  evidenceCount?: number
  usage?: ReadingAgentTurnUsage | null
  choices?: string[]
  requestId?: string
}

interface SessionGroup {
  label: string
  items: AssistantSession[]
}

const QUESTION_MAX = 2000
const TITLE_MAX = 100
const SIDEBAR_STORAGE_KEY = 'readin.assistant.sidebarCollapsed'
const SUGGESTIONS = [
  '我最近读的书里，有哪些反复出现的主题？',
  '帮我回顾一下这周读了什么',
  '我的划线里，哪些段落彼此呼应？',
  '最近有点忙，帮我把阅读计划放慢一点',
]

function readSidebarPreference(): boolean {
  try {
    return window.localStorage.getItem(SIDEBAR_STORAGE_KEY) === '1'
  } catch {
    return false
  }
}

function writeSidebarPreference(collapsed: boolean): void {
  try {
    window.localStorage.setItem(SIDEBAR_STORAGE_KEY, collapsed ? '1' : '0')
  } catch {
    // Ignore storage errors in restricted browsing contexts.
  }
}

const route = useRoute()
const router = useRouter()
const queryClient = useQueryClient()
const sessionId = computed<number | null>(() => {
  if (typeof route.query.session !== 'string') return null
  const parsed = Number(route.query.session)
  return Number.isInteger(parsed) && parsed > 0 ? parsed : null
})

const sessionsQuery = useQuery({ queryKey: ['assistant-sessions'], queryFn: listAssistantSessions, staleTime: 10_000 })
const sessions = computed(() => sessionsQuery.data.value ?? [])
const bookSearch = ref('')
const debouncedBookSearch = ref('')
let bookSearchTimer: ReturnType<typeof setTimeout> | undefined
watch(bookSearch, (value) => {
  clearTimeout(bookSearchTimer)
  bookSearchTimer = setTimeout(() => {
    debouncedBookSearch.value = value.trim()
  }, 250)
})
onBeforeUnmount(() => clearTimeout(bookSearchTimer))
const booksQuery = useQuery({
  queryKey: computed(() => ['assistant-books', debouncedBookSearch.value]),
  queryFn: () => listBooks({
    page: 1,
    size: 100,
    ...(debouncedBookSearch.value ? { keyword: debouncedBookSearch.value } : {}),
  }),
  staleTime: 60_000,
})
const books = computed<Book[]>(() => booksQuery.data.value?.records ?? [])
const selectedBookId = ref<string | null>(null)
const selectedBookMode = ref<'WHOLE_BOOK' | 'READ_SO_FAR'>('WHOLE_BOOK')
const selectedBookCache = ref<Book | null>(null)
const selectedBook = computed(() => books.value.find(book => String(book.id) === selectedBookId.value)
  ?? (selectedBookCache.value && String(selectedBookCache.value.id) === selectedBookId.value
    ? selectedBookCache.value
    : null))

function onBookSelect(event: Event): void {
  const value = (event.target as HTMLSelectElement).value
  selectedBookId.value = value || null
  selectedBookCache.value = value
    ? books.value.find(book => String(book.id) === value) ?? null
    : null
}
const activeSession = computed(() =>
  sessionId.value === null ? null : sessions.value.find((item) => item.id === sessionId.value) ?? null,
)
const activeTitle = computed(() => (activeSession.value ? sessionDisplayTitle(activeSession.value) : '新对话'))

const groupedSessions = computed<SessionGroup[]>(() => {
  if (sessions.value.length === 0) return []
  const now = new Date()
  const todayStart = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()
  const yesterdayStart = todayStart - 86_400_000
  const weekStart = todayStart - 6 * 86_400_000

  const buckets = new Map<string, AssistantSession[]>()
  let hasValidDates = false
  for (const session of sessions.value) {
    const timestamp = session.updatedAt ? Date.parse(session.updatedAt) : Number.NaN
    let label = ''
    if (Number.isFinite(timestamp)) {
      hasValidDates = true
      if (timestamp >= todayStart) label = '今天'
      else if (timestamp >= yesterdayStart) label = '昨天'
      else if (timestamp >= weekStart) label = '近 7 天'
      else label = '更早'
    } else {
      label = '最近'
    }
    const bucket = buckets.get(label)
    if (bucket) bucket.push(session)
    else buckets.set(label, [session])
  }
  if (!hasValidDates) {
    return [{ label: '', items: sessions.value }]
  }
  return Array.from(buckets.entries()).map(([label, items]) => ({ label, items }))
})

const sidebarCollapsed = ref(readSidebarPreference())
const turns = ref<Turn[]>([])
const question = ref('')
const pendingIntentHint = ref<string>()
const allowExternalKnowledge = ref(false)
const mcpPreferenceTouched = ref(false)
const activeGraphAnchor = ref<GraphAnchor | null>(null)
const streaming = ref(false)
const errorMessage = ref('')
const scroller = ref<HTMLElement | null>(null)
const stickToBottom = ref(true)
const copiedTurnKey = ref<string | null>(null)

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
watch(enabledMcpServers, (servers) => {
  if (servers.length > 0 && !mcpPreferenceTouched.value) {
    allowExternalKnowledge.value = true
  }
}, { immediate: true })
function toggleExternalKnowledge(): void {
  mcpPreferenceTouched.value = true
  allowExternalKnowledge.value = !allowExternalKnowledge.value
}
const externalKnowledgeHint = computed(() => {
  const names = enabledMcpServers.value.map((item) => item.label).join('、')
  return names ? `允许调用外部 MCP（${names}）查询书外背景知识` : '允许联网查询书外背景知识'
})

// Inline rename state (shared across sidebar and top bar)
const editingSessionId = ref<number | null>(null)
const editingScope = ref<'sidebar' | 'header' | 'mobile' | null>(null)
const editingTitle = ref('')
const renaming = ref(false)
const renameError = ref('')
const sidebarRenameInput = ref<HTMLInputElement[] | null>(null)
const desktopHeaderRenameInput = ref<HTMLInputElement | null>(null)
const mobileHeaderRenameInput = ref<HTMLInputElement | null>(null)

// Delete confirmation modal state
const deletingSession = ref<AssistantSession | null>(null)
const deleteBusy = ref(false)
const deleteError = ref('')

let controller: AbortController | null = null
let loadedSession: number | null = null
let loadSequence = 0
let titlePollTimers: number[] = []
let copyResetTimer: number | null = null

function toggleSidebar(): void {
  sidebarCollapsed.value = !sidebarCollapsed.value
  writeSidebarPreference(sidebarCollapsed.value)
}

function clearTitlePolls(): void {
  for (const timer of titlePollTimers) window.clearTimeout(timer)
  titlePollTimers = []
}

function scheduleTitleRefresh(targetSessionId: number): void {
  clearTitlePolls()
  const delays = [2500, 6000]
  for (const delay of delays) {
    const timer = window.setTimeout(async () => {
      try {
        const refreshed = await queryClient.fetchQuery({
          queryKey: ['assistant-sessions'],
          queryFn: listAssistantSessions,
          staleTime: 0,
        })
        const matched = refreshed.find((item) => item.id === targetSessionId)
        if (matched?.title) {
          clearTitlePolls()
        }
      } catch {
        // Ignore transient background refresh failures.
      }
    }, delay)
    titlePollTimers.push(timer)
  }
}

async function loadConversation(id: number | null): Promise<void> {
  if (id === loadedSession) return
  loadedSession = id
  const seq = ++loadSequence
  errorMessage.value = ''
  if (id === null) {
    turns.value = []
    return
  }
  try {
    const conversation = await queryClient.fetchQuery({
      queryKey: ['assistant-conversation', id],
      queryFn: () => getAssistantConversation(id),
    })
    if (seq !== loadSequence || loadedSession !== id) return
    turns.value = conversation.messages.map((message) => ({
      key: `${message.id}`,
      role: message.role,
      content: message.content ?? '',
      status: message.status,
      citations: message.citations,
      actions: message.actions,
      steps: traceStepsToAgentSteps(message.steps),
      requestId: message.requestId,
      usage: message.usage,
      choices: message.choices,
      note: message.status === 'FAILED' ? '这次没有回答成功' : undefined,
    }))
    stickToBottom.value = true
    await scrollToEnd(true)
  } catch {
    if (seq !== loadSequence) return
    errorMessage.value = '这段对话打不开了'
  }
}

watch(sessionId, (id) => {
  if (streaming.value && id !== loadedSession) {
    controller?.abort()
  }
  if (!streaming.value || id !== loadedSession) {
    clearTitlePolls()
    cancelRename()
    void loadConversation(id)
  }
}, { immediate: true })

function parsePositiveInt(value: unknown): number | null {
  if (typeof value !== 'string' || !value.trim()) return null
  const parsed = Number(value)
  return Number.isInteger(parsed) && parsed > 0 ? parsed : null
}

watch(
  () => [
    route.query.prompt,
    route.query.mode,
    route.query.concept,
    route.query.noteId,
    route.query.linkId,
    route.query.communityId,
  ] as const,
  ([promptParam, modeParam, conceptParam, noteIdParam, linkIdParam, communityIdParam]) => {
    if (typeof promptParam === 'string' && promptParam.trim() && !question.value.trim()) {
      question.value = promptParam.trim()
    }
    // Deep links can suggest an intent for the first question, not the whole session.
    pendingIntentHint.value = modeParam === 'IDEA_SYNTHESIS' || modeParam === 'SOCRATIC_DIALOGUE' || modeParam === 'FACT_QA'
      ? modeParam
      : undefined
    const concept = typeof conceptParam === 'string' && conceptParam.trim() ? conceptParam.trim() : null
    const noteId = parsePositiveInt(noteIdParam)
    const linkId = parsePositiveInt(linkIdParam)
    const communityId = parsePositiveInt(communityIdParam)
    activeGraphAnchor.value = concept || noteId || linkId || communityId
      ? { concept, noteId, linkId, communityId }
      : null
  },
  { immediate: true },
)

function handleScroll(): void {
  const el = scroller.value
  if (!el) return
  stickToBottom.value = el.scrollHeight - el.scrollTop - el.clientHeight < 80
}

async function scrollToEnd(force = false): Promise<void> {
  if (!force && !stickToBottom.value) return
  await nextTick()
  if (scroller.value) scroller.value.scrollTop = scroller.value.scrollHeight
}

function newConversation(): void {
  controller?.abort()
  clearTitlePolls()
  cancelRename()
  turns.value = []
  errorMessage.value = ''
  loadedSession = null
  stickToBottom.value = true
  void router.replace({ query: {} })
}

function pickSession(value: string): void {
  if (!value) newConversation()
  else void router.replace({ query: { session: value } })
}

async function startRename(session: AssistantSession, scope: 'sidebar' | 'header' | 'mobile'): Promise<void> {
  editingSessionId.value = session.id
  editingScope.value = scope
  editingTitle.value = sessionDisplayTitle(session)
  renameError.value = ''
  await nextTick()
  const input = scope === 'header'
    ? desktopHeaderRenameInput.value
    : scope === 'mobile'
      ? mobileHeaderRenameInput.value
      : sidebarRenameInput.value?.[0]
  input?.focus()
  input?.select()
}

function cancelRename(): void {
  editingSessionId.value = null
  editingScope.value = null
  editingTitle.value = ''
  renameError.value = ''
}

async function submitRename(): Promise<void> {
  const targetId = editingSessionId.value
  if (targetId === null || renaming.value) return
  const trimmed = editingTitle.value.trim()
  if (!trimmed) {
    renameError.value = '标题不能为空'
    return
  }
  const existing = sessions.value.find((item) => item.id === targetId)
  if (existing && trimmed === existing.title) {
    cancelRename()
    return
  }
  renaming.value = true
  renameError.value = ''
  try {
    const updated = await renameAssistantSession(targetId, trimmed)
    queryClient.setQueryData<AssistantSession[]>(['assistant-sessions'], (current) =>
      current ? current.map((item) => (item.id === targetId ? updated : item)) : [updated],
    )
    cancelRename()
  } catch (error) {
    renameError.value = error instanceof ApiError ? error.message : '重命名失败，请稍后再试'
  } finally {
    renaming.value = false
  }
}

function requestDelete(session: AssistantSession): void {
  cancelRename()
  deleteError.value = ''
  deletingSession.value = session
}

function cancelDelete(): void {
  if (deleteBusy.value) return
  deletingSession.value = null
  deleteError.value = ''
}

async function confirmDelete(): Promise<void> {
  const target = deletingSession.value
  if (!target || deleteBusy.value) return
  deleteBusy.value = true
  deleteError.value = ''
  try {
    await deleteAssistantSession(target.id)
    queryClient.removeQueries({ queryKey: ['assistant-conversation', target.id] })
    queryClient.setQueryData<AssistantSession[]>(['assistant-sessions'], (current) =>
      current ? current.filter((item) => item.id !== target.id) : [],
    )
    if (sessionId.value === target.id) {
      newConversation()
    }
    deletingSession.value = null
    await queryClient.invalidateQueries({ queryKey: ['assistant-sessions'] })
  } catch (error) {
    deleteError.value = error instanceof ApiError ? error.message : '删除失败，请稍后再试'
  } finally {
    deleteBusy.value = false
  }
}

async function copyAnswer(turn: Turn): Promise<void> {
  if (!turn.content) return
  try {
    await navigator.clipboard.writeText(turn.content)
    copiedTurnKey.value = turn.key
    if (copyResetTimer !== null) window.clearTimeout(copyResetTimer)
    copyResetTimer = window.setTimeout(() => {
      copiedTurnKey.value = null
      copyResetTimer = null
    }, 1800)
  } catch {
    // Ignore clipboard API unavailability in restricted contexts.
  }
}

function upsertSessionInCache(targetSessionId: number, preview: string): void {
  const now = new Date().toISOString()
  queryClient.setQueryData<AssistantSession[]>(['assistant-sessions'], (current) => {
    const list = current ?? []
    const existing = list.find((item) => item.id === targetSessionId)
    if (existing) {
      const updated: AssistantSession = {
        ...existing,
        questionCount: existing.questionCount + 1,
        updatedAt: now,
      }
      return [updated, ...list.filter((item) => item.id !== targetSessionId)]
    }
    const created: AssistantSession = {
      id: targetSessionId,
      title: null,
      preview,
      questionCount: 1,
      createdAt: now,
      updatedAt: now,
    }
    return [created, ...list]
  })
}

async function send(text = question.value, replyTo?: string): Promise<void> {
  const trimmed = text.trim()
  if (!trimmed || streaming.value) return
  const wasUntitled = activeSession.value === null || !activeSession.value.title
  let resolvedSessionId: number | null = sessionId.value
  question.value = ''
  errorMessage.value = ''
  streaming.value = true
  stickToBottom.value = true
  const intentHint = pendingIntentHint.value
  pendingIntentHint.value = undefined
  const graphAnchorSnapshot = activeGraphAnchor.value
  activeGraphAnchor.value = null

  const requestId = crypto.randomUUID()
  turns.value.push({ key: `q-${requestId}`, role: 'USER', content: trimmed, status: 'COMPLETED', citations: [], actions: [] })
  turns.value.push({
    key: `a-${requestId}`,
    role: 'ASSISTANT',
    content: '',
    status: 'PENDING',
    citations: [],
    actions: [],
    note: '正在翻阅你的书架…',
    steps: [],
  })
  // The reactive copy in the list, so streamed updates render.
  const turn = turns.value[turns.value.length - 1]!
  await scrollToEnd(true)
  controller = new AbortController()
  try {
    const done = await streamReadingAgent(
      {
        sessionId: sessionId.value ?? undefined,
        requestId,
        ...(replyTo ? { replyTo } : {}),
        question: trimmed,
        ...(intentHint ? { intentHint } : {}),
        scope: {
          level: selectedBook.value ? selectedBookMode.value : 'LIBRARY',
          ...(selectedBook.value ? { bookId: selectedBook.value.id } : {}),
          spoilerGuard: selectedBook.value ? selectedBookMode.value === 'READ_SO_FAR' : false,
          ...(allowExternalKnowledge.value ? { allowExternalKnowledge: true } : {}),
          ...(graphAnchorSnapshot && !selectedBook.value ? { graphAnchor: graphAnchorSnapshot } : {}),
        },
      },
      controller.signal,
      {
        onMeta: (meta) => {
          resolvedSessionId = meta.sessionId
          upsertSessionInCache(meta.sessionId, trimmed)
          if (meta.sessionId !== sessionId.value) {
            loadedSession = meta.sessionId
            void router.replace({ query: { session: String(meta.sessionId) } })
          }
        },
        onStep: (step) => {
          turn.steps = [...(turn.steps ?? []), step]
          turn.note = step.summary || step.label
          void scrollToEnd()
        },
        onContext: (context) => {
          const effectiveEvidence = context.hydratedEvidence ?? context.evidence
          turn.evidenceCount = effectiveEvidence
          turn.note = effectiveEvidence > 0
            ? `已整理 ${effectiveEvidence} 条依据，正在生成回答…`
            : '正在生成回答…'
        },
        onText: (piece) => {
          turn.content += piece
          void scrollToEnd()
        },
      },
    )
    turn.content = done.content
    turn.citations = done.citations
    turn.actions = done.actions
    turn.usage = done.usage ?? null
    turn.choices = done.choices
    turn.requestId = requestId
    turn.status = 'COMPLETED'
    turn.note = undefined
    if (wasUntitled) {
      scheduleTitleRefresh(done.sessionId)
    }
  } catch (error) {
    turn.status = 'FAILED'
    turn.note = undefined
    if (!controller.signal.aborted) {
      errorMessage.value = error instanceof ApiError ? friendly(error) : '伴读助手暂时无法回答，请稍后再试'
    }
  } finally {
    streaming.value = false
    controller = null
    if (resolvedSessionId !== null) {
      void queryClient.invalidateQueries({ queryKey: ['assistant-sessions'] })
    }
    await scrollToEnd()
  }
}

function friendly(error: ApiError): string {
  if (error.code === 429) return '提问太频繁了，请稍等片刻再试'
  if (error.code === 503) return '还没有配置语言模型，伴读助手暂时不能回答'
  if (error.code === 504) return '回答超时了，换个更具体的问题试试'
  if (error.code === 500 || error.code === 502) return '伴读助手暂时无法回答，请稍后再试'
  return error.message
}

function stop(): void {
  controller?.abort()
}

function onKeydown(event: KeyboardEvent): void {
  if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
    event.preventDefault()
    void send()
  }
}

const proposalState = ref<Record<number, 'confirming' | 'confirmed' | 'rejected' | 'error'>>({})
const actionCardState = ref<Record<string, { status: 'confirming' | 'confirmed' | 'rejected' | 'error'; message?: string }>>({})

async function decide(action: AgentActionProposal, accept: boolean): Promise<void> {
  if (action.proposalId == null) return
  proposalState.value[action.proposalId] = 'confirming'
  try {
    if (accept) await confirmPlanProposal(action.proposalId)
    else await rejectPlanProposal(action.proposalId)
    proposalState.value[action.proposalId] = accept ? 'confirmed' : 'rejected'
    await queryClient.invalidateQueries({ queryKey: ['active-reading-plan'] })
    await queryClient.invalidateQueries({ queryKey: ['home'] })
  } catch {
    proposalState.value[action.proposalId] = 'error'
  }
}

function actionTitle(type: string): string {
  if (type === 'PLAN_PROPOSAL') return '阅读计划调整建议'
  if (type === 'SAVE_ANNOTATION') return '建议保存为批注'
  if (type === 'DRAFT_REFLECTION') return '读书札记草稿'
  if (type === 'GRAPH_LINK') return '建议建立跨书关联'
  return '伴读行动建议'
}

function isConfirmableCard(action: AgentActionProposal): boolean {
  return (
    action.type === 'SAVE_ANNOTATION'
    || action.type === 'DRAFT_REFLECTION'
    || action.type === 'GRAPH_LINK'
  ) && Boolean(action.payload && Object.keys(action.payload).length > 0)
}

function cardKey(turnKey: string, action: AgentActionProposal, idx: number): string {
  return `${turnKey}-${action.type}-${action.proposalId ?? idx}`
}

async function confirmCard(turn: Turn, action: AgentActionProposal, index: number): Promise<void> {
  if (!action.payload) return
  const key = cardKey(turn.key, action, index)
  actionCardState.value[key] = { status: 'confirming' }
  try {
    const result = await confirmAgentProposal(action.type, action.payload, turn.requestId, index)
    actionCardState.value[key] = { status: 'confirmed', message: result.message || '已保存' }
    if (action.type === 'GRAPH_LINK') {
      await queryClient.invalidateQueries({ queryKey: ['knowledge-graph'] })
    }
  } catch (error) {
    actionCardState.value[key] = {
      status: 'error',
      message: error instanceof ApiError ? error.message : '保存失败，请稍后重试',
    }
  }
}

function rejectCard(key: string): void {
  actionCardState.value[key] = { status: 'rejected' }
}

function resolveTurnCitation(turn: Turn, label: string): ResolvedCitation | undefined {
  const citation = turn.citations.find((item) => item.label === label)
  if (!citation) return undefined
  return { ariaLabel: `依据 ${label}：${citation.bookTitle}` }
}

function focusCitation(turn: Turn, label: string): void {
  document.getElementById(`cite-${turn.key}-${label}`)?.scrollIntoView({ block: 'nearest', behavior: 'smooth' })
}

onBeforeUnmount(() => {
  controller?.abort()
  clearTitlePolls()
  if (copyResetTimer !== null) window.clearTimeout(copyResetTimer)
})
</script>

<template>
  <AppShell active="assistant">
    <PageHeader eyebrow="COMPANION" title="伴读助手" />
    <div class="mt-3 flex flex-wrap items-center gap-2 text-[11px]" data-testid="assistant-scope-switcher">
      <span class="text-[#8C8881]">范围</span>
      <button
        type="button"
        class="focus-ring rounded-full border px-2.5 py-0.5 transition-colors"
        :class="selectedBook ? 'border-[#E5E2DC] text-[#6F6C65] hover:border-[#C9C4BA]' : 'border-[#B8894A] bg-[#F3EBDD] text-[#7A5A2E]'"
        :aria-pressed="!selectedBook"
        @click="selectedBookId = null"
      >
        全库
      </button>
      <input
        v-model="bookSearch"
        type="search"
        aria-label="搜索书名"
        placeholder="搜索书名"
        class="focus-ring h-7 w-[96px] rounded border border-[#E5E2DC] bg-[#FCFBF9] px-2 text-[11px] text-[#5F5C56] placeholder:text-[#A8A39A]"
      />
      <select
        :value="selectedBookId ?? ''"
        aria-label="收窄到单本书"
        class="focus-ring h-7 max-w-[240px] rounded border border-[#E5E2DC] bg-[#FCFBF9] px-2 text-[11px] text-[#5F5C56]"
        @change="onBookSelect"
      >
        <option value="">选择一本书…</option>
        <option
          v-if="selectedBook && !books.some(book => String(book.id) === selectedBookId)"
          :value="selectedBookId ?? ''"
        >{{ selectedBook?.title }}</option>
        <option v-for="book in books" :key="book.id" :value="String(book.id)">{{ book.title }}</option>
      </select>
      <span v-if="selectedBook" class="text-[#8A6A2F]">仅《{{ selectedBook.title }}》</span>
      <template v-if="selectedBook">
        <button
          type="button"
          class="focus-ring rounded-full border px-2.5 py-0.5 transition-colors"
          :class="selectedBookMode === 'WHOLE_BOOK' ? 'border-[#B8894A] bg-[#F3EBDD] text-[#7A5A2E]' : 'border-[#E5E2DC] text-[#6F6C65] hover:border-[#C9C4BA]'"
          :aria-pressed="selectedBookMode === 'WHOLE_BOOK'"
          @click="selectedBookMode = 'WHOLE_BOOK'"
        >
          整本
        </button>
        <button
          type="button"
          class="focus-ring rounded-full border px-2.5 py-0.5 transition-colors"
          :class="selectedBookMode === 'READ_SO_FAR' ? 'border-[#5F7F6A] bg-[#EDF3EE] text-[#40604B]' : 'border-[#E5E2DC] text-[#6F6C65] hover:border-[#C9C4BA]'"
          :aria-pressed="selectedBookMode === 'READ_SO_FAR'"
          @click="selectedBookMode = 'READ_SO_FAR'"
        >
          已读防剧透
        </button>
      </template>
    </div>
    <p v-if="selectedBook && selectedBookMode === 'READ_SO_FAR'" class="mt-2 text-[11px] text-[#5F7F6A]">
      仅使用这本书已读进度内的原文与笔记。
    </p>
    <p v-if="!selectedBook" class="mt-2 text-[11px] text-[#8A6A2F]" data-testid="library-unread-warning">
      全库检索，可能包含你尚未读到的章节内容。
    </p>

    <div
      class="mt-6 grid gap-4 transition-[grid-template-columns] duration-200"
      :class="sidebarCollapsed ? 'lg:grid-cols-1' : 'lg:grid-cols-[204px_minmax(0,1fr)]'"
    >
      <aside
        v-if="!sidebarCollapsed"
        class="hidden lg:flex lg:h-[calc(100dvh-160px)] lg:flex-col"
        aria-label="历史对话"
        data-testid="assistant-sidebar"
      >
        <div class="flex shrink-0 items-center gap-1.5">
          <button
            type="button"
            class="focus-ring flex h-8 flex-1 items-center gap-1.5 rounded border border-[#E5E2DC] px-2.5 text-xs hover:border-[#1A1918]"
            @click="newConversation"
          >
            <MessageSquarePlus :size="14" aria-hidden="true" />新对话
          </button>
          <button
            type="button"
            class="focus-ring grid size-8 shrink-0 place-items-center rounded border border-[#E5E2DC] text-[#7A7770] hover:border-[#1A1918] hover:text-[#1A1918]"
            aria-label="收起历史对话"
            title="收起侧栏"
            data-testid="assistant-sidebar-collapse"
            @click="toggleSidebar"
          >
            <PanelLeftClose :size="14" aria-hidden="true" />
          </button>
        </div>

        <p v-if="renameError && editingScope === 'sidebar'" role="alert" class="mt-2 px-1 text-[11px] text-[#8B4940]">
          {{ renameError }}
        </p>

        <div class="thin-scrollbar mt-4 min-h-0 flex-1 overflow-y-auto pr-1">
          <p v-if="!sessions.length" class="px-2.5 py-6 text-center text-xs text-[#9A968F]">
            还没有历史对话
          </p>
          <div v-for="group in groupedSessions" :key="group.label || 'all'" class="mb-4 last:mb-0">
            <p
              v-if="group.label"
              class="mb-1.5 px-2.5 text-[10px] tracking-[0.12em] text-[#9A968F]"
            >
              {{ group.label }}
            </p>
            <ul class="space-y-0.5">
              <li
                v-for="session in group.items"
                :key="session.id"
                class="group relative flex items-center rounded transition-colors"
                :class="session.id === sessionId ? 'bg-[#F3F1EC] text-[#1A1918]' : 'text-[#5F5C56] hover:bg-[#F3F1EC]/70'"
                data-testid="assistant-session-item"
              >
                <form
                  v-if="editingSessionId === session.id && editingScope === 'sidebar'"
                  class="flex w-full items-center gap-1 px-1.5 py-1"
                  @submit.prevent="submitRename"
                >
                  <input
                    ref="sidebarRenameInput"
                    v-model="editingTitle"
                    type="text"
                    :maxlength="TITLE_MAX"
                    aria-label="对话标题"
                    class="focus-ring min-w-0 flex-1 rounded border border-[#B8894A] bg-[#FCFBF9] px-2 py-1 text-xs text-[#1A1918]"
                    :disabled="renaming"
                    @keydown.escape.prevent="cancelRename"
                  />
                  <button
                    type="submit"
                    class="focus-ring grid size-6 shrink-0 place-items-center rounded text-[#5F7F6A] hover:bg-[#E5E2DC]"
                    aria-label="保存标题"
                    :disabled="renaming"
                  >
                    <Check :size="13" aria-hidden="true" />
                  </button>
                  <button
                    type="button"
                    class="focus-ring grid size-6 shrink-0 place-items-center rounded text-[#7A7770] hover:bg-[#E5E2DC]"
                    aria-label="取消重命名"
                    :disabled="renaming"
                    @click="cancelRename"
                  >
                    <X :size="13" aria-hidden="true" />
                  </button>
                </form>

                <template v-else>
                  <RouterLink
                    :to="{ query: { session: String(session.id) } }"
                    :title="sessionDisplayTitle(session)"
                    class="focus-ring min-w-0 flex-1 truncate rounded px-2 py-1.5 text-xs"
                    :aria-current="session.id === sessionId ? 'page' : undefined"
                  >
                    {{ sessionDisplayTitle(session) }}
                  </RouterLink>
                  <div
                    class="pointer-events-none absolute inset-y-0 right-0 flex items-center gap-0.5 rounded-r bg-gradient-to-l from-[#F3F1EC] via-[#F3F1EC] to-transparent pl-4 pr-1 opacity-0 transition-opacity group-hover:pointer-events-auto group-hover:opacity-100 group-focus-within:pointer-events-auto group-focus-within:opacity-100"
                  >
                    <button
                      type="button"
                      class="focus-ring grid size-6 place-items-center rounded text-[#7A7770] hover:bg-[#E5E2DC] hover:text-[#1A1918]"
                      :aria-label="`重命名对话：${sessionDisplayTitle(session)}`"
                      title="重命名"
                      @click="startRename(session, 'sidebar')"
                    >
                      <Pencil :size="12" aria-hidden="true" />
                    </button>
                    <button
                      type="button"
                      class="focus-ring grid size-6 place-items-center rounded text-[#7A7770] hover:bg-[#F3E5E2] hover:text-[#8B4940]"
                      :aria-label="`删除对话：${sessionDisplayTitle(session)}`"
                      title="删除"
                      @click="requestDelete(session)"
                    >
                      <Trash2 :size="12" aria-hidden="true" />
                    </button>
                  </div>
                </template>
              </li>
            </ul>
          </div>
        </div>
      </aside>

      <section class="flex min-h-[560px] flex-col rounded border border-[#E5E2DC] bg-[#FCFBF9] lg:h-[calc(100dvh-160px)]" aria-label="对话">
        <!-- Desktop workspace toolbar -->
        <div class="hidden items-center justify-between gap-3 border-b border-[#EFECE6] px-4 py-2.5 lg:flex">
          <div class="flex min-w-0 flex-1 items-center gap-2">
            <template v-if="sidebarCollapsed">
              <button
                type="button"
                class="focus-ring grid size-7 shrink-0 place-items-center rounded border border-[#E5E2DC] text-[#5F5C56] hover:border-[#1A1918] hover:text-[#1A1918]"
                aria-label="展开历史对话"
                title="展开侧栏"
                data-testid="assistant-sidebar-expand"
                @click="toggleSidebar"
              >
                <PanelLeftOpen :size="14" aria-hidden="true" />
              </button>
              <button
                type="button"
                class="focus-ring inline-flex h-7 shrink-0 items-center gap-1.5 rounded border border-[#E5E2DC] px-2.5 text-[11px] text-[#5F5C56] hover:border-[#1A1918] hover:text-[#1A1918]"
                @click="newConversation"
              >
                <MessageSquarePlus :size="13" aria-hidden="true" />新对话
              </button>
              <span class="h-4 w-px shrink-0 bg-[#E5E2DC]" aria-hidden="true" />
            </template>

            <form
              v-if="activeSession && editingSessionId === activeSession.id && editingScope === 'header'"
              class="flex min-w-0 flex-1 items-center gap-1.5"
              @submit.prevent="submitRename"
            >
              <input
                ref="desktopHeaderRenameInput"
                v-model="editingTitle"
                type="text"
                :maxlength="TITLE_MAX"
                aria-label="对话标题"
                class="focus-ring h-7 min-w-0 max-w-sm flex-1 rounded border border-[#B8894A] bg-white px-2 text-xs text-[#1A1918]"
                :disabled="renaming"
                @keydown.escape.prevent="cancelRename"
              />
              <button
                type="submit"
                class="focus-ring grid size-7 shrink-0 place-items-center rounded text-[#5F7F6A] hover:bg-[#EFECE6]"
                aria-label="保存标题"
                :disabled="renaming"
              >
                <Check :size="14" aria-hidden="true" />
              </button>
              <button
                type="button"
                class="focus-ring grid size-7 shrink-0 place-items-center rounded text-[#7A7770] hover:bg-[#EFECE6]"
                aria-label="取消重命名"
                :disabled="renaming"
                @click="cancelRename"
              >
                <X :size="14" aria-hidden="true" />
              </button>
              <span v-if="renameError" role="alert" class="text-[11px] text-[#8B4940]">{{ renameError }}</span>
            </form>
            <p v-else class="min-w-0 truncate text-xs text-[#5F5C56]" :title="activeTitle" data-testid="assistant-active-title">
              {{ activeTitle }}
            </p>
          </div>

          <div v-if="activeSession && editingScope !== 'header'" class="flex shrink-0 items-center gap-1">
            <button
              type="button"
              class="focus-ring inline-flex h-7 items-center gap-1 rounded px-2 text-[11px] text-[#7A7770] hover:bg-[#F3F1EC] hover:text-[#1A1918]"
              aria-label="重命名当前对话"
              @click="startRename(activeSession, 'header')"
            >
              <Pencil :size="12" aria-hidden="true" />重命名
            </button>
            <button
              type="button"
              class="focus-ring inline-flex h-7 items-center gap-1 rounded px-2 text-[11px] text-[#7A7770] hover:bg-[#F3E5E2] hover:text-[#8B4940]"
              aria-label="删除当前对话"
              @click="requestDelete(activeSession)"
            >
              <Trash2 :size="12" aria-hidden="true" />删除
            </button>
          </div>
        </div>

        <!-- Mobile session bar -->
        <div class="flex items-center justify-between gap-2 border-b border-[#EFECE6] px-4 py-2.5 text-[11px] text-[#8C8881] lg:hidden">
          <form
            v-if="activeSession && editingSessionId === activeSession.id && editingScope === 'mobile'"
            class="flex min-w-0 flex-1 items-center gap-1.5"
            @submit.prevent="submitRename"
          >
            <input
              ref="mobileHeaderRenameInput"
              v-model="editingTitle"
              type="text"
              :maxlength="TITLE_MAX"
              aria-label="对话标题"
              class="focus-ring h-7 min-w-0 flex-1 rounded border border-[#B8894A] bg-white px-2 text-xs text-[#1A1918]"
              :disabled="renaming"
              @keydown.escape.prevent="cancelRename"
            />
            <button type="submit" class="focus-ring grid size-7 shrink-0 place-items-center rounded text-[#5F7F6A]" aria-label="保存标题" :disabled="renaming">
              <Check :size="14" aria-hidden="true" />
            </button>
            <button type="button" class="focus-ring grid size-7 shrink-0 place-items-center rounded text-[#7A7770]" aria-label="取消重命名" :disabled="renaming" @click="cancelRename">
              <X :size="14" aria-hidden="true" />
            </button>
          </form>

          <template v-else>
            <select
              v-if="sessions.length"
              :value="sessionId ?? ''"
              aria-label="历史对话"
              class="focus-ring min-w-0 flex-1 truncate rounded border border-[#E5E2DC] bg-transparent px-2 py-1 text-[11px] text-[#1A1918]"
              @change="pickSession(($event.target as HTMLSelectElement).value)"
            >
              <option value="">新对话</option>
              <option v-for="session in sessions" :key="session.id" :value="session.id">{{ sessionDisplayTitle(session) }}</option>
            </select>
            <span v-else>新对话</span>
            <div class="flex shrink-0 items-center gap-1">
              <button
                v-if="activeSession"
                type="button"
                class="focus-ring grid size-7 place-items-center rounded text-[#7A7770] hover:bg-[#F3F1EC] hover:text-[#1A1918]"
                aria-label="重命名当前对话"
                @click="startRename(activeSession, 'mobile')"
              >
                <Pencil :size="12" aria-hidden="true" />
              </button>
              <button
                v-if="activeSession"
                type="button"
                class="focus-ring grid size-7 place-items-center rounded text-[#7A7770] hover:bg-[#F3E5E2] hover:text-[#8B4940]"
                aria-label="删除当前对话"
                @click="requestDelete(activeSession)"
              >
                <Trash2 :size="12" aria-hidden="true" />
              </button>
              <button v-if="sessionId" type="button" class="focus-ring flex items-center gap-1 rounded px-1.5 py-1 text-[#5F5C56]" @click="newConversation">
                <MessageSquarePlus :size="12" aria-hidden="true" />新对话
              </button>
            </div>
          </template>
        </div>

        <div
          ref="scroller"
          class="thin-scrollbar flex-1 space-y-6 overflow-y-auto px-5 py-6 pb-8 sm:px-7"
          aria-live="polite"
          @scroll="handleScroll"
        >
          <div v-if="turns.length === 0" class="mx-auto max-w-2xl py-12 text-center" data-testid="assistant-welcome">
            <Sparkles :size="22" class="mx-auto text-[#B8894A]" aria-hidden="true" />
            <p class="mt-3 font-serif text-xl">今天想聊哪本书？</p>
            <div class="mt-6 grid gap-2.5 sm:grid-cols-2">
              <button
                v-for="suggestion in SUGGESTIONS"
                :key="suggestion"
                type="button"
                class="focus-ring rounded border border-[#E5E2DC] px-3 py-2.5 text-left text-xs leading-5 text-[#3F3D39] hover:border-[#B8894A]"
                @click="send(suggestion)"
              >
                {{ suggestion }}
              </button>
            </div>
          </div>

          <article v-for="(turn, index) in turns" :key="turn.key" :class="turn.role === 'USER' ? 'flex justify-end' : ''">
            <p v-if="turn.role === 'USER'" class="max-w-[80%] whitespace-pre-line rounded bg-[#F3F1EC] px-3.5 py-2.5 text-sm leading-6">{{ turn.content }}</p>
            <div v-else class="group/answer w-full" :data-testid="`assistant-answer-${turn.status.toLowerCase()}`">
              <AgentTraceBar
                v-if="turn.status === 'PENDING' || (turn.steps && turn.steps.length > 0)"
                :steps="turn.steps ?? []"
                :streaming="turn.status === 'PENDING'"
                :live-note="turn.note"
                :evidence-count="turn.evidenceCount"
                test-id="assistant-steps"
              />
              <p v-else-if="turn.note" class="mb-2 text-[11px] text-[#8C8881]">
                {{ turn.note }}
              </p>

              <p v-if="turn.choices?.length" class="text-sm leading-6 [overflow-wrap:anywhere]">
                {{ turn.content.split('\n')[0] }}
              </p>
              <MarkdownContent
                v-else-if="turn.content"
                :content="turn.content"
                :resolve-citation="(label) => resolveTurnCitation(turn, label)"
                :hide-unknown-citations="turn.status !== 'PENDING'"
                @citation-click="(label) => focusCitation(turn, label)"
              />
              <div
                v-if="turn.choices?.length"
                class="mt-3 flex flex-wrap gap-2"
              >
                <button
                  v-for="(choice, i) in turn.choices"
                  :key="choice"
                  type="button"
                  class="focus-ring max-w-full rounded border border-[#DBD7CD] px-3 py-2 text-left text-xs [overflow-wrap:anywhere] enabled:hover:border-[#B8894A] disabled:opacity-60"
                  :disabled="streaming || index !== turns.length - 1 || !!selectedBook || !!activeGraphAnchor || !!pendingIntentHint"
                  @click="send(`第${i + 1}个版本`, turn.requestId)"
                >{{ choice }}</button>
              </div>
              <div
                v-if="turn.status === 'COMPLETED' && turn.content"
                class="mt-2 flex flex-wrap items-center justify-between gap-x-3 gap-y-1 text-[10px] text-[#9A968F]"
              >
                <p :data-testid="turn.citations.length ? 'answer-basis-cited' : 'answer-basis-general'">
                  依据：{{ turn.choices?.length ? '书架版本' : turn.usage?.model === 'direct-stats' ? '阅读记录' : citationBasisLabel(turn.citations, hasExternalSearchStep(turn.steps)) }}
                </p>
                <TurnUsageMeta v-if="turn.usage" :usage="turn.usage" />
              </div>

              <p v-if="turn.status === 'FAILED' && !turn.content" class="text-xs text-[#8B4940]">这次没有回答成功。</p>

              <div v-if="turn.status === 'COMPLETED' && turn.content" class="mt-2.5 flex items-center gap-2">
                <button
                  type="button"
                  class="focus-ring inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[11px] text-[#9A968F] transition-colors hover:bg-[#F3F1EC] hover:text-[#3F3D39]"
                  :aria-label="copiedTurnKey === turn.key ? '已复制回答' : '复制回答'"
                  @click="copyAnswer(turn)"
                >
                  <Check v-if="copiedTurnKey === turn.key" :size="12" class="text-[#5F7F6A]" aria-hidden="true" />
                  <Copy v-else :size="12" aria-hidden="true" />
                  <span>{{ copiedTurnKey === turn.key ? '已复制' : '复制' }}</span>
                </button>
              </div>

              <ul v-if="turn.citations.length" class="mt-4 grid gap-2 sm:grid-cols-2" aria-label="回答依据">
                <li v-for="citation in turn.citations" :id="`cite-${turn.key}-${citation.label}`" :key="citation.label">
                  <RouterLink :to="citationLocation(citation)" class="focus-ring block h-full rounded border border-[#EFECE6] p-3 hover:border-[#D8D4CC]">
                    <span class="flex items-center gap-1.5 text-[10px] text-[#8C8881]">
                      <span class="rounded bg-[#F3EBDD] px-1 text-[#7A5A2E]">{{ citation.label }}</span>
                      {{ CITATION_TYPE_LABELS[citation.type] }} · {{ citation.bookTitle }}<template v-if="citation.chapterTitle"> · {{ citation.chapterTitle }}</template>
                    </span>
                    <span class="mt-1.5 line-clamp-3 block text-xs leading-5 text-[#3F3D39]">{{ citation.excerpt }}</span>
                  </RouterLink>
                </li>
              </ul>

              <div
                v-for="(action, actionIdx) in turn.actions"
                :key="cardKey(turn.key, action, actionIdx)"
                class="mt-4 rounded border border-[#E8D9BF] bg-[#FBF6EC] p-4"
                :data-testid="action.type === 'PLAN_PROPOSAL' ? 'assistant-plan-proposal' : 'assistant-agent-proposal'"
              >
                <p class="flex items-center gap-1.5 text-[11px] text-[#7A5A2E]">
                  <CalendarClock v-if="action.type === 'PLAN_PROPOSAL'" :size="13" aria-hidden="true" />
                  <Sparkles v-else :size="13" aria-hidden="true" />
                  {{ actionTitle(action.type) }}
                </p>
                <p v-if="action.summary" class="mt-2 text-sm leading-6">{{ action.summary }}</p>
                <template v-if="action.type === 'PLAN_PROPOSAL' && action.proposalId != null">
                  <p v-if="proposalState[action.proposalId] === 'confirmed'" class="mt-3 text-xs text-[#5F7F6A]">已采用，新的计划已生效。</p>
                  <p v-else-if="proposalState[action.proposalId] === 'rejected'" class="mt-3 text-xs text-[#7A7770]">已保留原计划。</p>
                  <template v-else>
                    <p v-if="proposalState[action.proposalId] === 'error'" role="alert" class="mt-2 text-xs text-[#8B4940]">操作失败，建议可能已过期，请到阅读进程查看。</p>
                    <div class="mt-3 flex flex-wrap items-center gap-3">
                      <button type="button" class="focus-ring h-8 rounded bg-[#1A1918] px-4 text-xs text-white disabled:opacity-60" :disabled="proposalState[action.proposalId] === 'confirming'" @click="decide(action, true)">采用调整</button>
                      <button type="button" class="focus-ring h-8 rounded border border-[#D8D4CC] px-4 text-xs text-[#5F5C56]" :disabled="proposalState[action.proposalId] === 'confirming'" @click="decide(action, false)">保留原计划</button>
                      <RouterLink :to="{ name: 'progress' }" class="focus-ring text-xs text-[#7A7770] underline underline-offset-4">在阅读进程中查看</RouterLink>
                    </div>
                  </template>
                </template>
                <template v-else-if="isConfirmableCard(action)">
                  <p
                    v-if="actionCardState[cardKey(turn.key, action, actionIdx)]?.status === 'confirmed'"
                    class="mt-3 text-xs text-[#5F7F6A]"
                    data-testid="assistant-agent-proposal-confirmed"
                  >
                    {{ actionCardState[cardKey(turn.key, action, actionIdx)]?.message ?? '已保存' }}
                  </p>
                  <p
                    v-else-if="actionCardState[cardKey(turn.key, action, actionIdx)]?.status === 'rejected'"
                    class="mt-3 text-xs text-[#7A7770]"
                  >
                    已忽略此建议。
                  </p>
                  <template v-else>
                    <p
                      v-if="actionCardState[cardKey(turn.key, action, actionIdx)]?.status === 'error'"
                      role="alert"
                      class="mt-2 text-xs text-[#8B4940]"
                    >
                      {{ actionCardState[cardKey(turn.key, action, actionIdx)]?.message ?? '保存失败，请稍后重试' }}
                    </p>
                    <div class="mt-3 flex flex-wrap items-center gap-3">
                      <button
                        type="button"
                        class="focus-ring h-8 rounded bg-[#1A1918] px-4 text-xs text-white disabled:opacity-60"
                        :disabled="actionCardState[cardKey(turn.key, action, actionIdx)]?.status === 'confirming'"
                        data-testid="assistant-agent-proposal-confirm"
                        @click="confirmCard(turn, action, actionIdx)"
                      >
                        {{ actionCardState[cardKey(turn.key, action, actionIdx)]?.status === 'confirming' ? '保存中…' : '确认保存' }}
                      </button>
                      <button
                        type="button"
                        class="focus-ring h-8 rounded border border-[#D8D4CC] px-4 text-xs text-[#5F5C56]"
                        :disabled="actionCardState[cardKey(turn.key, action, actionIdx)]?.status === 'confirming'"
                        @click="rejectCard(cardKey(turn.key, action, actionIdx))"
                      >
                        忽略
                      </button>
                    </div>
                  </template>
                </template>
              </div>
            </div>
          </article>
        </div>

        <form class="border-t border-[#EFECE6] bg-[#FCFBF9] p-3 sm:p-4" @submit.prevent="send()">
          <p v-if="errorMessage" role="alert" class="mb-2 text-xs text-[#8B4940]">{{ errorMessage }}</p>
          <div v-if="enabledMcpServers.length > 0" class="mb-2 flex justify-end">
            <button
              type="button"
              role="switch"
              :aria-checked="allowExternalKnowledge"
              :title="externalKnowledgeHint"
              :disabled="streaming"
              class="focus-ring inline-flex items-center gap-1 rounded-full border px-2.5 py-1 text-[11px] transition-colors disabled:opacity-50"
              :class="allowExternalKnowledge
                ? 'border-[#4F6D8B] bg-[#EEF3F7] text-[#35526E]'
                : 'border-[#E5E2DC] bg-transparent text-[#6F6C65] hover:border-[#C9C4BA]'"
              data-testid="assistant-external-knowledge-toggle"
              @click="toggleExternalKnowledge"
            >
              <Globe :size="11" aria-hidden="true" />
              联网查背景
            </button>
          </div>
          <div class="flex items-end gap-2 rounded border border-[#E5E2DC] bg-[#FCFBF9] p-2 focus-within:border-[#1A1918]">
            <textarea
              v-model="question"
              rows="2"
              :maxlength="QUESTION_MAX"
              aria-label="向伴读助手提问"
              placeholder="问问你的书架…（Enter 发送，Shift+Enter 换行）"
              class="block max-h-40 min-h-[44px] flex-1 resize-none bg-transparent px-1.5 py-1 text-sm leading-6 outline-none placeholder:text-[#9A968F]"
              @keydown="onKeydown"
            />
            <button v-if="streaming" type="button" class="focus-ring grid size-9 shrink-0 place-items-center rounded bg-[#1A1918] text-white" aria-label="停止回答" @click="stop">
              <Square :size="13" aria-hidden="true" />
            </button>
            <button v-else type="submit" class="focus-ring grid size-9 shrink-0 place-items-center rounded bg-[#1A1918] text-white disabled:opacity-40" :disabled="!question.trim()" aria-label="发送">
              <ArrowUp :size="16" aria-hidden="true" />
            </button>
          </div>
        </form>
      </section>
    </div>

    <ConfirmModal
      :open="Boolean(deletingSession)"
      title="删除这条对话？"
      :description="deletingSession ? `「${sessionDisplayTitle(deletingSession)}」及其中的所有问答记录将被永久删除，无法恢复。` : ''"
      confirm-label="删除"
      :busy="deleteBusy"
      :error="deleteError"
      @cancel="cancelDelete"
      @confirm="confirmDelete"
    />
  </AppShell>
</template>
