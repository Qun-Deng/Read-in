<script setup lang="ts">
import { ArrowUpRight, BookOpen } from 'lucide-vue-next'

import type { Book, ReadingStatus } from './types'

defineProps<{ book: Book }>()

const statusLabels: Record<ReadingStatus, string> = {
  UNREAD: '未读',
  READING: '在读',
  FINISHED: '已读',
}

function formatFileSize(bytes: number): string {
  if (bytes < 1024 * 1024) return `${Math.max(1, Math.round(bytes / 1024))} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}
</script>

<template>
  <RouterLink
    :to="{ name: 'reader', params: { bookId: book.id } }"
    class="book-card group flex min-h-[218px] flex-col border border-[#E5E2DC] p-5 text-[#1A1918]"
    :aria-label="`打开《${book.title}》`"
    data-testid="book-link"
  >
    <div class="flex items-start justify-between">
      <BookOpen :size="20" :stroke-width="1.35" class="text-[#7A7770]" aria-hidden="true" />
      <span class="rounded-full border border-[#E5E2DC] px-2.5 py-1 text-[10px] tracking-[0.08em] text-[#7A7770]">
        {{ statusLabels[book.status] }}
      </span>
    </div>

    <div class="mt-9">
      <h2 class="line-clamp-2 font-serif text-[23px] leading-[1.2]">{{ book.title }}</h2>
      <p class="mt-3 truncate text-xs text-[#8C8881]">{{ book.author || '作者未录入' }}</p>
    </div>

    <div class="mt-auto flex items-end justify-between gap-4 pt-7 text-[11px] text-[#8C8881]">
      <span>{{ formatFileSize(book.fileSize) }}</span>
      <ArrowUpRight
        :size="16"
        :stroke-width="1.4"
        class="transition-transform group-hover:-translate-y-0.5 group-hover:translate-x-0.5"
        aria-hidden="true"
      />
    </div>
  </RouterLink>
</template>

<style scoped>
.book-card {
  border-radius: 4px;
  background: #fcfbf9;
  transition:
    border-color 180ms,
    background-color 180ms;
}

.book-card:hover {
  border-color: #b9b5ad;
  background: #f8f6f2;
}
</style>
