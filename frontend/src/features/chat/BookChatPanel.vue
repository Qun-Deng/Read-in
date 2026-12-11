<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import {
  ArrowUpRight,
  BookOpen,
  LoaderCircle,
  MessageSquarePlus,
  Send,
  Square,
} from 'lucide-vue-next'
import { useQuery, useQueryClient } from '@tanstack/vue-query'

import type { ParseJobStatus } from '@/features/book/types'
import { ApiError } from '@/shared/api/api-error'
import MarkdownContent from '@/shared/markdown/MarkdownContent.vue'

import {
  chatSessionsQuery,
  getChatConversation,
  streamBookChat,
  type ChatConversation,
  type ChatMessageDetail,
  type ChatStreamRequest,
} from './chatApi'

const props = defineProps<{
  bookId: number
  parseStatus: ParseJobStatus | null
}>()
const emit = defineEmits<{
  jump: [spineIndex: number]
}>()
const queryClient = useQueryClient()
const selectedSessionId = ref<number | null>(null)
const question = ref('')
const pendingQuestion = ref('')
const partial = ref('')
const streamError = ref('')
const active = shallowRef<AbortController>()
const scrollArea = ref<HTMLElement | null>(null)
let lastRequest: ChatStreamRequest | null = null
let initializedSelection = false

const sessions = useQuery(chatSessionsQuery(props.bookId))
const conversation = useQuery({
  queryKey: computed(() => ['chat-conversation', props.bookId, selectedSessionId.value]),
  queryFn: () => getChatConversation(props.bookId, selectedSessionId.value!),
  enabled: computed(() => selectedSessionId.value !== null),
  staleTime: 30_000,
})
const messages = computed(() => conversation.data.value?.messages ?? [])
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
const sessionsError = computed(() => (
  sessions.error.value instanceof ApiError
    ? sessions.error.value.message
    : '对话记录暂时无法加载'
))
const conversationError = computed(() => (
  conversation.error.value instanceof ApiError
    ? conversation.error.value.message
    : '这段对话暂时无法加载'
))

watch(() => sessions.data.value, (items) => {
  if (initializedSelection || selectedSessionId.value !== null || !items?.length) return
  selectedSessionId.value = items[0].id
  initializedSelection = true
}, { immediate: true })

watch(
  () => [messages.value.length, pendingQuestion.value, partial.value],
  async () => {
    await nextTick()
    if (scrollArea.value) scrollArea.value.scrollTop = scrollArea.value.scrollHeight
  },
)

function sessionLabel(preview: string | null, updatedAt: string): string {
  const date = new Intl.DateTimeFormat('zh-CN', {
    month: 'numeric',
    day: 'numeric',
  }).format(new Date(updatedAt))
  const text = preview?.replace(/\s+/g, ' ').trim() || '空白对话'
  return `${date} · ${text.length > 36 ? `${text.slice(0, 36)}…` : text}`
}

function selectSession(): void {
  pendingQuestion.value = ''
  partial.value = ''
  streamError.value = ''
  lastRequest = null
}

function startNewConversation(): void {
  if (streaming.value) return
  initializedSelection = true
  selectedSessionId.value = null
  pendingQuestion.value = ''
  partial.value = ''
  streamError.value = ''
  lastRequest = null
  question.value = ''
}

function streamMessage(cause: unknown): string {
  if (!(cause instanceof ApiError)) return '生成中断，请重试'
  if (cause.code === 0) return '网络连接中断，可重试本次提问'
  if (cause.code === 504) return '生成超时，可重试本次提问'
  if (cause.code === 409) return '这次提问状态已变化，请开始新对话'
  if (cause.code === 503) return '对话服务尚未配置完成'
  return cause.message || '生成中断，请重试'
}

function userMessage(request: ChatStreamRequest): ChatMessageDetail {
  return {
    id: -Date.now(),
    requestId: request.requestId,
    role: 'USER',
    content: request.question,
    status: 'COMPLETED',
    reviewSpineIndex: request.reviewSpineIndex ?? null,
    maxChunkIndex: request.maxChunkIndex ?? null,
    createdAt: new Date().toISOString(),
    citations: [],
  }
}

function assistantMessage(
  request: ChatStreamRequest,
  answer: string,
  citations: ChatMessageDetail['citations'],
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

async function runStream(request: ChatStreamRequest): Promise<void> {
  if (active.value) return
  const controller = new AbortController()
  active.value = controller
  pendingQuestion.value = request.question
  partial.value = ''
  streamError.value = ''
  try {
    const done = await streamBookChat(props.bookId, request, controller.signal, {
      onMeta: (meta) => {
        if (lastRequest) lastRequest.sessionId = meta.sessionId
      },
      onText: (text) => {
        if (!controller.signal.aborted) partial.value += text
      },
    })
    if (controller.signal.aborted) return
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
          ...conversationValue.messages,
          userMessage(request),
          assistantMessage(request, done.answer, done.citations),
        ],
      },
    )
    selectedSessionId.value = done.sessionId
    initializedSelection = true
    pendingQuestion.value = ''
    partial.value = ''
    lastRequest = null
    await queryClient.invalidateQueries({ queryKey: ['chat-sessions', props.bookId] })
  } catch (cause) {
    streamError.value = controller.signal.aborted ? '已停止生成' : streamMessage(cause)
  } finally {
    if (active.value === controller) active.value = undefined
  }
}

function submit(): void {
  const text = question.value.trim()
  if (!text || streaming.value || !ready.value || hasUnresolvedRequest.value) return
  lastRequest = {
    requestId: crypto.randomUUID(),
    question: text,
    sessionId: selectedSessionId.value ?? undefined,
  }
  question.value = ''
  void runStream(lastRequest)
}

function retry(): void {
  if (!lastRequest || streaming.value) return
  void runStream(lastRequest)
}

function discardPending(): void {
  pendingQuestion.value = ''
  partial.value = ''
  streamError.value = ''
  lastRequest = null
}

function stop(): void {
  active.value?.abort()
}

function handleComposerKeydown(event: KeyboardEvent): void {
  if (event.key !== 'Enter' || event.shiftKey) return
  event.preventDefault()
  submit()
}

onBeforeUnmount(() => active.value?.abort())
</script>

<template>
  <div class="flex min-h-0 flex-1 flex-col">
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
        type="button"
        class="focus-ring grid size-9 shrink-0 place-items-center border border-[#E5E2DC] text-[#7A7770] hover:text-[#1A1918] disabled:opacity-50"
        aria-label="开始新对话"
        :disabled="streaming"
        @click="startNewConversation"
      >
        <MessageSquarePlus :size="16" aria-hidden="true" />
      </button>
    </div>

    <div ref="scrollArea" class="min-h-0 flex-1 overflow-y-auto px-5 py-5">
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
        <div>
          <BookOpen class="mx-auto text-[#9A968F]" :size="28" :stroke-width="1.2" aria-hidden="true" />
          <p class="mt-4 font-serif text-xl">问整本书一个问题</p>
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
          <MarkdownContent
            v-if="message.role === 'ASSISTANT' && message.content"
            :content="message.content"
            size="compact"
            class="mt-2"
          />
          <p v-else class="mt-2 whitespace-pre-wrap text-sm leading-7 [overflow-wrap:anywhere]">
            {{ message.content }}
          </p>
          <div v-if="message.citations.length" class="mt-3 space-y-2 text-left">
            <button
              v-for="citation in message.citations"
              :key="citation.label"
              type="button"
              class="focus-ring block w-full border-l-2 border-[#C9C3B9] pl-3 text-left hover:border-[#777168]"
              @click="emit('jump', citation.spineIndex)"
            >
              <span class="flex items-center gap-1 text-[10px] text-[#7A7770]">
                [{{ citation.label }}] {{ citation.chapterTitle }}
                <ArrowUpRight :size="10" aria-hidden="true" />
              </span>
              <span class="mt-1 block line-clamp-3 text-xs leading-5 text-[#6F6A62]">{{ citation.excerpt }}</span>
            </button>
          </div>
        </article>

        <article v-if="pendingQuestion" class="ml-8 border-r-2 border-[#D8D4CC] pr-3 text-right">
          <p class="text-[10px] tracking-[0.08em] text-[#9A968F]">你</p>
          <p class="mt-2 whitespace-pre-wrap text-sm leading-7 [overflow-wrap:anywhere]">{{ pendingQuestion }}</p>
        </article>
        <article v-if="partial" class="mr-4">
          <p class="text-[10px] tracking-[0.08em] text-[#9A968F]">伴读</p>
          <MarkdownContent :content="partial" size="compact" class="mt-2" />
        </article>

        <div v-if="streamError" class="border-l-2 border-[#8B4940] pl-3 text-xs text-[#8B4940]" role="alert">
          <p>{{ streamError }}</p>
          <div class="mt-2 flex items-center gap-4">
            <button v-if="lastRequest && !streaming" type="button" class="focus-ring underline underline-offset-4" @click="retry">重试</button>
            <button type="button" class="focus-ring underline underline-offset-4" @click="discardPending">放弃本次</button>
          </div>
        </div>
      </div>
    </div>

    <form class="shrink-0 border-t border-[#E5E2DC] p-4" @submit.prevent="submit">
      <p v-if="!ready" class="mb-3 text-xs text-[#7A7770]" role="status">
        {{ parseStatus === 'FAILED' ? '书籍解析失败，暂时无法提问。' : '书籍解析完成后即可提问。' }}
      </p>
      <label class="block">
        <span class="sr-only">向书籍提问</span>
        <textarea
          v-model="question"
          rows="3"
          maxlength="4000"
          class="focus-ring block w-full resize-none border border-[#E5E2DC] bg-transparent p-3 text-sm leading-6 placeholder:text-[#8C8881] disabled:opacity-50"
          placeholder="向这本书提问"
          :disabled="!ready || streaming || hasUnresolvedRequest"
          @keydown="handleComposerKeydown"
        />
      </label>
      <div class="mt-3 flex items-center justify-between gap-3">
        <span class="text-[10px] tabular-nums text-[#9A968F]">{{ question.length }}/4000</span>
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
  </div>
</template>
