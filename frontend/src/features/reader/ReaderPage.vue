<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  ArrowLeft,
  ChevronLeft,
  ChevronRight,
  ListTree,
  LoaderCircle,
  Settings2,
} from 'lucide-vue-next'
import { useQuery } from '@tanstack/vue-query'
import { useRoute, useRouter } from 'vue-router'

import { bookApi } from '@/features/library/book-api'
import { ApiError } from '@/shared/api/api-error'

import { EpubReaderEngine, type ReaderLocation, type ReaderTocItem } from './engine/EpubReaderEngine'
import { useProgressSync } from './hooks/useProgressSync'
import { useReadingTimer } from './hooks/useReadingTimer'
import { readingApi } from './reading-api'
import { useReaderPreferences, type ReaderTheme } from './useReaderPreferences'

const route = useRoute()
const router = useRouter()
const bookId = Number(route.params.bookId)
const viewer = ref<HTMLElement | null>(null)
const engine = ref<EpubReaderEngine | null>(null)
const tocItems = ref<ReaderTocItem[]>([])
const readerReady = ref(false)
const loading = ref(true)
const errorMessage = ref('')
const percentage = ref(0)
const tocOpen = ref(false)
const settingsOpen = ref(false)
const readingActive = ref(false)
let loadGeneration = 0

const {
  theme,
  fontSize,
  isNight,
  setTheme,
  increaseFont,
  decreaseFont,
} = useReaderPreferences()
const progressSync = useProgressSync(bookId)
const readingTimer = useReadingTimer(bookId, readingActive)

const bookQuery = useQuery({
  queryKey: ['book', bookId],
  queryFn: () => bookApi.get(bookId),
  enabled: Number.isFinite(bookId) && bookId > 0,
})

const parseQuery = useQuery({
  queryKey: ['parse-status', bookId],
  queryFn: () => bookApi.parseStatus(bookId),
  enabled: Number.isFinite(bookId) && bookId > 0,
})

const book = computed(() => bookQuery.data.value)
const parseStatus = computed(() => parseQuery.data.value?.status ?? null)
const shellTheme = computed(() => {
  const values = {
    paper: { background: '#f7f3e9', foreground: '#242923', muted: '#6f766f' },
    sage: { background: '#e7eee7', foreground: '#253129', muted: '#66746a' },
    night: { background: '#202521', foreground: '#d8ddd5', muted: '#9ca69e' },
  }
  return values[theme.value]
})
const parseLabel = computed(() => {
  const labels = {
    PENDING: '排队',
    PARSING: '解析',
    INDEXING: '索引',
    READY: 'AI 就绪',
    FAILED: '解析失败',
  }
  return parseStatus.value ? labels[parseStatus.value] : ''
})
const flattenedToc = computed(() => flattenToc(tocItems.value))
const themeOptions: { value: ReaderTheme; label: string; color: string }[] = [
  { value: 'paper', label: '纸张', color: '#f7f3e9' },
  { value: 'sage', label: '青灰', color: '#e7eee7' },
  { value: 'night', label: '夜间', color: '#202521' },
]

watch(
  () => book.value,
  async (value) => {
    if (value) {
      await loadBook(value.id)
    }
  },
  { immediate: true },
)

watch([theme, fontSize], ([nextTheme, nextFont]) => {
  engine.value?.setTheme(nextTheme)
  engine.value?.setFontSize(nextFont)
})

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  readingActive.value = false
  engine.value?.destroy()
})

async function loadBook(id: number): Promise<void> {
  const generation = ++loadGeneration
  loading.value = true
  readerReady.value = false
  readingActive.value = false
  errorMessage.value = ''
  await nextTick()
  if (!viewer.value) {
    return
  }

  try {
    const [data, progress] = await Promise.all([
      bookApi.file(id),
      readingApi.getProgress(id),
    ])
    if (generation !== loadGeneration) {
      return
    }
    const nextEngine = new EpubReaderEngine({
      onRelocated: handleRelocated,
    })
    const toc = await nextEngine.open(viewer.value, data, progress?.cfi)
    if (generation !== loadGeneration) {
      nextEngine.destroy()
      return
    }
    engine.value?.destroy()
    engine.value = nextEngine
    tocItems.value = toc
    percentage.value = Number(progress?.progressPercent ?? 0)
    readerReady.value = true
    loading.value = false
    readingActive.value = true
    nextEngine.setTheme(theme.value)
    nextEngine.setFontSize(fontSize.value)
  } catch (error) {
    if (generation !== loadGeneration) {
      return
    }
    loading.value = false
    errorMessage.value = error instanceof ApiError ? error.message : '无法打开这本书'
  }
}

function handleRelocated(location: ReaderLocation): void {
  percentage.value = location.percentage
  readingTimer.markActivity()
  if (readerReady.value) {
    progressSync.schedule(location.cfi, location.percentage)
  }
}

async function goTo(target: string): Promise<void> {
  tocOpen.value = false
  await engine.value?.goTo(target)
}

async function nextPage(): Promise<void> {
  settingsOpen.value = false
  await engine.value?.next()
}

async function previousPage(): Promise<void> {
  settingsOpen.value = false
  await engine.value?.previous()
}

function onKeydown(event: KeyboardEvent): void {
  const target = event.target as HTMLElement | null
  if (target?.matches('input, select, textarea, button')) {
    return
  }
  if (event.key === 'ArrowRight' || event.key === 'PageDown') {
    event.preventDefault()
    void nextPage()
  } else if (event.key === 'ArrowLeft' || event.key === 'PageUp') {
    event.preventDefault()
    void previousPage()
  } else if (event.key === 'Escape') {
    tocOpen.value = false
    settingsOpen.value = false
  }
}

async function exitReader(): Promise<void> {
  readingActive.value = false
  await Promise.all([
    progressSync.flush(),
    readingTimer.flush(),
  ])
  await router.push({ name: 'library' })
}

function retry(): void {
  if (book.value) {
    void loadBook(book.value.id)
  } else {
    void bookQuery.refetch()
  }
}

function flattenToc(items: ReaderTocItem[], depth = 0): (ReaderTocItem & { depth: number })[] {
  return items.flatMap((item) => [
    { ...item, depth },
    ...flattenToc(item.children, depth + 1),
  ])
}
</script>

<template>
  <main
    class="relative flex h-[100dvh] flex-col overflow-hidden transition-colors"
    :style="{ backgroundColor: shellTheme.background, color: shellTheme.foreground }"
  >
    <header
      class="relative z-30 flex h-16 shrink-0 items-center justify-between border-b px-3 sm:px-5"
      :class="isNight ? 'border-white/10 bg-[#202521]/92' : 'border-ink-950/8 bg-white/72'"
    >
      <div class="flex min-w-0 items-center gap-2 sm:gap-3">
        <button
          type="button"
          class="focus-ring grid size-10 shrink-0 place-items-center rounded-xl hover:bg-black/5"
          aria-label="返回书架"
          @click="exitReader"
        >
          <ArrowLeft :size="20" />
        </button>
        <div class="min-w-0">
          <p class="truncate text-sm font-semibold">{{ book?.title || '阅读器' }}</p>
          <p class="mt-0.5 text-[10px] tracking-[0.08em]" :style="{ color: shellTheme.muted }">
            已读 {{ Math.round(percentage) }}%
          </p>
        </div>
      </div>

      <div class="flex items-center gap-1.5">
        <span
          v-if="parseStatus"
          class="hidden rounded-full px-2.5 py-1.5 text-[10px] font-semibold sm:inline-flex"
          :class="parseStatus === 'FAILED'
            ? 'bg-danger-100 text-[#8b3434]'
            : parseStatus === 'READY'
              ? 'bg-sage-100 text-sage-600'
              : 'bg-black/5'"
        >
          {{ parseLabel }}
        </span>
        <button
          type="button"
          class="focus-ring grid size-10 place-items-center rounded-xl hover:bg-black/5"
          aria-label="目录"
          @click="tocOpen = true"
        >
          <ListTree :size="19" />
        </button>
        <div class="relative">
          <button
            type="button"
            class="focus-ring grid size-10 place-items-center rounded-xl hover:bg-black/5"
            aria-label="阅读设置"
            :aria-expanded="settingsOpen"
            @click="settingsOpen = !settingsOpen"
          >
            <Settings2 :size="19" />
          </button>

          <div
            v-if="settingsOpen"
            class="absolute right-0 top-12 w-64 rounded-2xl border border-ink-950/10 bg-paper-50 p-4 text-ink-950 shadow-[0_22px_60px_rgba(20,28,24,0.24)]"
          >
            <div class="flex items-center justify-between">
              <span class="text-xs font-semibold">字号</span>
              <div class="flex items-center gap-1">
                <button
                  type="button"
                  class="focus-ring grid size-8 place-items-center rounded-lg bg-paper-200"
                  aria-label="缩小字号"
                  @click="decreaseFont"
                >
                  −
                </button>
                <span class="w-10 text-center text-xs font-semibold">{{ fontSize }}%</span>
                <button
                  type="button"
                  class="focus-ring grid size-8 place-items-center rounded-lg bg-paper-200"
                  aria-label="放大字号"
                  @click="increaseFont"
                >
                  +
                </button>
              </div>
            </div>
            <div class="mt-5">
              <span class="text-xs font-semibold">页面</span>
              <div class="mt-2 grid grid-cols-3 gap-2">
                <button
                  v-for="option in themeOptions"
                  :key="option.value"
                  type="button"
                  class="focus-ring rounded-xl border p-2 text-[11px] font-semibold"
                  :class="theme === option.value ? 'border-sage-600' : 'border-ink-950/10'"
                  @click="setTheme(option.value)"
                >
                  <span class="mx-auto block size-7 rounded-md border border-black/10" :style="{ backgroundColor: option.color }" />
                  <span class="mt-1.5 block">{{ option.label }}</span>
                </button>
              </div>
            </div>
          </div>
        </div>
      </div>
    </header>

    <section class="group relative min-h-0 flex-1">
      <div ref="viewer" class="absolute inset-0 mx-auto max-w-[1180px]" aria-label="EPUB 阅读区域" />

      <div
        v-if="loading"
        class="absolute inset-0 z-20 grid place-items-center backdrop-blur-sm"
        :style="{ backgroundColor: shellTheme.background }"
      >
        <div class="text-center">
          <LoaderCircle class="mx-auto animate-spin" :size="28" />
          <p class="mt-3 text-xs font-semibold tracking-[0.12em]" :style="{ color: shellTheme.muted }">正在打开书页</p>
        </div>
      </div>

      <div
        v-else-if="errorMessage"
        class="absolute inset-0 z-20 grid place-items-center px-6"
        :style="{ backgroundColor: shellTheme.background }"
      >
        <div class="max-w-sm text-center">
          <p class="text-lg font-semibold">这本书暂时无法打开</p>
          <p class="mt-2 text-sm" :style="{ color: shellTheme.muted }">{{ errorMessage }}</p>
          <button
            type="button"
            class="focus-ring mt-5 rounded-lg bg-ink-950 px-4 py-2.5 text-sm font-semibold text-white"
            @click="retry"
          >
            重试
          </button>
        </div>
      </div>

      <button
        v-if="readerReady"
        type="button"
        class="focus-ring absolute left-2 top-1/2 z-10 hidden size-11 -translate-y-1/2 place-items-center rounded-full bg-black/8 opacity-0 backdrop-blur transition hover:bg-black/14 focus:opacity-100 group-hover:opacity-100 md:grid"
        aria-label="上一页"
        @click="previousPage"
      >
        <ChevronLeft :size="22" />
      </button>
      <button
        v-if="readerReady"
        type="button"
        class="focus-ring absolute right-2 top-1/2 z-10 hidden size-11 -translate-y-1/2 place-items-center rounded-full bg-black/8 opacity-0 backdrop-blur transition hover:bg-black/14 focus:opacity-100 group-hover:opacity-100 md:grid"
        aria-label="下一页"
        @click="nextPage"
      >
        <ChevronRight :size="22" />
      </button>
    </section>

    <footer
      class="flex h-14 shrink-0 items-center justify-between border-t px-5 md:hidden"
      :class="isNight ? 'border-white/10 bg-[#202521]' : 'border-ink-950/8 bg-white/70'"
    >
      <button type="button" class="focus-ring grid size-10 place-items-center rounded-lg hover:bg-black/5" aria-label="上一页" @click="previousPage">
        <ChevronLeft :size="21" />
      </button>
      <span class="text-xs font-semibold" :style="{ color: shellTheme.muted }">{{ Math.round(percentage) }}%</span>
      <button type="button" class="focus-ring grid size-10 place-items-center rounded-lg hover:bg-black/5" aria-label="下一页" @click="nextPage">
        <ChevronRight :size="21" />
      </button>
    </footer>

    <div
      v-if="tocOpen"
      class="absolute inset-0 z-40 bg-ink-950/28 backdrop-blur-[2px]"
      @click.self="tocOpen = false"
    >
      <aside
        class="flex h-full w-[min(360px,88vw)] flex-col border-r border-ink-950/10 bg-paper-50 text-ink-950 shadow-[24px_0_70px_rgba(20,28,24,0.2)]"
      >
        <div class="flex items-center justify-between border-b border-ink-950/8 px-5 py-4">
          <div>
            <p class="text-[10px] font-semibold uppercase tracking-[0.18em] text-sage-600">Contents</p>
            <h2 class="mt-1 text-lg font-semibold">目录</h2>
          </div>
          <button
            type="button"
            class="focus-ring rounded-lg p-2 text-ink-600 hover:bg-paper-200"
            aria-label="关闭目录"
            @click="tocOpen = false"
          >
            <ArrowLeft :size="18" />
          </button>
        </div>
        <nav class="flex-1 overflow-y-auto p-3" aria-label="书籍目录">
          <button
            v-for="item in flattenedToc"
            :key="`${item.id}-${item.href}`"
            type="button"
            class="focus-ring block w-full rounded-lg py-2.5 pr-3 text-left text-sm leading-5 text-ink-800 transition hover:bg-paper-200"
            :style="{ paddingLeft: `${12 + item.depth * 16}px` }"
            @click="goTo(item.href)"
          >
            {{ item.label }}
          </button>
          <p v-if="flattenedToc.length === 0" class="px-3 py-8 text-center text-sm text-ink-600">这本书没有可用目录</p>
        </nav>
      </aside>
    </div>
  </main>
</template>
