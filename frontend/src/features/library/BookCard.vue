<script setup lang="ts">
import { computed } from 'vue'
import { BookOpen, RefreshCw, Trash2 } from 'lucide-vue-next'
import { RouterLink } from 'vue-router'

import type { Book, BookDetailState, ParseStatus, ReadingStatus } from './types'

const props = defineProps<{
  book: Book
  detail?: BookDetailState
  retrying?: boolean
  updatingStatus?: boolean
}>()

const emit = defineEmits<{
  delete: [book: Book]
  retry: [book: Book]
  'update-status': [book: Book, status: ReadingStatus]
}>()

const palettes = [
  { background: '#244c3e', foreground: '#f6f0df', accent: '#d8a36c' },
  { background: '#9f4d2f', foreground: '#fff7ed', accent: '#f0ca8d' },
  { background: '#6d6031', foreground: '#fff9e8', accent: '#d8e4b2' },
  { background: '#3d4652', foreground: '#f8f4eb', accent: '#b8cbd2' },
  { background: '#70474a', foreground: '#fff6f2', accent: '#dec2b1' },
]

const palette = computed(() => palettes[props.book.id % palettes.length]!)
const initial = computed(() => props.book.title.trim().slice(0, 1).toUpperCase() || '书')
const progress = computed(() => Number(props.detail?.progress?.progressPercent ?? 0))
const parseStatus = computed<ParseStatus | null>(() => props.detail?.parse?.status ?? null)
const parseLabel = computed(() => {
  const labels: Record<ParseStatus, string> = {
    PENDING: '排队中',
    PARSING: '解析中',
    INDEXING: '建立索引',
    READY: 'AI 就绪',
    FAILED: '解析失败',
  }
  return parseStatus.value ? labels[parseStatus.value] : ''
})
const parseTone = computed(() => {
  if (parseStatus.value === 'FAILED') {
    return 'bg-[#f5dfdf] text-[#8b3434]'
  }
  if (parseStatus.value === 'READY') {
    return 'bg-sage-100 text-sage-600'
  }
  if (parseStatus.value === 'PENDING') {
    return 'bg-warning-100 text-[#7b652d]'
  }
  return 'bg-paper-200 text-ink-600'
})
const readingStatus = computed(() => {
  const labels: Record<ReadingStatus, string> = {
    UNREAD: '未读',
    READING: '在读',
    FINISHED: '已读',
  }
  return labels[props.book.status]
})
</script>

<template>
  <article class="group flex min-h-[350px] flex-col overflow-hidden rounded-2xl border border-ink-950/9 bg-paper-50 transition hover:-translate-y-0.5 hover:border-ink-950/18 hover:shadow-[0_18px_45px_rgba(24,34,29,0.08)]">
    <div
      class="relative min-h-[190px] overflow-hidden p-5"
      :style="{ backgroundColor: palette.background, color: palette.foreground }"
    >
      <div class="absolute bottom-0 right-7 top-0 w-px opacity-30" :style="{ backgroundColor: palette.accent }" />
      <div class="absolute bottom-5 right-5 font-serif text-[72px] leading-none opacity-15" :style="{ color: palette.accent }">
        {{ initial }}
      </div>
      <div class="relative flex h-full flex-col">
        <span class="text-[10px] font-semibold uppercase tracking-[0.22em] opacity-70">Private edition</span>
        <h2 class="mt-3 max-w-[82%] font-serif text-[24px] font-semibold leading-[1.25] tracking-[-0.02em]">
          {{ book.title }}
        </h2>
        <p class="mt-auto max-w-[88%] truncate text-[11px] tracking-[0.04em] opacity-60">{{ book.fileName }}</p>
      </div>
    </div>

    <div class="flex flex-1 flex-col p-4">
      <div class="flex flex-wrap items-center gap-2">
        <label class="relative">
          <span class="sr-only">书籍阅读状态</span>
          <select
            :value="book.status"
            :disabled="updatingStatus"
            class="focus-ring appearance-none rounded-full bg-paper-200 py-1.5 pl-2.5 pr-7 text-[11px] font-semibold text-ink-800 outline-none"
            @change="emit('update-status', book, ($event.target as HTMLSelectElement).value as ReadingStatus)"
          >
            <option value="UNREAD">未读</option>
            <option value="READING">在读</option>
            <option value="FINISHED">已读</option>
          </select>
          <span class="pointer-events-none absolute right-2 top-1/2 -translate-y-1/2 text-[9px] text-ink-600">▾</span>
        </label>

        <span
          v-if="parseStatus"
          class="rounded-full px-2.5 py-1.5 text-[11px] font-semibold"
          :class="parseTone"
          :title="detail?.parse?.errorMessage || parseLabel"
        >
          {{ parseLabel }}
        </span>
      </div>

      <div class="mt-5">
        <div class="flex items-center justify-between text-[11px] text-ink-600">
          <span>{{ progress > 0 ? `${Math.round(progress)}%` : readingStatus }}</span>
          <span>{{ detail?.progress ? '上次阅读' : '尚未开始' }}</span>
        </div>
        <div class="mt-2 h-1.5 overflow-hidden rounded-full bg-paper-200">
          <div class="h-full rounded-full bg-sage-600 transition-[width]" :style="{ width: `${Math.min(progress, 100)}%` }" />
        </div>
      </div>

      <div class="mt-auto flex items-center gap-2 pt-5">
        <RouterLink
          :to="{ name: 'reader', params: { bookId: book.id } }"
          class="focus-ring inline-flex flex-1 items-center justify-center gap-2 rounded-lg bg-ink-950 px-3 py-2.5 text-xs font-semibold text-paper-50 transition hover:bg-ink-800"
        >
          <BookOpen :size="15" />
          打开
        </RouterLink>
        <button
          v-if="parseStatus === 'FAILED'"
          type="button"
          :disabled="retrying"
          class="focus-ring grid size-9 place-items-center rounded-lg border border-ink-950/10 text-ink-600 hover:bg-paper-200 disabled:opacity-50"
          title="重试解析"
          @click="emit('retry', book)"
        >
          <RefreshCw :size="15" :class="{ 'animate-spin': retrying }" />
        </button>
        <button
          type="button"
          class="focus-ring grid size-9 place-items-center rounded-lg border border-ink-950/10 text-ink-600 hover:border-[#9f3f3f]/25 hover:bg-danger-100 hover:text-[#8b3434]"
          title="删除书籍"
          @click="emit('delete', book)"
        >
          <Trash2 :size="15" />
        </button>
      </div>
    </div>
  </article>
</template>
