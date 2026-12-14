<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ArrowLeft, Bookmark, ChevronLeft, ChevronRight, ListTree, Maximize, Minus, Plus, Search, Settings2, Sparkles } from 'lucide-vue-next'

import type { ReaderTheme, RelocateEvent } from '../engine/EpubEngine'
import { READER_THEME_OPTIONS } from '../readerThemes'

const props = defineProps<{
  backLabel?: string
  canGoBack?: boolean
  canGoForward?: boolean
  bookmarked?: boolean
  lineHeight?: number
  pageWidth?: number
  bookTitle: string
  percentage: number
  location?: RelocateEvent | null
  fontPx: number
  theme: ReaderTheme
  canCompanion: boolean
}>()

const emit = defineEmits<{
  back: []
  'open-toc': []
  search: []
  bookmark: []
  focus: []
  'update:lineHeight': [value: number]
  'update:pageWidth': [value: number]
  history: [direction: -1 | 1]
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
    class="relative z-30 flex h-14 shrink-0 items-center justify-between border-b px-4"
    :class="theme === 'night' ? 'border-[#2C2A28] bg-[#18181B] text-[#E8E4DB]' : 'border-[#E5E2DC] bg-[#FCFBF9] text-[#1A1918]'"
  >
    <div class="flex min-w-0 items-center gap-2 [&>button]:shrink-0">
      <button type="button" class="focus-ring grid size-9 place-items-center rounded hover:bg-black/5" :aria-label="backLabel ?? '返回书架'" :title="backLabel ?? '返回书架'" @click="emit('back')">
        <ArrowLeft :size="18" aria-hidden="true" />
      </button>
      <button type="button" class="focus-ring grid size-9 place-items-center rounded hover:bg-black/5" aria-label="目录" @click="emit('open-toc')">
        <ListTree :size="17" aria-hidden="true" />
      </button>
      <button type="button" class="focus-ring grid size-9 place-items-center rounded hover:bg-black/5 disabled:opacity-40" :disabled="!location" aria-label="书内搜索" title="书内搜索 (Ctrl+F)" @click="emit('search')">
        <Search :size="17" aria-hidden="true" />
      </button>
      <template v-if="canGoBack || canGoForward">
        <button type="button" aria-label="返回上一阅读位置" title="返回上一阅读位置" class="focus-ring grid size-8 place-items-center disabled:opacity-35" :disabled="!canGoBack" @click="emit('history', -1)"><ChevronLeft :size="17" /></button>
        <button type="button" aria-label="前往下一阅读位置" title="前往下一阅读位置" class="focus-ring grid size-8 place-items-center disabled:opacity-35" :disabled="!canGoForward" @click="emit('history', 1)"><ChevronRight :size="17" /></button>
      </template>
      <h1 class="ml-1 truncate font-serif text-[19px] leading-tight">{{ bookTitle }}</h1>
    </div>

    <div class="flex shrink-0 items-center gap-3 pl-2">
      <span v-if="chapterPages && location?.totalPages" class="text-xs tabular-nums opacity-70">{{ chapterPages }}</span>
      <span
        class="whitespace-nowrap text-right text-[11px] tabular-nums opacity-65 min-w-[144px]"
        :title="chapterPages"
        aria-label="阅读进度"
      >{{ progressLabel }}</span>
      <button type="button" class="focus-ring grid size-8 place-items-center rounded hover:bg-black/5 disabled:opacity-40" :disabled="!location"
        :aria-label="bookmarked ? '移除书签' : '添加书签'" :title="bookmarked ? '移除书签' : '添加书签'" :aria-pressed="bookmarked" @click="emit('bookmark')">
        <Bookmark :size="17" :fill="bookmarked ? 'currentColor' : 'none'" />
      </button>
      <button type="button" class="focus-ring grid size-8 place-items-center rounded hover:bg-black/5 disabled:opacity-40" :disabled="!location"
        aria-label="专注阅读" title="专注阅读" @click="emit('focus')"><Maximize :size="16" /></button>

      <button type="button" :disabled="!canCompanion" aria-haspopup="dialog" class="focus-ring inline-flex items-center justify-center gap-1.5 rounded text-[11px] disabled:opacity-50 h-8 border border-current/15 px-2.5" @click="emit('ai-companion')">
        <Sparkles :size="14" aria-hidden="true" />
        <span>伴读助手</span>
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
          <label class="mt-4 flex flex-wrap items-center justify-between gap-y-2 text-xs">
            行距<span class="tabular-nums">{{ (lineHeight ?? 1.9).toFixed(1) }}</span>
            <input aria-label="行距" class="w-full accent-[#365F50]" type="range" min="1.4" max="2.4" step="0.1"
              :value="lineHeight ?? 1.9" @change="emit('update:lineHeight', ($event.target as HTMLInputElement).valueAsNumber)" />
          </label>
          <label class="mt-4 flex flex-wrap items-center justify-between gap-y-2 text-xs">
            正文宽度<span class="tabular-nums">{{ pageWidth ?? 860 }}px</span>
            <input aria-label="正文宽度" class="w-full accent-[#365F50]" type="range" min="600" max="940" step="20"
              :value="pageWidth ?? 860" @change="emit('update:pageWidth', ($event.target as HTMLInputElement).valueAsNumber)" />
          </label>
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
