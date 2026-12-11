<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { MessageSquareText, Send, Sparkles, StickyNote } from 'lucide-vue-next'

import { ApiError } from '@/shared/api/api-error'

import type { HighlightColor, SelectionEvent } from '../engine/EpubEngine'
import { createNote, type BookNote } from '@/features/note/noteApi'
import { HIGHLIGHT_OPTIONS } from '@/features/note/highlightOptions'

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
const expanded = ref(false)
const askExpanded = ref(false)
const askQuestion = ref('')
const selectedColor = ref<HighlightColor>('YELLOW')
const noteContent = ref('')
const saving = ref(false)
const errorMessage = ref('')
const viewport = ref({ width: window.innerWidth, height: window.innerHeight })

const width = computed(() => (expanded.value || askExpanded.value) ? 352 : 344)
const estimatedHeight = computed(() => expanded.value ? 214 : askExpanded.value ? 156 : 52)
const position = computed(() => {
  const margin = 12
  const center = props.selection.x + props.selection.width / 2
  const left = Math.min(
    viewport.value.width - width.value - margin,
    Math.max(margin, center - width.value / 2),
  )
  const above = props.selection.y - estimatedHeight.value - 10
  const top = above >= margin
    ? above
    : Math.min(
        viewport.value.height - estimatedHeight.value - margin,
        props.selection.y + props.selection.height + 10,
      )
  return { left: `${left}px`, top: `${Math.max(margin, top)}px`, width: `${width.value}px` }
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

function close(): void {
  emit('close')
}

async function selectColor(color: HighlightColor): Promise<void> {
  selectedColor.value = color
  if (!expanded.value) await save(color, undefined)
}

async function openEditor(): Promise<void> {
  askExpanded.value = false
  expanded.value = true
}

function toggleAskPanel(): void {
  expanded.value = false
  askExpanded.value = !askExpanded.value
}

function shortSelectionLabel(): string {
  const normalized = props.selection.quoteText.replace(/\s+/g, ' ').trim()
  return normalized.length > 24 ? `${normalized.slice(0, 24)}…` : normalized
}

function triggerQuickAsk(intentHint: 'WHO_IS_THIS' | 'EXPLAIN_SELECTION' | 'TRACE_EARLIER'): void {
  const label = shortSelectionLabel()
  const questionByIntent: Record<typeof intentHint, string> = {
    WHO_IS_THIS: `「${label}」是谁（或指什么）？请仅依据我已读到的前文回答，不要剧透后续情节。`,
    EXPLAIN_SELECTION: `请结合前后文，解释「${label}」这段话的含义及其在当前章节中的作用。`,
    TRACE_EARLIER: `这段内容与我前面读过的章节或笔记有什么呼应或线索？请勿剧透未读部分。`,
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
  emit('ask', {
    selection: props.selection,
    question: trimmed,
    intentHint: 'SELECTION_QA',
    autoSend: true,
  })
  emit('close')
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
    emit('created', note)
    emit('close')
  } catch (error) {
    errorMessage.value = error instanceof ApiError ? error.message : '保存失败，请稍后重试'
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
  document.removeEventListener('pointerdown', onDocumentPointerDown)
  document.removeEventListener('keydown', onDocumentKeydown)
  window.removeEventListener('resize', onResize)
})
</script>

<template>
  <div ref="root" class="fixed z-50" :style="position" role="dialog" aria-label="划线与批注">
    <div class="rounded border border-[#D8D4CC] bg-[#FCFBF9] p-2 text-[#1A1918] shadow-[0_8px_24px_rgba(26,25,24,0.08)]">
      <div class="flex items-center gap-1">
        <button
          v-for="color in HIGHLIGHT_OPTIONS"
          :key="color.value"
          type="button"
          class="focus-ring grid size-8 place-items-center rounded-full hover:bg-[#F3F1EC]"
          :aria-label="`${color.label}高亮`"
          :title="color.label"
          :aria-pressed="selectedColor === color.value"
          :disabled="saving"
          @click="selectColor(color.value)"
        >
          <span class="size-4 rounded-full border border-black/10" :style="{ backgroundColor: color.swatch }" />
        </button>
        <span class="mx-0.5 h-5 w-px bg-[#E5E2DC]" aria-hidden="true" />
        <button type="button" class="focus-ring flex h-8 items-center gap-1 rounded px-2 text-xs hover:bg-[#F3F1EC]" :aria-expanded="expanded" @click="openEditor">
          <MessageSquareText :size="14" aria-hidden="true" />
          批注
        </button>
        <button
          type="button"
          class="focus-ring flex h-8 items-center gap-1 rounded px-2 text-xs text-[#7A5A2E] hover:bg-[#F3EBDD]"
          data-testid="highlight-ask-trigger"
          @click="toggleAskPanel"
        >
          <Sparkles :size="13" aria-hidden="true" />
          问伴读
        </button>
      </div>

      <div v-if="askExpanded" class="mt-2 border-t border-[#E5E2DC] pt-2" data-testid="highlight-ask-panel">
        <div class="flex flex-wrap gap-1.5">
          <button
            type="button"
            class="focus-ring rounded-full border border-[#E8D9BF] bg-[#FBF6EC] px-2.5 py-1 text-[11px] text-[#7A5A2E] hover:border-[#B8894A]"
            data-testid="highlight-ask-who"
            @click="triggerQuickAsk('WHO_IS_THIS')"
          >
            这是谁？
          </button>
          <button
            type="button"
            class="focus-ring rounded-full border border-[#E8D9BF] bg-[#FBF6EC] px-2.5 py-1 text-[11px] text-[#7A5A2E] hover:border-[#B8894A]"
            data-testid="highlight-ask-explain"
            @click="triggerQuickAsk('EXPLAIN_SELECTION')"
          >
            解释这段
          </button>
          <button
            type="button"
            class="focus-ring rounded-full border border-[#E8D9BF] bg-[#FBF6EC] px-2.5 py-1 text-[11px] text-[#7A5A2E] hover:border-[#B8894A]"
            data-testid="highlight-ask-trace"
            @click="triggerQuickAsk('TRACE_EARLIER')"
          >
            联查前文
          </button>
        </div>
        <form class="mt-2 flex items-center gap-1.5" @submit.prevent="submitCustomAsk">
          <input
            v-model="askQuestion"
            type="text"
            maxlength="400"
            aria-label="围绕选中片段向伴读提问"
            placeholder="围绕这段话自由提问…"
            class="focus-ring h-8 min-w-0 flex-1 rounded border border-[#E5E2DC] bg-transparent px-2.5 text-xs placeholder:text-[#9A968F]"
          />
          <button
            type="submit"
            class="focus-ring inline-flex h-8 shrink-0 items-center gap-1 rounded bg-[#1A1918] px-2.5 text-xs text-white disabled:opacity-40"
            :disabled="!askQuestion.trim()"
          >
            <Send :size="12" aria-hidden="true" />
            提问
          </button>
        </form>
      </div>

      <div v-if="expanded" class="mt-2 border-t border-[#E5E2DC] pt-2">
        <textarea
          v-model="noteContent"
          rows="3"
          maxlength="10000"
          class="focus-ring block w-full resize-none rounded border border-[#E5E2DC] bg-transparent p-2.5 text-xs leading-5 outline-none placeholder:text-[#9A968F]"
          placeholder="写下你的想法"
        />
        <div class="mt-2 flex items-center justify-between gap-3">
          <p v-if="errorMessage" role="alert" class="text-[10px] text-[#8B4940]">{{ errorMessage }}</p>
          <span v-else class="text-[10px] text-[#8C8881]">{{ HIGHLIGHT_OPTIONS.find((item) => item.value === selectedColor)?.label }}</span>
          <button type="button" class="focus-ring inline-flex h-8 items-center gap-1.5 rounded bg-[#1A1918] px-3 text-xs text-white disabled:opacity-60" :disabled="saving" @click="saveSelected">
            <StickyNote :size="13" aria-hidden="true" />
            {{ saving ? '保存中' : '保存' }}
          </button>
        </div>
      </div>
    </div>
  </div>
</template>
