<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ArrowLeft, ListTree, Minus, Plus, Settings2, Sparkles } from 'lucide-vue-next'

import type { ParseJobStatus } from '@/features/book/types'

import type { ReaderTheme, RelocateEvent } from '../engine/EpubEngine'
import { READER_THEME_OPTIONS } from '../readerThemes'

const props = defineProps<{
  bookTitle: string
  percentage: number
  location?: RelocateEvent | null
  fontPx: number
  theme: ReaderTheme
  parseStatus: ParseJobStatus | null
  canCompanion: boolean
}>()

const emit = defineEmits<{
  back: []
  'open-toc': []
  'font-size-change': [value: number]
  'theme-change': [value: ReaderTheme]
  'ai-companion': []
}>()

const settingsOpen = ref(false)
const settingsRoot = ref<HTMLElement | null>(null)

const themeOptions = READER_THEME_OPTIONS
const chapterPages = computed(() => {
  const { chapterPage, chapterTotalPages } = props.location ?? {}
  return chapterPage && chapterTotalPages ? `本章 ${chapterPage} / ${chapterTotalPages} 页` : undefined
})
const progressLabel = computed(() => {
  const { page, totalPages } = props.location ?? {}
  const pages = page && totalPages ? `第 ${page} / ${totalPages} 页` : chapterPages.value
  const percent = `${Math.round(props.percentage * 10) / 10}%`
  return pages ? `${pages} · ${percent}` : percent
})

const parseLabel = {
  PENDING: 'AI 解析中',
  PARSING: 'AI 解析中',
  INDEXING: 'AI 解析中',
  READY: 'AI 已就绪',
  FAILED: '解析失败',
} as const

function onDocumentPointerDown(event: PointerEvent): void {
  if (!settingsRoot.value?.contains(event.target as Node)) settingsOpen.value = false
}

function onDocumentKeydown(event: KeyboardEvent): void {
  if (event.key !== 'Escape' || !settingsOpen.value) return
  settingsOpen.value = false
}

watch(settingsOpen, (open) => {
  document.removeEventListener('pointerdown', onDocumentPointerDown)
  document.removeEventListener('keydown', onDocumentKeydown)
  if (open) {
    document.addEventListener('pointerdown', onDocumentPointerDown)
    document.addEventListener('keydown', onDocumentKeydown)
  }
})

onBeforeUnmount(() => {
  document.removeEventListener('pointerdown', onDocumentPointerDown)
  document.removeEventListener('keydown', onDocumentKeydown)
})

function changeFont(delta: number): void {
  emit('font-size-change', Math.min(22, Math.max(14, props.fontPx + delta)))
}
</script>

<template>
  <header
    class="relative z-30 flex h-14 shrink-0 items-center justify-between border-b px-2 sm:px-4"
    :class="theme === 'night' ? 'border-[#2C2A28] bg-[#18181B] text-[#E8E4DB]' : 'border-[#E5E2DC] bg-[#FCFBF9] text-[#1A1918]'"
  >
    <div class="flex min-w-0 items-center sm:gap-2 [&>button]:shrink-0">
      <button type="button" class="focus-ring grid size-9 place-items-center rounded hover:bg-black/5" aria-label="返回书架" @click="emit('back')">
        <ArrowLeft :size="18" aria-hidden="true" />
      </button>
      <button type="button" class="focus-ring grid size-9 place-items-center rounded hover:bg-black/5" aria-label="目录" @click="emit('open-toc')">
        <ListTree :size="17" aria-hidden="true" />
      </button>
      <h1 class="ml-1 truncate font-serif text-[19px] leading-tight">{{ bookTitle }}</h1>
    </div>

    <div class="flex shrink-0 items-center gap-1 pl-2 sm:gap-3">
      <span v-if="parseStatus" class="hidden items-center gap-1.5 text-[10px] tracking-[0.08em] md:flex">
        <span
          class="size-1.5 rounded-full"
          :class="parseStatus === 'FAILED' ? 'bg-[#8B4940]' : parseStatus === 'READY' ? 'bg-[#1A1918]' : 'animate-pulse bg-[#8C8881]'"
          aria-hidden="true"
        />
        {{ parseLabel[parseStatus] }}
      </span>

      <span
        class="whitespace-nowrap text-right text-[11px] tabular-nums opacity-65 sm:min-w-[144px]"
        :title="chapterPages"
        aria-label="阅读进度"
      >{{ progressLabel }}</span>

      <button type="button" :disabled="!canCompanion" aria-haspopup="dialog" class="focus-ring inline-flex size-9 items-center justify-center gap-1.5 rounded text-[11px] disabled:opacity-50 sm:h-8 sm:w-auto sm:border sm:border-current/15 sm:px-2.5" @click="emit('ai-companion')">
        <Sparkles :size="14" aria-hidden="true" />
        <span class="sr-only sm:not-sr-only">伴读助手</span>
      </button>

      <div ref="settingsRoot" class="relative">
        <button
          type="button"
          class="focus-ring grid size-9 place-items-center rounded hover:bg-black/5"
          aria-label="字号与主题"
          aria-haspopup="dialog"
          :aria-expanded="settingsOpen"
          @click="settingsOpen = !settingsOpen"
        >
          <Settings2 :size="17" aria-hidden="true" />
        </button>

        <div
          v-if="settingsOpen"
          role="dialog"
          aria-label="字号与主题"
          class="absolute right-0 top-11 z-40 w-64 rounded border border-[#D8D4CC] bg-[#FCFBF9] p-4 text-[#1A1918]"
        >
          <div class="flex items-center justify-between">
            <span class="text-xs">字号</span>
            <div class="flex items-center gap-1">
              <button type="button" class="focus-ring grid size-8 place-items-center rounded border border-[#E5E2DC]" :disabled="fontPx <= 14" aria-label="缩小字号" @click="changeFont(-1)">
                <Minus :size="14" aria-hidden="true" />
              </button>
              <span class="w-12 text-center text-xs tabular-nums">{{ fontPx }}px</span>
              <button type="button" class="focus-ring grid size-8 place-items-center rounded border border-[#E5E2DC]" :disabled="fontPx >= 22" aria-label="放大字号" @click="changeFont(1)">
                <Plus :size="14" aria-hidden="true" />
              </button>
            </div>
          </div>
          <div class="mt-5">
            <span class="text-xs">阅读主题</span>
            <div class="mt-2 grid grid-cols-3 gap-2">
              <button
                v-for="option in themeOptions"
                :key="option.value"
                type="button"
                class="focus-ring border p-2 text-[10px]"
                :class="theme === option.value ? 'border-[#1A1918]' : 'border-[#E5E2DC]'"
                @click="emit('theme-change', option.value)"
              >
                <span class="mx-auto block h-7 border border-black/10" :style="{ backgroundColor: option.color }" />
                <span class="mt-1.5 block">{{ option.label }}</span>
              </button>
            </div>
          </div>
        </div>
      </div>
    </div>
  </header>
</template>
