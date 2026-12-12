<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { BookOpen, MessageSquareText, X } from 'lucide-vue-next'

import type { ParseJobStatus } from '@/features/book/types'
import ChapterReviewPanel from '@/features/reader/components/ChapterReviewPanel.vue'
import type { SelectionAskRequest } from '@/features/reader/components/HighlightPopover.vue'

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
}>()
const emit = defineEmits<{
  close: []
  jump: [spineIndex: number]
  jumpCfi: [cfi: string]
  consumeSelectionAsk: []
  retryParse: []
}>()

const dialog = ref<HTMLDialogElement>()
const activeTab = ref<'chat' | 'review'>('chat')

watch(
  () => props.selectionAsk,
  (incoming) => {
    if (incoming) activeTab.value = 'chat'
  },
  { immediate: true },
)

onMounted(() => dialog.value?.showModal())
onBeforeUnmount(() => dialog.value?.close())
</script>

<template>
  <dialog
    ref="dialog"
    aria-labelledby="companion-heading"
    class="fixed inset-y-0 right-0 left-auto m-0 h-dvh max-h-dvh w-full max-w-[520px] border-l border-[#E5E2DC] bg-[#FCFBF9] text-[#1A1918] backdrop:bg-[#1A1918]/20"
    @cancel.prevent="emit('close')"
    @click.self="emit('close')"
  >
    <div class="flex h-full min-h-0 flex-col">
      <header class="flex shrink-0 items-center justify-between gap-3 border-b border-[#E5E2DC] px-5 py-4">
        <div class="min-w-0">
          <h2 id="companion-heading" class="font-serif text-2xl">伴读助手<span class="ml-2 align-middle font-sans text-[11px] text-[#8C8881]">本书模式</span></h2>
          <p class="mt-1 truncate text-xs text-[#7A7770]">{{ chapterTitle || '当前章节' }}</p>
        </div>
        <button type="button" class="focus-ring grid size-9 shrink-0 place-items-center" aria-label="关闭伴读助手" @click="emit('close')">
          <X :size="18" aria-hidden="true" />
        </button>
      </header>

      <div class="grid shrink-0 grid-cols-2 border-b border-[#E5E2DC]" role="tablist" aria-label="伴读助手功能">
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

      <div id="book-chat-panel" v-show="activeTab === 'chat'" class="flex min-h-0 flex-1 flex-col" role="tabpanel">
        <BookChatPanel
          :book-id="bookId"
          :spine-index="spineIndex"
          :chapter-fraction="chapterFraction"
          :page-anchor-excerpt="pageAnchorExcerpt"
          :selection-ask="selectionAsk"
          :parse-status="parseStatus"
          :parse-retrying="parseRetrying"
          @jump="emit('jump', $event)"
          @jump-cfi="emit('jumpCfi', $event)"
          @consume-selection-ask="emit('consumeSelectionAsk')"
          @retry-parse="emit('retryParse')"
        />
      </div>
      <div id="chapter-review-panel" v-show="activeTab === 'review'" class="flex min-h-0 flex-1 flex-col" role="tabpanel">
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
