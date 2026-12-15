<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ArrowLeft, BookOpen, MessageSquareText, X } from 'lucide-vue-next'

import type { ParseJobStatus } from '@/features/book/types'
import ChapterReviewPanel from '@/features/reader/components/ChapterReviewPanel.vue'
import type { SelectionAskRequest } from '@/features/reader/components/HighlightPopover.vue'
import type { ReadingSource } from '@/features/reader/readingBrief'
import { briefPosition, type ReadingBrief, type SourcePreview } from '@/features/reader/readingBrief'

import BookChatPanel from './BookChatPanel.vue'

const props = defineProps<{
  bookId: number
  spineIndex: number
  chapterTitle: string
  parseStatus: ParseJobStatus | null
  parseRetrying?: boolean
  chapterFraction?: number
  pageAnchorExcerpt?: string
  selectionAsk?: SelectionAskRequest | null
  brief?: ReadingBrief | null
  preview?: SourcePreview | null
  night?: boolean
}>()
const emit = defineEmits<{
  expand: []
  preview: [source: ReadingSource]
  return: []
  close: []
  jump: [spineIndex: number]
  consumeSelectionAsk: []
  retryParse: []
}>()

const dialog = ref<HTMLDialogElement>()
let originControl: HTMLElement | null = null
let scrollTop = 0
watch(() => !!props.preview, async inspecting => {
  const pane = dialog.value?.querySelector<HTMLElement>('[data-chat-scroll]')
  if (inspecting) {
    originControl = document.activeElement instanceof HTMLElement ? document.activeElement : null
    scrollTop = pane?.scrollTop ?? 0
  } else {
    await nextTick()
    if (pane) pane.scrollTop = scrollTop
    originControl?.focus({ preventScroll: true })
    originControl = null
  }
})
const activeTab = ref<'chat' | 'review'>('chat')
const linking = ref(false)
const viewport = ref({ width: window.innerWidth, height: window.innerHeight })
function measure() {
  viewport.value = { width: window.innerWidth, height: window.innerHeight }
}
const position = computed(() => props.brief && !props.preview
  ? briefPosition(props.brief, viewport.value.width, viewport.value.height) : undefined)

function dismiss() {
  if (!props.preview || props.preview.returnFailed) emit('close')
  else if (!props.preview.busy) emit('return')
}
async function expand() {
  emit('expand')
  await nextTick()
  const panel = dialog.value?.querySelector('#book-chat-panel')
  panel?.querySelector('textarea')?.focus()
}

watch(
  () => props.selectionAsk,
  (incoming) => {
    if (incoming) activeTab.value = 'chat'
  },
  { immediate: true },
)

onMounted(() => {
  window.addEventListener('resize', measure)
  dialog.value?.showModal()
})
onBeforeUnmount(() => {
  window.removeEventListener('resize', measure)
  dialog.value?.close()
})
</script>

<template>
  <dialog
    ref="dialog"
    :aria-labelledby="preview ? undefined : 'companion-heading'"
    :aria-label="preview ? '原文位置' : undefined"
    :class="brief || preview ? ['reader-brief', { night, inspecting: preview }] : 'fixed inset-y-0 right-0 left-auto m-0 h-dvh max-h-dvh w-full max-w-[520px] border-l border-[#E5E2DC] bg-[#FCFBF9] text-[#1A1918] backdrop:bg-[#1A1918]/20'"
    :style="position"
    @cancel.prevent="dismiss"
    @click.self="dismiss"
  >
    <button v-if="preview" type="button" class="focus-ring flex w-full items-center gap-3 px-4 py-3 text-sm"
      :disabled="preview.busy" @click="emit('return')">
      <ArrowLeft :size="16" class="shrink-0" /><span class="shrink-0">返回阅读位置</span>
      <span class="min-w-0 truncate border-l border-current/20 pl-3 text-xs opacity-70">{{ preview.label }}</span>
    </button>
    <button v-if="preview?.returnFailed" type="button" class="focus-ring w-full pb-3 text-xs" @click="emit('close')">留在此处</button>
    <div v-show="!preview" class="flex min-h-0 flex-col" :class="brief ? 'max-h-[inherit]' : 'h-full'">
      <header v-if="!brief" class="flex shrink-0 items-center justify-between gap-3 border-b border-[#E5E2DC] px-5 py-4">
        <div class="min-w-0">
          <h2 id="companion-heading" class="font-serif text-2xl">伴读助手<span class="ml-2 align-middle font-sans text-[11px] text-[#8C8881]">{{ linking ? '书架对话' : '本书模式' }}</span></h2>
          <p class="mt-1 truncate text-xs text-[#7A7770]">{{ chapterTitle || '当前章节' }}</p>
        </div>
        <button type="button" class="focus-ring grid size-9 shrink-0 place-items-center" aria-label="关闭伴读助手" @click="emit('close')">
          <X :size="18" aria-hidden="true" />
        </button>
      </header>

      <div v-if="!brief && !linking" class="grid shrink-0 grid-cols-2 border-b border-[#E5E2DC]" role="tablist" aria-label="伴读助手功能">
        <button
          type="button"
          role="tab"
          aria-controls="book-chat-panel"
          class="focus-ring relative flex items-center justify-center gap-2 py-3 text-xs text-[#8C8881] aria-selected:text-[#1A1918]"
          :aria-selected="activeTab === 'chat'"
          @click="activeTab = 'chat'"
        >
          <MessageSquareText :size="14" aria-hidden="true" />
          书籍对话
          <span v-if="activeTab === 'chat'" class="absolute inset-x-5 bottom-0 h-px bg-[#1A1918]" aria-hidden="true" />
        </button>
        <button
          type="button"
          role="tab"
          aria-controls="chapter-review-panel"
          class="focus-ring relative flex items-center justify-center gap-2 py-3 text-xs text-[#8C8881] aria-selected:text-[#1A1918]"
          :aria-selected="activeTab === 'review'"
          @click="activeTab = 'review'"
        >
          <BookOpen :size="14" aria-hidden="true" />
          本章回顾
          <span v-if="activeTab === 'review'" class="absolute inset-x-5 bottom-0 h-px bg-[#1A1918]" aria-hidden="true" />
        </button>
      </div>

      <div id="book-chat-panel" v-show="activeTab === 'chat'" class="flex min-h-0 flex-1 flex-col" :role="brief || linking ? undefined : 'tabpanel'">
        <BookChatPanel
          @link-mode="linking = $event"
          :brief="brief"
          @close="dismiss"
          @expand="expand"
          @preview="emit('preview', $event)"
          :book-id="bookId"
          :spine-index="spineIndex"
          :chapter-fraction="chapterFraction"
          :page-anchor-excerpt="pageAnchorExcerpt"
          :selection-ask="selectionAsk"
          :parse-status="parseStatus"
          :parse-retrying="parseRetrying"
          @consume-selection-ask="emit('consumeSelectionAsk')"
          @retry-parse="emit('retryParse')"
        />
      </div>
      <div v-if="!brief" id="chapter-review-panel" v-show="activeTab === 'review'" class="flex min-h-0 flex-1 flex-col" role="tabpanel">
        <ChapterReviewPanel
          :book-id="bookId"
          :spine-index="spineIndex"
          :chapter-title="chapterTitle"
          :parse-status="parseStatus"
          @jump="emit('jump', spineIndex)"
        />
      </div>
    </div>
  </dialog>
</template>

<style scoped>
.reader-brief {
  --paper: #fffefa;
  --ink: #262724;
  --accent: #49715f;
  position: fixed;
  inset: auto;
  margin: 0;
  max-width: calc(100vw - 24px);
  overflow: hidden;
  color: var(--ink);
  background: var(--paper);
  border: 1px solid color-mix(in srgb, var(--ink) 14%, transparent);
  border-radius: 8px;
  box-shadow: 0 12px 42px rgb(26 25 24 / 15%), 0 2px 6px rgb(26 25 24 / 5%);
}
.reader-brief.night {
  --paper: #252628;
  --ink: #eeeae2;
  --accent: #9acab2;
}
.reader-brief::backdrop { background: rgb(26 25 24 / 4%); }
.reader-brief.inspecting {
  bottom: 16px;
  left: 50%;
  transform: translateX(-50%);
  width: max-content;
}
.reader-brief.inspecting::backdrop { background: transparent; }
</style>
