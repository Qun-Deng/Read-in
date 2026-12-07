<script setup lang="ts">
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

withDefaults(defineProps<{
  note: NoteCardNote
  /** Hide the chapter label when the surrounding list is already grouped by chapter. */
  showChapter?: boolean
}>(), {
  showChapter: true,
})
</script>

<template>
  <article
    class="relative flex flex-col rounded border border-[#E5E2DC] bg-[#FCFBF9] p-4"
    :style="{ borderLeftColor: highlightSwatch(note.color), borderLeftWidth: '2px' }"
  >
    <div v-if="showChapter || $slots.actions" class="flex items-start justify-between gap-4">
      <span class="truncate pt-1 text-[10px] tracking-[0.12em] text-[#8C8881]">{{ showChapter ? (note.chapterTitle || '未知章节') : '' }}</span>
      <div class="-mr-1.5 -mt-1 flex shrink-0 items-center">
        <slot name="actions" />
      </div>
    </div>
    <blockquote class="line-clamp-4 font-serif text-[15px] leading-[1.75] text-[#2C2A28]" :class="{ 'mt-2': showChapter || $slots.actions }">{{ note.quoteText }}</blockquote>
    <p v-if="note.noteContent" class="mt-2 line-clamp-3 text-xs leading-5 text-[#7A7770]">{{ note.noteContent }}</p>
    <div class="mt-auto pt-3">
      <div class="flex items-end justify-between gap-4 border-t border-[#E5E2DC] pt-2.5">
        <div class="min-w-0">
          <p v-if="note.bookTitle" class="truncate text-[10px] text-[#7A7770]">《{{ note.bookTitle }}》</p>
          <time class="block text-[10px] text-[#9A968F]" :class="{ 'mt-1': note.bookTitle }" :datetime="note.createdAt">{{ formatNoteDate(note.createdAt) }}</time>
        </div>
        <RouterLink
          :to="{ name: 'reader', params: { bookId: note.bookId }, query: { cfi: note.cfiRange } }"
          class="focus-ring shrink-0 text-xs text-[#5F5C56] underline underline-offset-4 hover:text-[#1A1918]"
        >
          查看原文
        </RouterLink>
      </div>
    </div>
  </article>
</template>
