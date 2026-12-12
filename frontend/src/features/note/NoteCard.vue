<script setup lang="ts">
import { computed } from 'vue'

import type { HighlightColor } from '@/features/reader/engine/EpubEngine'

import { formatNoteDate } from './formatDate'
import { highlightSwatch } from './highlightOptions'

export interface NoteCardNote {
  id: number
  bookId: number
  cfiRange: string
  chapterTitle: string | null
  quoteText: string
  noteContent: string | null
  color: HighlightColor
  createdAt: string
  bookTitle?: string
}

const props = withDefaults(defineProps<{
  note: NoteCardNote
  /** Hide the chapter label when the surrounding list is already grouped by chapter. */
  showChapter?: boolean
}>(), {
  showChapter: true,
})

/** Plain quote cards keep a uniform height; cards with extra context are allowed to grow. */
const cardHeightClass = computed(() => (
  props.showChapter || props.note.noteContent || props.note.bookTitle ? 'min-h-36' : 'h-36'
))
</script>

<template>
  <article
    class="note-card relative flex flex-col rounded border border-[#E5E2DC] bg-[#FCFBF9] p-3.5"
    :class="cardHeightClass"
    :style="{ borderLeftColor: highlightSwatch(note.color), borderLeftWidth: '2px' }"
  >
    <p v-if="showChapter" class="mb-1.5 truncate text-[10px] tracking-[0.12em] text-[#8C8881]">{{ note.chapterTitle || '未知章节' }}</p>
    <blockquote class="line-clamp-3 font-serif text-[14px] leading-[1.7] text-[#2C2A28]">{{ note.quoteText }}</blockquote>
    <p v-if="note.noteContent" class="mt-1.5 line-clamp-2 text-xs leading-5 text-[#7A7770]">{{ note.noteContent }}</p>
    <div class="mt-auto pt-1.5">
      <div class="flex items-end justify-between gap-4 border-t border-[#E5E2DC] pt-1.5">
        <div class="min-w-0">
          <p v-if="note.bookTitle" class="truncate text-[10px] text-[#7A7770]">《{{ note.bookTitle }}》</p>
          <time class="block text-[10px] text-[#9A968F]" :class="{ 'mt-1': note.bookTitle }" :datetime="note.createdAt">{{ formatNoteDate(note.createdAt) }}</time>
        </div>
        <div class="-mr-1.5 flex shrink-0 items-center gap-1">
          <slot name="actions" />
          <RouterLink
            :to="{ name: 'reader', params: { bookId: note.bookId }, query: { cfi: note.cfiRange } }"
            class="focus-ring ml-1.5 text-xs text-[#5F5C56] underline underline-offset-4 hover:text-[#1A1918]"
          >
            查看原文
          </RouterLink>
        </div>
      </div>
    </div>
  </article>
</template>

<style scoped>
.note-card {
  border-radius: 4px;
  transition:
    border-color 180ms,
    background-color 180ms;
}

.note-card:hover {
  border-color: #b9b5ad;
  background: #f8f6f2;
}
</style>
