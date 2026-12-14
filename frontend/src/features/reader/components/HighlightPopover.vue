<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { Check, Copy, MessageSquareText, Send, Sparkles, StickyNote } from 'lucide-vue-next'

import { ApiError } from '@/shared/api/api-error'
import { useDraft } from '@/shared/useDraft'

import type { HighlightColor, SelectionEvent } from '../engine/EpubEngine'
import { createNote, type BookNote } from '@/features/note/noteApi'
import { HIGHLIGHT_OPTIONS, highlightAccent } from '@/features/note/highlightOptions'

export interface SelectionAskRequest {
  selection: SelectionEvent
  question: string
  intentHint: string
  autoSend: boolean
}

const props = defineProps<{
  bookId: number
  selection: SelectionEvent
}>()

const emit = defineEmits<{
  created: [note: BookNote]
  ask: [request: SelectionAskRequest]
  close: []
}>()

const root = ref<HTMLElement | null>(null)
const noteInput = ref<HTMLTextAreaElement | null>(null)
const askInput = ref<HTMLInputElement | null>(null)
const expanded = ref(false)
const askExpanded = ref(false)
const { text: askQuestion, clear: clearAsk } = useDraft(() => 'ask.' + props.bookId + '.' + props.selection.cfiRange)
const selectedColor = ref<HighlightColor>('YELLOW')
const { text: noteContent, clear: clearNote } = useDraft(() => 'highlight.' + props.bookId + '.' + props.selection.cfiRange)
const saving = ref(false)
const copied = ref(false)
const errorMessage = ref('')
const viewport = ref({ width: window.innerWidth, height: window.innerHeight })
let copyTimer: number | undefined

const width = computed(() => (expanded.value || askExpanded.value) ? 376 : 386)
const estimatedHeight = computed(() => expanded.value ? 264 : askExpanded.value ? 174 : 52)
const layout = computed(() => {
  const margin = 12
  const center = props.selection.x + props.selection.width / 2
  const maxWidth = Math.min(width.value, Math.max(280, viewport.value.width - margin * 2))
  const left = Math.min(
    viewport.value.width - maxWidth - margin,
    Math.max(margin, center - maxWidth / 2),
  )
  const above = props.selection.y - estimatedHeight.value - 12
  const placement: 'above' | 'below' = above >= margin ? 'above' : 'below'
  const top = placement === 'above'
    ? above
    : Math.min(
        viewport.value.height - estimatedHeight.value - margin,
        props.selection.y + props.selection.height + 12,
      )
  const arrowOffset = Math.min(maxWidth - 20, Math.max(20, center - left))
  return {
    placement,
    arrowOffset,
    style: { left: `${left}px`, top: `${Math.max(margin, top)}px`, width: `${maxWidth}px` },
  }
})

const quotePreview = computed(() => {
  const normalized = props.selection.quoteText.replace(/\s+/g, ' ').trim()
  return normalized.length > 72 ? `${normalized.slice(0, 72)}…` : normalized
})

function onDocumentPointerDown(event: PointerEvent): void {
  if (!root.value?.contains(event.target as Node)) emit('close')
}

function onDocumentKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape') emit('close')
}

function onResize(): void {
  viewport.value = { width: window.innerWidth, height: window.innerHeight }
}

async function selectColor(color: HighlightColor): Promise<void> {
  selectedColor.value = color
  if (!expanded.value) await save(color, undefined)
}

async function openEditor(): Promise<void> {
  askExpanded.value = false
  expanded.value = true
  await nextTick()
  noteInput.value?.focus()
}

async function toggleAskPanel(): Promise<void> {
  expanded.value = false
  askExpanded.value = !askExpanded.value
  if (askExpanded.value) {
    await nextTick()
    askInput.value?.focus()
  }
}

async function copyQuote(): Promise<void> {
  try {
    await navigator.clipboard?.writeText(props.selection.quoteText)
    copied.value = true
    if (copyTimer !== undefined) window.clearTimeout(copyTimer)
    copyTimer = window.setTimeout(() => { copied.value = false }, 1500)
  } catch {
    errorMessage.value = '复制失败，请手动复制'
  }
}

function shortSelectionLabel(): string {
  const normalized = props.selection.quoteText.replace(/\s+/g, ' ').trim()
  return normalized.length > 24 ? `${normalized.slice(0, 24)}…` : normalized
}

function triggerQuickAsk(intentHint: 'WHO_IS_THIS' | 'EXPLAIN_SELECTION' | 'TRACE_EARLIER'): void {
  const label = shortSelectionLabel()
  const questionByIntent: Record<typeof intentHint, string> = {
    WHO_IS_THIS: `「${label}」是谁？`,
    EXPLAIN_SELECTION: `请解释「${label}」这段话的含义。`,
    TRACE_EARLIER: `这段内容与前文或我的笔记有什么呼应或线索？`,
  }
  emit('ask', {
    selection: props.selection,
    question: questionByIntent[intentHint],
    intentHint,
    autoSend: true,
  })
  emit('close')
}

function submitCustomAsk(): void {
  const trimmed = askQuestion.value.trim()
  if (!trimmed) return
  clearAsk()
  emit('ask', {
    selection: props.selection,
    question: trimmed,
    intentHint: 'SELECTION_QA',
    autoSend: true,
  })
  emit('close')
}

function handleNoteKeydown(event: KeyboardEvent): void {
  if ((event.metaKey || event.ctrlKey) && event.key === 'Enter') {
    event.preventDefault()
    void saveSelected()
  }
}

async function saveSelected(): Promise<void> {
  await save(selectedColor.value, noteContent.value.trim() || undefined)
}

async function save(color: HighlightColor, content?: string): Promise<void> {
  if (saving.value) return
  saving.value = true
  errorMessage.value = ''
  try {
    const note = await createNote(props.bookId, {
      cfiRange: props.selection.cfiRange,
      quoteText: props.selection.quoteText,
      chapterTitle: props.selection.chapterTitle,
      noteContent: content,
      color,
    })
    clearNote()
    emit('created', note)
    emit('close')
  } catch (error) {
    errorMessage.value = error instanceof ApiError ? error.userMessage : '保存失败，请稍后重试'
  } finally {
    saving.value = false
  }
}

onMounted(() => {
  document.addEventListener('pointerdown', onDocumentPointerDown)
  document.addEventListener('keydown', onDocumentKeydown)
  window.addEventListener('resize', onResize)
})

onBeforeUnmount(() => {
  if (copyTimer !== undefined) window.clearTimeout(copyTimer)
  document.removeEventListener('pointerdown', onDocumentPointerDown)
  document.removeEventListener('keydown', onDocumentKeydown)
  window.removeEventListener('resize', onResize)
})
</script>

<template>
  <div ref="root" class="readin-popover-enter fixed z-50" :style="layout.style" role="dialog" aria-label="划线与批注">
    <div class="relative rounded-xl border border-[#DDD7CC] bg-[#FCFBF9]/95 p-2 text-[#1A1918] shadow-[0_12px_32px_rgba(26,25,24,0.12),0_2px_6px_rgba(26,25,24,0.06)] backdrop-blur-md">
      <span
        aria-hidden="true"
        class="pointer-events-none absolute size-2.5 -translate-x-1/2 rotate-45 border-[#DDD7CC] bg-[#FCFBF9]"
        :class="layout.placement === 'above'
          ? '-bottom-[5.5px] border-r border-b'
          : '-top-[5.5px] border-t border-l'"
        :style="{ left: `${layout.arrowOffset}px` }"
      />

      <div class="flex items-center gap-0.5">
        <button
          v-for="color in HIGHLIGHT_OPTIONS"
          :key="color.value"
          type="button"
          class="group focus-ring grid size-8 place-items-center rounded-full transition-colors hover:bg-[#F3F1EC]"
          :aria-label="`${color.label}高亮`"
          :title="color.label"
          :aria-pressed="selectedColor === color.value"
          :disabled="saving"
          @click="selectColor(color.value)"
        >
          <span
            class="size-4 rounded-full border border-black/10 transition-transform duration-150 group-hover:scale-110"
            :class="expanded && selectedColor === color.value ? 'scale-110 ring-2 ring-[#B8894A] ring-offset-2 ring-offset-[#FCFBF9]' : ''"
            :style="{ backgroundColor: color.swatch }"
          />
        </button>

        <span class="mx-1 h-4 w-px bg-[#E5E2DC]" aria-hidden="true" />

        <button
          type="button"
          class="focus-ring flex h-8 items-center gap-1 rounded-lg px-2 text-xs text-[#3F3D39] transition-colors hover:bg-[#F3F1EC]"
          :class="expanded ? 'bg-[#F3F1EC] text-[#1A1918]' : ''"
          :aria-expanded="expanded"
          @click="openEditor"
        >
          <MessageSquareText :size="13.5" aria-hidden="true" />
          批注
        </button>
        <button
          type="button"
          class="focus-ring flex h-8 items-center gap-1 rounded-lg px-2 text-xs text-[#7A5A2E] transition-colors hover:bg-[#F3EBDD]"
          :class="askExpanded ? 'bg-[#F3EBDD]' : ''"
          data-testid="highlight-ask-trigger"
          @click="toggleAskPanel"
        >
          <Sparkles :size="13" aria-hidden="true" />
          问伴读
        </button>
        <button
          type="button"
          class="focus-ring flex h-8 items-center gap-1 rounded-lg px-2 text-xs text-[#6F6C65] transition-colors hover:bg-[#F3F1EC] hover:text-[#1A1918]"
          :aria-label="copied ? '已复制选中文本' : '复制选中文本'"
          data-testid="highlight-copy-trigger"
          @click="copyQuote"
        >
          <Check v-if="copied" :size="13" class="text-[#5F7F6A]" aria-hidden="true" />
          <Copy v-else :size="13" aria-hidden="true" />
          <span>{{ copied ? '已复制' : '复制' }}</span>
        </button>
      </div>

      <div v-if="askExpanded" class="mt-2 border-t border-[#ECE8E0] pt-2.5" data-testid="highlight-ask-panel">
        <div class="flex flex-wrap gap-1.5">
          <button
            type="button"
            class="focus-ring rounded-full border border-[#E8D9BF] bg-[#FBF6EC] px-2.5 py-1 text-[11px] text-[#7A5A2E] transition-colors hover:border-[#B8894A] hover:bg-[#F6ECDC]"
            data-testid="highlight-ask-who"
            @click="triggerQuickAsk('WHO_IS_THIS')"
          >
            这是谁？
          </button>
          <button
            type="button"
            class="focus-ring rounded-full border border-[#E8D9BF] bg-[#FBF6EC] px-2.5 py-1 text-[11px] text-[#7A5A2E] transition-colors hover:border-[#B8894A] hover:bg-[#F6ECDC]"
            data-testid="highlight-ask-explain"
            @click="triggerQuickAsk('EXPLAIN_SELECTION')"
          >
            解释这段
          </button>
          <button
            type="button"
            class="focus-ring rounded-full border border-[#E8D9BF] bg-[#FBF6EC] px-2.5 py-1 text-[11px] text-[#7A5A2E] transition-colors hover:border-[#B8894A] hover:bg-[#F6ECDC]"
            data-testid="highlight-ask-trace"
            @click="triggerQuickAsk('TRACE_EARLIER')"
          >
            联查前文
          </button>
        </div>
        <form class="mt-2 flex items-center gap-1.5" @submit.prevent="submitCustomAsk">
          <input
            ref="askInput"
            v-model="askQuestion"
            type="text"
            maxlength="400"
            aria-label="围绕选中片段向伴读提问"
            placeholder="围绕这段话自由提问…"
            class="focus-ring h-8 min-w-0 flex-1 rounded-lg border border-[#E5E2DC] bg-white/80 px-2.5 text-xs placeholder:text-[#9A968F]"
          />
          <button
            type="submit"
            class="focus-ring inline-flex h-8 shrink-0 items-center gap-1 rounded-lg bg-[#1A1918] px-2.5 text-xs text-white transition-opacity disabled:opacity-40"
            :disabled="!askQuestion.trim()"
          >
            <Send :size="12" aria-hidden="true" />
            提问
          </button>
        </form>
      </div>

      <div v-if="expanded" class="mt-2 border-t border-[#ECE8E0] pt-2.5">
        <p
          class="mb-2 line-clamp-2 border-l-2 pl-2.5 font-serif text-[11px] leading-4 text-[#6F6C65]"
          :style="{ borderLeftColor: highlightAccent(selectedColor) }"
        >
          {{ quotePreview }}
        </p>
        <textarea
          ref="noteInput"
          v-model="noteContent"
          :disabled="saving"
          rows="3"
          maxlength="10000"
          class="focus-ring block w-full resize-none rounded-lg border border-[#E5E2DC] bg-white/80 p-2.5 text-xs leading-5 outline-none placeholder:text-[#9A968F]"
          placeholder="写下你的想法（Ctrl / ⌘ + Enter 保存）"
          @keydown="handleNoteKeydown"
        />
        <div class="mt-2 flex items-center justify-between gap-3">
          <p v-if="errorMessage" role="alert" class="text-[10px] text-[#8B4940]">{{ errorMessage }}</p>
          <span v-else class="inline-flex items-center gap-1.5 text-[10px] text-[#8C8881]">
            <span class="size-2 rounded-full" :style="{ backgroundColor: highlightAccent(selectedColor) }" />
            {{ HIGHLIGHT_OPTIONS.find((item) => item.value === selectedColor)?.label }}
          </span>
          <button type="button" class="focus-ring inline-flex h-8 items-center gap-1.5 rounded-lg bg-[#1A1918] px-3 text-xs text-white transition-opacity disabled:opacity-60" :disabled="saving" @click="saveSelected">
            <StickyNote :size="13" aria-hidden="true" />
            {{ saving ? '保存中' : '保存' }}
          </button>
        </div>
      </div>
    </div>
  </div>
</template>
