<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { ArrowUp, BookOpen, CalendarClock, LoaderCircle, MessageSquarePlus, Sparkles, Square } from 'lucide-vue-next'
import { useQuery, useQueryClient } from '@tanstack/vue-query'
import { useRoute, useRouter } from 'vue-router'

import { ApiError } from '@/shared/api/api-error'
import AppShell from '@/shared/components/AppShell.vue'
import PageHeader from '@/shared/components/PageHeader.vue'
import { confirmPlanProposal, rejectPlanProposal } from '@/features/plan/planApi'

import {
  askAssistant,
  ASSISTANT_MODE_OPTIONS,
  CITATION_TYPE_LABELS,
  citationLocation,
  getAssistantConversation,
  listAssistantSessions,
  splitCitations,
  type AssistantAction,
  type AssistantCitation,
  type AssistantMode,
  type AssistantStep,
} from './assistantApi'

interface Turn {
  key: string
  role: 'USER' | 'ASSISTANT'
  content: string
  status: 'PENDING' | 'COMPLETED' | 'FAILED'
  citations: AssistantCitation[]
  actions: AssistantAction[]
  note?: string
  steps?: AssistantStep[]
  modeLabel?: string
}

const QUESTION_MAX = 2000
const SUGGESTIONS = [
  '我最近读的书里，有哪些反复出现的主题？',
  '帮我回顾一下这周读了什么',
  '我的划线里，哪些段落彼此呼应？',
  '最近有点忙，帮我把阅读计划放慢一点',
]

const route = useRoute()
const router = useRouter()
const queryClient = useQueryClient()
const sessionId = computed(() => (typeof route.query.session === 'string' ? Number(route.query.session) : null))

const sessionsQuery = useQuery({ queryKey: ['assistant-sessions'], queryFn: listAssistantSessions, staleTime: 10_000 })
const turns = ref<Turn[]>([])
const question = ref('')
const selectedMode = ref<AssistantMode>('AUTO')
const streaming = ref(false)
const errorMessage = ref('')
const scroller = ref<HTMLElement | null>(null)
let controller: AbortController | null = null
let loadedSession: number | null = null

async function loadConversation(id: number | null): Promise<void> {
  if (id === loadedSession) return
  loadedSession = id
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
    turns.value = conversation.messages.map((message) => ({
      key: `${message.id}`,
      role: message.role,
      content: message.content ?? '',
      status: message.status,
      citations: message.citations,
      actions: message.actions,
      note: message.status === 'FAILED' ? '这次没有回答成功' : undefined,
    }))
    await scrollToEnd()
  } catch {
    errorMessage.value = '这段对话打不开了'
  }
}

watch(sessionId, (id) => { if (!streaming.value) void loadConversation(id) }, { immediate: true })

watch(
  () => [route.query.prompt, route.query.mode] as const,
  ([promptParam, modeParam]) => {
    if (typeof promptParam === 'string' && promptParam.trim() && !question.value.trim()) {
      question.value = promptParam.trim()
    }
    if (
      typeof modeParam === 'string'
      && ASSISTANT_MODE_OPTIONS.some((option) => option.value === modeParam)
    ) {
      selectedMode.value = modeParam as AssistantMode
    }
  },
  { immediate: true },
)

async function scrollToEnd(): Promise<void> {
  await nextTick()
  scroller.value?.scrollTo({ top: scroller.value.scrollHeight })
}

function newConversation(): void {
  controller?.abort()
  turns.value = []
  errorMessage.value = ''
  loadedSession = null
  void router.replace({ query: {} })
}

function pickSession(value: string): void {
  if (!value) newConversation()
  else void router.replace({ query: { session: value } })
}

async function send(text = question.value): Promise<void> {
  const trimmed = text.trim()
  if (!trimmed || streaming.value) return
  question.value = ''
  errorMessage.value = ''
  streaming.value = true
  const requestId = crypto.randomUUID()
  turns.value.push({ key: `q-${requestId}`, role: 'USER', content: trimmed, status: 'COMPLETED', citations: [], actions: [] })
  turns.value.push({ key: `a-${requestId}`, role: 'ASSISTANT', content: '', status: 'PENDING', citations: [], actions: [], note: '正在翻阅你的书架…', steps: [] })
  // The reactive copy in the list, so streamed updates render.
  const turn = turns.value[turns.value.length - 1]!
  await scrollToEnd()
  controller = new AbortController()
  try {
    const done = await askAssistant(
      {
        sessionId: sessionId.value ?? undefined,
        requestId,
        question: trimmed,
        mode: selectedMode.value,
      },
      controller.signal,
      {
        onMeta: (meta) => {
          if (meta.sessionId !== sessionId.value) {
            loadedSession = meta.sessionId
            void router.replace({ query: { session: String(meta.sessionId) } })
          }
        },
        onStep: (step) => {
          turn.steps = [...(turn.steps ?? []), step]
          turn.note = `${step.label} · ${step.summary}`
          void scrollToEnd()
        },
        onContext: (context) => {
          if (context.modeLabel) turn.modeLabel = context.modeLabel
          const baseNote = context.evidence > 0
            ? `查阅了 ${context.evidence} 处笔记与原文`
            : '没有找到直接相关的笔记，按阅读数据回答'
          turn.note = context.reflectionRounds
            ? `${baseNote}（含 ${context.reflectionRounds} 轮补充检索）`
            : baseNote
        },
        onText: (piece) => {
          turn.content += piece
          void scrollToEnd()
        },
      },
    )
    turn.content = done.answer
    turn.citations = done.citations
    turn.actions = done.actions
    turn.status = 'COMPLETED'
    turn.note = undefined
    await queryClient.invalidateQueries({ queryKey: ['assistant-sessions'] })
  } catch (error) {
    turn.status = 'FAILED'
    turn.note = undefined
    if (!controller.signal.aborted) {
      errorMessage.value = error instanceof ApiError ? friendly(error) : '伴读助手暂时无法回答，请稍后再试'
    }
  } finally {
    streaming.value = false
    controller = null
    await scrollToEnd()
  }
}

function friendly(error: ApiError): string {
  if (error.code === 503) return '还没有配置语言模型，伴读助手暂时不能回答'
  if (error.code === 504) return '回答超时了，换个更具体的问题试试'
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

async function decide(action: AssistantAction, accept: boolean): Promise<void> {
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

function citationFor(turn: Turn, label: string): AssistantCitation | undefined {
  return turn.citations.find((citation) => citation.label === label)
}

function focusCitation(turn: Turn, label: string): void {
  document.getElementById(`cite-${turn.key}-${label}`)?.scrollIntoView({ block: 'nearest', behavior: 'smooth' })
}

onBeforeUnmount(() => controller?.abort())
</script>

<template>
  <AppShell active="assistant">
    <PageHeader eyebrow="COMPANION" title="伴读助手">问问你的书架：读过的书、划过的线、写下的札记</PageHeader>

    <div class="mt-6 grid gap-6 lg:grid-cols-[220px_minmax(0,1fr)]">
      <aside class="hidden lg:block" aria-label="历史对话">
        <button type="button" class="focus-ring flex h-9 w-full items-center gap-2 rounded border border-[#E5E2DC] px-3 text-xs hover:border-[#1A1918]" @click="newConversation">
          <MessageSquarePlus :size="14" aria-hidden="true" />新对话
        </button>
        <ul class="mt-4 space-y-1">
          <li v-for="session in sessionsQuery.data.value ?? []" :key="session.id">
            <RouterLink
              :to="{ query: { session: String(session.id) } }"
              class="focus-ring block truncate rounded px-2.5 py-2 text-xs hover:bg-[#F3F1EC]"
              :class="session.id === sessionId ? 'bg-[#F3F1EC] text-[#1A1918]' : 'text-[#5F5C56]'"
              :aria-current="session.id === sessionId ? 'page' : undefined"
            >
              {{ session.preview ?? '未命名对话' }}
            </RouterLink>
          </li>
        </ul>
      </aside>

      <section class="flex min-h-[560px] flex-col rounded border border-[#E5E2DC]" aria-label="对话">
        <div class="flex items-center justify-between gap-3 border-b border-[#EFECE6] px-4 py-2.5 text-[11px] text-[#8C8881] lg:hidden">
          <select
            v-if="(sessionsQuery.data.value ?? []).length"
            :value="sessionId ?? ''"
            aria-label="历史对话"
            class="focus-ring min-w-0 flex-1 truncate rounded border border-[#E5E2DC] bg-transparent px-2 py-1 text-[11px]"
            @change="pickSession(($event.target as HTMLSelectElement).value)"
          >
            <option value="">新对话</option>
            <option v-for="session in sessionsQuery.data.value" :key="session.id" :value="session.id">{{ session.preview ?? '未命名对话' }}</option>
          </select>
          <span v-else>新对话</span>
          <button v-if="sessionId" type="button" class="focus-ring flex shrink-0 items-center gap-1" @click="newConversation">
            <MessageSquarePlus :size="12" aria-hidden="true" />新对话
          </button>
        </div>

        <div ref="scroller" class="flex-1 space-y-6 overflow-y-auto px-4 py-6 sm:px-6 lg:max-h-[calc(100dvh-280px)]" aria-live="polite">
          <div v-if="turns.length === 0" class="mx-auto max-w-lg py-8 text-center" data-testid="assistant-welcome">
            <Sparkles :size="22" class="mx-auto text-[#B8894A]" aria-hidden="true" />
            <p class="mt-3 font-serif text-xl">今天想聊哪本书？</p>
            <p class="mt-2 text-xs leading-5 text-[#7A7770]">伴读助手会翻阅你的划线、札记、书中原文和阅读记录来回答，并标出依据。它可以起草计划调整，但只有你确认后才会生效。</p>
            <div class="mt-6 grid gap-2 sm:grid-cols-2">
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

          <article v-for="turn in turns" :key="turn.key" :class="turn.role === 'USER' ? 'flex justify-end' : ''">
            <p v-if="turn.role === 'USER'" class="max-w-[85%] whitespace-pre-line rounded bg-[#F3F1EC] px-3.5 py-2.5 text-sm leading-6">{{ turn.content }}</p>
            <div v-else class="max-w-[95%]" :data-testid="`assistant-answer-${turn.status.toLowerCase()}`">
              <p v-if="turn.note || turn.modeLabel" class="mb-2 flex flex-wrap items-center gap-1.5 text-[11px] text-[#8C8881]">
                <LoaderCircle v-if="turn.status === 'PENDING'" :size="12" class="animate-spin" aria-hidden="true" />
                <span v-if="turn.modeLabel" class="rounded bg-[#F3EBDD] px-1.5 py-0.5 text-[10px] text-[#7A5A2E]" data-testid="assistant-mode-badge">{{ turn.modeLabel }}</span>
                <span v-if="turn.note">{{ turn.note }}</span>
              </p>
              <ol v-if="turn.steps && turn.steps.length" class="mb-3 flex flex-wrap gap-1.5" aria-label="检索步骤" data-testid="assistant-steps">
                <li
                  v-for="(step, idx) in turn.steps"
                  :key="`${step.node}-${idx}`"
                  :title="step.summary"
                  class="rounded border border-[#EFECE6] bg-[#FCFBF9] px-2 py-0.5 text-[10px] text-[#7A7770]"
                >
                  {{ step.label }}
                </li>
              </ol>
              <p v-if="turn.content" class="whitespace-pre-line font-serif text-[15px] leading-7">
                <template v-for="(part, index) in splitCitations(turn.content)" :key="index">
                  <template v-if="part.kind === 'text'">{{ part.text }}</template>
                  <button
                    v-else-if="citationFor(turn, part.label)"
                    type="button"
                    class="focus-ring mx-0.5 inline-block rounded bg-[#F3EBDD] px-1 align-super font-sans text-[10px] leading-4 text-[#7A5A2E] hover:bg-[#EADBC2]"
                    :aria-label="`依据 ${part.label}：${citationFor(turn, part.label)!.bookTitle}`"
                    @click="focusCitation(turn, part.label)"
                  >{{ part.label }}</button>
                </template>
              </p>
              <p v-if="turn.status === 'FAILED' && !turn.content" class="text-xs text-[#8B4940]">这次没有回答成功。</p>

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

              <div v-for="action in turn.actions" :key="action.proposalId" class="mt-4 rounded border border-[#E8D9BF] bg-[#FBF6EC] p-4" data-testid="assistant-plan-proposal">
                <p class="flex items-center gap-1.5 text-[11px] text-[#7A5A2E]"><CalendarClock :size="13" aria-hidden="true" />阅读计划调整建议</p>
                <p v-if="action.summary" class="mt-2 text-sm leading-6">{{ action.summary }}</p>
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
              </div>
            </div>
          </article>
        </div>

        <form class="border-t border-[#EFECE6] p-3 sm:p-4" @submit.prevent="send()">
          <p v-if="errorMessage" role="alert" class="mb-2 text-xs text-[#8B4940]">{{ errorMessage }}</p>
          <div class="mb-2 flex flex-wrap items-center gap-1.5" role="radiogroup" aria-label="对话模式" data-testid="assistant-mode-switcher">
            <button
              v-for="option in ASSISTANT_MODE_OPTIONS"
              :key="option.value"
              type="button"
              role="radio"
              :aria-checked="selectedMode === option.value"
              :title="option.hint"
              class="focus-ring rounded-full border px-2.5 py-1 text-[11px] transition-colors"
              :class="selectedMode === option.value
                ? 'border-[#B8894A] bg-[#F3EBDD] text-[#7A5A2E]'
                : 'border-[#E5E2DC] bg-transparent text-[#6F6C65] hover:border-[#C9C4BA]'"
              @click="selectedMode = option.value"
            >
              {{ option.label }}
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
          <p class="mt-2 flex items-center gap-1 text-[10px] text-[#9A968F]">
            <BookOpen :size="11" aria-hidden="true" />想问某一本书的具体内容？在阅读器里打开「伴读助手 · 本书模式」更准确。
          </p>
        </form>
      </section>
    </div>
  </AppShell>
</template>
