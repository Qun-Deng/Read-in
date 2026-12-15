<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { ChevronLeft, ChevronRight, Feather, History, LoaderCircle, Minimize, X } from 'lucide-vue-next'
import { useRoute, useRouter } from 'vue-router'

import { ApiError } from '@/shared/api/api-error'
import { useSessionStore } from '@/features/auth/session-store'
import { useParsePolling } from '@/features/book/useParsePolling'
import AiCompanionDrawer from '@/features/chat/AiCompanionDrawer.vue'
import type { ReadingSource } from './readingBrief'
import { resumeGap, savedScope, type ReadingBrief, type SourcePreview } from './readingBrief'

import { EpubEngine, type ReaderTheme, type RelocateEvent, type SelectionEvent, type TocItem } from './engine/EpubEngine'
import { getBookArrayBuffer, getBookInfo, getProgress } from './readerApi'
import { listNotes, type BookNote } from '@/features/note/noteApi'
import { HIGHLIGHT_OPTIONS } from '@/features/note/highlightOptions'
import HighlightPopover, { type SelectionAskRequest } from './components/HighlightPopover.vue'
import HighlightEditor from './components/HighlightEditor.vue'
import ReaderTopBar from './components/ReaderTopBar.vue'
import BookSearch from './components/BookSearch.vue'
import TocDrawer from './components/TocDrawer.vue'
import { useProgressSync } from './hooks/useProgressSync'
import { useBookmarks } from './hooks/useBookmarks'
import { useReadingTimer } from './hooks/useReadingTimer'
import { useReaderPreferences } from './useReaderPreferences'
import ReflectionEditor from '@/features/reflection/ReflectionEditor.vue'
import { useReflectionPrompts, type ReflectionPrompt } from '@/features/reflection/reflectionPrompts'
import './engine/highlights.css'

const route = useRoute()
const router = useRouter()
const bookId = Number(route.params.bookId)
const previous = router.options.history.state.back
const fromDetail = typeof previous === 'string' && /^\/books\/\d+(?:[?#]|$)/.test(previous)
const backLabel = previous === '/' ? '返回首页' : fromDetail ? '返回书籍详情' : '返回书架'
// The home action is a one-time request, not a URL that can generate again on refresh.
let requestRecap = previous === '/' && window.history.state?.readinRecap === bookId
if (requestRecap) window.history.replaceState({ ...window.history.state, readinRecap: null }, '')
const requestedCfi = typeof route.query.cfi === 'string' ? route.query.cfi : null
const requestedSpineValue = typeof route.query.spine === 'string' ? Number(route.query.spine) : NaN
const requestedSpine = Number.isInteger(requestedSpineValue) && requestedSpineValue > 0
  ? requestedSpineValue
  : null
const viewer = ref<HTMLElement | null>(null)
const highlightGradientIds = HIGHLIGHT_OPTIONS.map(({ value }) => `readin-hl-${value.toLowerCase()}`)
const loading = ref(true)
const loadingText = ref('正在加载电子书')
const errorMessage = ref('')
const bookTitle = ref('阅读器')
const percentage = ref(0)
const tocItems = ref<TocItem[]>([])
const tocPageMap = shallowRef<Record<string, number>>({})
const tocOpen = ref(false)
const companionOpen = ref(false)
const brief = ref<ReadingBrief | null>(null)
const sourcePreview = ref<SourcePreview | null>(null)
const resumeDays = ref<number | null>(null)
let origin: RelocateEvent | null = null
let restoredCfi: string | null = null
const pendingSelectionAsk = ref<SelectionAskRequest | null>(null)
const location = ref<RelocateEvent | null>(null)
const searchOrigin = ref<RelocateEvent | null>(null)
const backward = ref<string[]>([])
const forward = ref<string[]>([])
const navigating = ref(false)
const jumpError = ref('')
const readingActive = ref(false)
const selectionEvent = ref<SelectionEvent | null>(null)
const bookNotes = ref<BookNote[]>([])
const editingNote = ref<BookNote | null>(null)
let engine: EpubEngine | null = null
let unsubscribeRelocate: (() => void) | null = null
let unsubscribeLocationsReady: (() => void) | null = null
let unsubscribeSelect: (() => void) | null = null
let unsubscribeContentPointer: (() => void) | null = null
let loadAbortController: AbortController | null = null
let unmounted = false

const { theme, fontPx, lineHeight, pageWidth, setTheme, setFontPx } = useReaderPreferences()
const focused = ref(false)
const parsePolling = useParsePolling(bookId)
const reflectionPrompts = useReflectionPrompts(bookId)
const writingReflection = ref<ReflectionPrompt | null>(null)
const reflectionSaved = ref(false)
const session = useSessionStore()
const { bookmarks, toggle, remove, storageError } = useBookmarks(session.user!.userId, bookId)
const progressSync = useProgressSync(bookId, () => session.user?.userId)
const progressFailed = ref(false)
const notesFailed = ref(false)
let notesRevision = 0
const readingTimer = useReadingTimer(bookId, readingActive)
const parseStatus = computed(() => parsePolling.status.value)
watch([loading, location, resumeDays, parseStatus], ([busy, position, days, status]) => {
  if (!requestRecap || busy || !position) return
  if (!days || status === 'FAILED' || errorMessage.value) {
    requestRecap = false
    return
  }
  if (status === 'READY') {
    requestRecap = false
    openRecap()
  }
})
const backgroundColor = computed(() => ({
  paper: '#FCFBF9',
  antique: '#F3F1EC',
  night: '#18181B',
}[theme.value]))

watch(theme, value => engine?.setTheme(value))
watch(lineHeight, value => engine?.setLineHeight(value))
watch([pageWidth, focused], () => engine?.resizePage(), { flush: 'post' })
watch(fontPx, value => {
  if (!engine) return
  engine.setFontSize(value)
  tocPageMap.value = engine.getTocPageMap()
})

onMounted(() => openReader())

async function openReader(fromStart = false) {
  loading.value = true
  errorMessage.value = ''
  progressFailed.value = false
  await nextTick()
  if (!viewer.value || !Number.isFinite(bookId) || bookId <= 0) {
    loading.value = false
    errorMessage.value = '书籍地址无效'
    return
  }

  loadAbortController = new AbortController()
  try {
    const bookPromise = getBookInfo(bookId).then((info) => {
      if (!unmounted) bookTitle.value = info.title
      return info
    })
    const progressPromise = fromStart ? Promise.resolve(null) : getProgress(bookId)
    const filePromise = getBookArrayBuffer(bookId, loadAbortController.signal)

    const [bookResult, progressResult, fileResult] = await Promise.allSettled([
      bookPromise,
      progressPromise,
      filePromise,
    ])
    if (unmounted) return
    if (bookResult.status === 'rejected') throw bookResult.reason
    const book = bookResult.value
    if (progressResult.status === 'rejected') {
      progressFailed.value = true
      loading.value = false
      errorMessage.value = '无法读取上次的阅读位置。可重试，或从头打开，翻页后才会保存新进度。'
      return
    }
    const progress = fromStart ? null : progressSync.restore(progressResult.value)
    bookTitle.value = book.title
    percentage.value = Number(progress?.progressPercent ?? 0)
    if (fileResult.status === 'rejected') throw fileResult.reason
    const epubBuffer = fileResult.value
    const nextEngine = new EpubEngine()
    engine = nextEngine
    nextEngine.onFind = openSearch
    nextEngine.onEscape = () => {
      if (tocOpen.value) tocOpen.value = false
      else if (!selectionEvent.value) focused.value = false
    }
    nextEngine.setLineHeight(lineHeight.value)
    nextEngine.setTheme(theme.value)
    nextEngine.setFontSize(fontPx.value)
    unsubscribeLocationsReady = nextEngine.onLocationsReady(() => {
      tocPageMap.value = nextEngine.getTocPageMap()
    })
    unsubscribeRelocate = nextEngine.onRelocate((current) => {
      // Keep the conversation bound to the page that was being read, not the temporary citation.
      if (sourcePreview.value) return
      const previous = location.value
      location.value = current
      if (!previous && !requestedCfi && !requestedSpine) {
        resumeDays.value = resumeGap(progress, current)
      }
      tocPageMap.value = nextEngine.getTocPageMap()
      if (current.layoutOnly || searchOrigin.value) return
      if (current.cfi === restoredCfi) return
      restoredCfi = null
      if (current.page != null || current.percentage > 0) percentage.value = current.percentage
      // The first layout can report the same page twice. Reopening for a recap
      // is not a reading turn and must not replace the original progress timestamp.
      if (previous?.cfi === current.cfi && previous.spineIndex === current.spineIndex) return
      if (loading.value || (!previous && (resumeDays.value || fromStart))) return
      if (previous && previous.cfi !== current.cfi) resumeDays.value = null
      reflectionPrompts.observe(previous, current)
      readingTimer.markActivity()
      session.markActivity()
      progressSync.schedule(current.cfi, percentage.value, current.spineIndex)
      selectionEvent.value = null
    })
    unsubscribeSelect = nextEngine.onSelect((selection) => {
      resumeDays.value = null
      selectionEvent.value = selection
    })
    unsubscribeContentPointer = nextEngine.onContentPointerDown(() => {
      session.markActivity()
      selectionEvent.value = null
    })
    await nextEngine.open(epubBuffer, viewer.value, {
      initialCfi: fromStart ? undefined : requestedCfi || (requestedSpine ? undefined : progress?.cfi),
      initialSpine: fromStart || requestedCfi ? null : requestedSpine,
      cacheKey: `${bookId}:${book.fileSize ?? 0}`,
      onStage: (stage) => {
        if (!unmounted) {
          loadingText.value = stage === 'opening' ? '正在解析目录与结构' : '正在排版书页'
        }
      },
    })
    if (unmounted) return
    tocItems.value = nextEngine.getToc()
    loading.value = false
    readingActive.value = true

    void loadHighlights()
  } catch (error) {
    if (unmounted) return
    loading.value = false
    if (error instanceof ApiError) {
      errorMessage.value = error.code === 404 ? '书籍不存在或已从书架删除' : error.userMessage
    } else if (error instanceof Error && /\p{Script=Han}/u.test(error.message)) {
      errorMessage.value = error.message
    } else {
      errorMessage.value = '无法打开这本书'
    }
  }
}

async function loadHighlights() {
  notesFailed.value = false
  try {
    // Inserts and deletes shift page offsets. Restart rather than apply a stale page
    // over annotations edited while this book was opening.
    while (!unmounted) {
      const revision = notesRevision
      const notes = new Map<number, BookNote>()
      for (let page = 1; ; page++) {
        const batch = await listNotes(bookId, page)
        if (unmounted) return
        if (revision !== notesRevision) break
        for (const note of batch.records) notes.set(note.id, note)
        if (!batch.records.length || page >= (batch.pages ?? 1) || notes.size >= batch.total) break
      }
      if (revision !== notesRevision) continue
      bookNotes.value = [...notes.values()]
      renderHighlights()
      return
    }
  } catch {
    if (!unmounted) notesFailed.value = true
  }
}

onBeforeUnmount(() => {
  unmounted = true
  readingActive.value = false
  loadAbortController?.abort()
  loadAbortController = null
  unsubscribeRelocate?.()
  unsubscribeLocationsReady?.()
  unsubscribeSelect?.()
  unsubscribeContentPointer?.()
  engine?.destroy()
  engine = null
})

function startReflection(): void {
  writingReflection.value = reflectionPrompts.prompt.value
  reflectionPrompts.dismiss()
}

function onReflectionSaved(): void {
  writingReflection.value = null
  reflectionSaved.value = true
  window.setTimeout(() => { reflectionSaved.value = false }, 2500)
}

function openCompanion() {
  resumeDays.value = null
  closeHighlightPopover()
  companionOpen.value = true
}

function handleAskSelection(request: SelectionAskRequest): void {
  if (request.autoSend && parseStatus.value === 'READY' && savedScope(bookId) === 'READ_SO_FAR'
      && (request.intentHint === 'WHO_IS_THIS' || request.intentHint === 'EXPLAIN_SELECTION')) {
    brief.value = { kind: request.intentHint === 'WHO_IS_THIS' ? 'person' : 'explain', selection: request.selection }
  }
  pendingSelectionAsk.value = request
  closeHighlightPopover()
  companionOpen.value = true
}

function closeCompanion(): void {
  if (sourcePreview.value) engine?.clearSearchMark()
  sourcePreview.value = null
  origin = null
  companionOpen.value = false
  brief.value = null
  pendingSelectionAsk.value = null
}

function openRecap(): void {
  if (!resumeDays.value || !location.value || parseStatus.value !== 'READY') return
  brief.value = { kind: 'resume', days: resumeDays.value, beforePage: engine?.excerptBeforePage(),
    chapter: location.value.chapterTitle || '此前读到的地方' }
  openCompanion()
}

async function previewSource(source: ReadingSource): Promise<void> {
  if (!engine || !location.value || sourcePreview.value || source.bookId !== bookId) return
  const spine = source.spineIndex
  if (!source.cfi && !spine) return
  if (brief.value && spine && spine > location.value.spineIndex) return
  origin = location.value
  sourcePreview.value = { busy: true, label: '正在定位…' }
  try {
    const cfi = source.cfi || (spine && await engine.locateExcerpt(spine, source.excerpt))
    if (cfi && cfi.startsWith('epubcfi(')) {
      await engine.previewAt(cfi, !source.cfi, spine)
      sourcePreview.value = { busy: false, label: source.chapterTitle || '原文' }
    } else if (spine) {
      await engine.previewChapter(spine)
      sourcePreview.value = { busy: false, label: '已定位至章节开头' }
    } else sourcePreview.value = { busy: false, label: '原文定位失败' }
  } catch {
    sourcePreview.value = { busy: false, label: '原文定位失败' }
  }
}

async function returnFromSource(): Promise<void> {
  if (!engine || !origin || sourcePreview.value?.busy) return
  sourcePreview.value = { busy: true, label: '正在返回…' }
  try {
    await engine.previewAt(origin.cfi, false, origin.spineIndex)
    restoredCfi = origin.cfi
    location.value = origin
    origin = null
    sourcePreview.value = null
  } catch {
    sourcePreview.value = { busy: false, returnFailed: true, label: '返回失败，请重试' }
  }
}

async function jumpToSpine(spineIndex: number) {
  closeCompanion()
  await visit(() => engine?.goToSpine(spineIndex))
}

function remember(cfi: string) {
  backward.value = [...backward.value.slice(-49), cfi]
  forward.value = []
}

async function visit(move: () => Promise<void> | undefined, direction?: -1 | 1) {
  const start = location.value?.cfi
  if (!start || navigating.value || !engine) return
  navigating.value = true
  jumpError.value = ''
  try {
    await move()
    if (direction) {
      const [from, to] = direction < 0 ? [backward, forward] : [forward, backward]
      from.value.pop()
      to.value.push(start)
    } else remember(start)
  } catch {
    jumpError.value = '暂时无法定位，请重试'
  } finally {
    navigating.value = false
  }
}

function navigateHistory(direction: -1 | 1) {
  const target = (direction < 0 ? backward : forward).value.at(-1)
  if (target) void visit(() => engine?.goTo(target), direction)
}

function openSearch() {
  if (!engine || !location.value || loading.value || searchOrigin.value || companionOpen.value
      || editingNote.value || writingReflection.value || tocOpen.value || navigating.value) return
  closeHighlightPopover()
  resumeDays.value = null
  searchOrigin.value = location.value
}

function finishSearch(commit: boolean) {
  const start = searchOrigin.value
  const found = location.value
  if (!start || !found) return
  if (commit && found.cfi !== start.cfi) {
    remember(start.cfi)
    percentage.value = found.percentage
    progressSync.schedule(found.cfi, found.percentage, found.spineIndex)
    readingTimer.markActivity()
  } else {
    location.value = start
    restoredCfi = start.cfi
  }
  searchOrigin.value = null
}

async function nextPage(): Promise<void> {
  await engine?.next()
}

async function previousPage(): Promise<void> {
  await engine?.prev()
}

async function goTo(item: TocItem): Promise<void> {
  tocOpen.value = false
  await visit(() => engine?.goTo(item.href))
}

function handleHighlightCreated(note: BookNote): void {
  notesRevision++
  bookNotes.value = [note, ...bookNotes.value.filter((item) => item.id !== note.id)]
  renderHighlights()
  selectionEvent.value = null
}

function closeHighlightPopover(): void {
  engine?.clearSelection()
  selectionEvent.value = null
}

function renderHighlights(): void {
  if (!engine) return
  for (const note of bookNotes.value) {
    engine.addHighlight(note.cfiRange, note.color, () => openEditor(note))
  }
}

function openEditor(note: BookNote): void {
  selectionEvent.value = null
  editingNote.value = note
}

function handleNoteUpdated(note: BookNote): void {
  notesRevision++
  bookNotes.value = bookNotes.value.map((item) => item.id === note.id ? note : item)
  engine?.removeHighlight(note.cfiRange)
  engine?.addHighlight(note.cfiRange, note.color, () => openEditor(note))
}

function handleNoteDeleted(noteId: number): void {
  notesRevision++
  const removed = bookNotes.value.find((note) => note.id === noteId)
  bookNotes.value = bookNotes.value.filter((note) => note.id !== noteId)
  if (removed) engine?.removeHighlight(removed.cfiRange)
  editingNote.value = null
}

async function jumpTo(cfi: string): Promise<void> {
  await visit(() => engine?.goTo(cfi))
}

async function goToNote(note: BookNote): Promise<void> {
  tocOpen.value = false
  await jumpTo(note.cfiRange)
}

async function exitReader(): Promise<void> {
  readingActive.value = false
  await Promise.all([
    progressSync.flush(),
    readingTimer.flush(true),
  ])
  if (previous === '/books' || previous === '/' || fromDetail) router.back()
  else await router.replace('/books')
}

function changeTheme(value: ReaderTheme): void {
  setTheme(value)
}

function retry(): void {
  window.location.reload()
}
</script>

<template>
  <main
    class="relative flex h-[100dvh] flex-col overflow-hidden transition-colors"
    :class="theme === 'night' ? 'text-[#E8E4DB]' : 'text-[#1A1918]'"
    :style="{ backgroundColor }"
    :data-reader-theme="theme"
  >
    <svg class="readin-hl-gradients pointer-events-none absolute size-0" aria-hidden="true" focusable="false">
      <defs>
        <linearGradient v-for="color in highlightGradientIds" :id="color" :key="color" x1="0" y1="0" x2="0" y2="1">
          <stop offset="0.06" stop-opacity="0" />
          <stop offset="0.22" stop-opacity="0.24" />
          <stop offset="0.82" stop-opacity="0.42" />
          <stop offset="0.88" stop-opacity="0.82" />
          <stop offset="1" stop-opacity="0.92" />
        </linearGradient>
      </defs>
    </svg>
    <ReaderTopBar
      v-if="!focused"
      v-model:line-height="lineHeight"
      v-model:page-width="pageWidth"
      :bookmarked="bookmarks.some(item => item.cfi === location?.cfi)"
      @bookmark="location && toggle(location)"
      @focus="focused = true"
      :can-go-back="!!backward.length && !navigating"
      :can-go-forward="!!forward.length && !navigating"
      @history="navigateHistory"
      @search="openSearch"
      :back-label="backLabel"
      :book-title="bookTitle"
      :percentage="percentage"
      :location="location"
      :font-px="fontPx"
      :theme="theme"
      :can-companion="!loading && !errorMessage && !!location"
      @ai-companion="openCompanion"
      @back="exitReader"
      @open-toc="resumeDays = null; tocOpen = true"
      @font-size-change="setFontPx"
      @theme-change="changeTheme"
    />
    <button v-else type="button" title="退出专注阅读 (Esc)" aria-label="退出专注阅读" @click="focused = false"
      class="focus-ring absolute top-4 right-5 z-30 grid size-9 place-items-center rounded opacity-50 hover:opacity-100">
      <Minimize :size="17" />
    </button>

    <BookSearch v-if="searchOrigin && engine" :engine="engine" :origin="searchOrigin" :night="theme === 'night'" @finish="finishSearch" />
    <div v-if="progressSync.unsynced.value || notesFailed || jumpError || storageError" role="status" class="flex justify-center gap-6 border-b py-2 text-sm">
      <span v-if="storageError">本地书签暂时无法保存</span>
      <span v-if="jumpError">{{ jumpError }}</span>
      <span v-if="progressSync.unsynced.value">进度未同步 <button type="button" class="underline" @click="progressSync.retry">重试同步</button></span>
      <span v-if="notesFailed">划线加载失败 <button type="button" class="underline" @click="loadHighlights">重新加载划线</button></span>
    </div>
    <section class="reader-stage relative min-h-0 flex-1" :style="{ '--preferred-width': pageWidth + 'px' }">
      <div ref="viewer" class="absolute inset-y-0 left-1/2 w-(--page-width) -translate-x-1/2" aria-label="EPUB 阅读区域" />

      <div v-if="loading" class="absolute inset-0 z-20 grid place-items-center" :style="{ backgroundColor }" role="status">
        <div class="text-center">
          <LoaderCircle class="mx-auto animate-spin" :size="25" aria-hidden="true" />
          <p class="mt-3 text-xs tracking-[0.12em] text-[#7A7770]">{{ loadingText }}</p>
        </div>
      </div>

      <div v-else-if="errorMessage" class="absolute inset-0 z-20 grid place-items-center px-6" :style="{ backgroundColor }" role="alert">
        <div class="max-w-sm text-center">
          <p class="font-serif text-2xl">这本书暂时无法打开</p>
          <p class="mt-3 text-sm text-[#7A7770]">{{ errorMessage }}</p>
          <div class="mt-6 flex items-center justify-center gap-3">
            <button
              type="button"
              class="focus-ring rounded px-5 py-2.5 text-sm"
              :class="theme === 'night' ? 'bg-[#E8E4DB] text-[#18181B]' : 'bg-[#1A1918] text-white'"
              @click="progressFailed ? openReader() : retry()"
            >
              重试
            </button>
            <button v-if="progressFailed" type="button" class="focus-ring text-sm underline" @click="openReader(true)">从头打开</button>
            <button
              type="button"
              @click="exitReader"
              class="focus-ring rounded border border-[#D8D4CC] px-5 py-2.5 text-sm text-[#5F5C56] hover:border-[#1A1918]"
            >
              {{ backLabel }}
            </button>
          </div>
        </div>
      </div>

      <button
        v-if="!loading && !errorMessage"
        type="button"
        class="focus-ring absolute inset-y-0 left-0 z-10 grid w-(--turn-width) place-items-center text-[#8C8881] opacity-0 transition hover:opacity-100 focus:opacity-100"
        aria-label="上一页"
        @click="previousPage"
      >
        <ChevronLeft :size="24" aria-hidden="true" />
      </button>
      <button
        v-if="!loading && !errorMessage"
        type="button"
        class="focus-ring absolute inset-y-0 right-0 z-10 grid w-(--turn-width) place-items-center text-[#8C8881] opacity-0 transition hover:opacity-100 focus:opacity-100"
        aria-label="下一页"
        @click="nextPage"
      >
        <ChevronRight :size="24" aria-hidden="true" />
      </button>
    </section>

    <aside
      v-if="resumeDays && location && parseStatus === 'READY' && !companionOpen && !tocOpen && !editingNote && !writingReflection"
      class="absolute bottom-6 left-1/2 z-30 flex w-[min(92vw,440px)] -translate-x-1/2 items-center gap-3 rounded-lg border px-4 py-3 shadow-[0_6px_28px_rgba(0,0,0,0.10)]"
      :class="theme === 'night' ? 'border-[#434448] bg-[#252628] text-[#eeeae2]' : 'border-[#dedfd8] bg-[#fffefa] text-[#272923]'"
      aria-label="续读提示"
    >
      <History class="shrink-0 opacity-70" :size="18" aria-hidden="true" />
      <div class="min-w-0 flex-1">
        <p class="text-xs opacity-70">{{ resumeDays }} 天前读到</p>
        <p class="mt-1 truncate font-serif text-sm">{{ location.chapterTitle || bookTitle }}</p>
      </div>
      <button class="focus-ring shrink-0 rounded bg-[#365f50] px-3 py-2 text-xs text-white" type="button" @click="openRecap">回顾前文</button>
      <button class="focus-ring -mr-2 grid size-8 shrink-0 place-items-center opacity-75" type="button" aria-label="跳过回顾" @click="resumeDays = null">
        <X :size="16" />
      </button>
    </aside>
    <div
      v-else-if="!companionOpen && (reflectionPrompts.prompt.value || reflectionSaved)"
      class="absolute bottom-6 left-1/2 z-30 flex w-[min(92vw,440px)] -translate-x-1/2 items-center gap-3 rounded border px-4 py-3 text-sm shadow-[0_8px_30px_rgba(0,0,0,0.08)]"
      :class="theme === 'night' ? 'border-[#2C2A28] bg-[#202024] text-[#E8E4DB]' : 'border-[#E5E2DC] bg-[#FCFBF9] text-[#1A1918]'"
      role="status"
    >
      <Feather :size="16" class="shrink-0 text-[#8C8881]" aria-hidden="true" />
      <template v-if="reflectionPrompts.prompt.value">
        <p class="min-w-0 flex-1 truncate">
          {{ reflectionPrompts.prompt.value.kind === 'book' ? '这本书读完了，写下全书札记？' : `读完了「${reflectionPrompts.prompt.value.chapterTitle}」，写几句？` }}
        </p>
        <button type="button" class="focus-ring shrink-0 text-xs underline underline-offset-4" @click="startReflection">写札记</button>
        <button type="button" class="focus-ring grid size-6 shrink-0 place-items-center text-[#8C8881]" aria-label="不写了" @click="reflectionPrompts.dismiss()">
          <X :size="14" aria-hidden="true" />
        </button>
      </template>
      <p v-else class="flex-1">札记已保存</p>
    </div>
    <ReflectionEditor
      v-if="writingReflection"
      :book-id="bookId"
      :book-title="bookTitle"
      :spine-index="writingReflection.kind === 'book' ? null : writingReflection.spineIndex"
      :chapter-title="writingReflection.kind === 'book' ? null : writingReflection.chapterTitle"
      @close="writingReflection = null"
      @saved="onReflectionSaved"
    />
    <AiCompanionDrawer
      v-if="companionOpen && location"
      :brief="brief"
      :preview="sourcePreview"
      :night="theme === 'night'"
      @expand="brief = null"
      @preview="previewSource"
      @return="returnFromSource"
      :book-id="bookId"
      :spine-index="location.spineIndex"
      :chapter-title="location.chapterTitle"
      :chapter-fraction="location.chapterFraction"
      :page-anchor-excerpt="location.pageAnchorExcerpt"
      :selection-ask="pendingSelectionAsk"
      :parse-status="parseStatus"
      :parse-retrying="parsePolling.retrying.value"
      @close="closeCompanion"
      @consume-selection-ask="pendingSelectionAsk = null"
      @retry-parse="parsePolling.retry()"
      @jump="jumpToSpine"
    />
    <TocDrawer
      :bookmarks="bookmarks"
      @bookmark="tocOpen = false; jumpTo($event)"
      @remove-bookmark="remove"
      :open="tocOpen"
      :items="tocItems"
      :toc-page-map="tocPageMap"
      :notes="bookNotes"
      :book-id="bookId"
      @close="tocOpen = false"
      @select="goTo"
      @select-note="goToNote"
      @edit-note="openEditor"
      @deleted="handleNoteDeleted"
    />
    <HighlightPopover
      v-if="selectionEvent"
      :key="selectionEvent.cfiRange"
      :book-id="bookId"
      :selection="selectionEvent"
      @created="handleHighlightCreated"
      @ask="handleAskSelection"
      @close="closeHighlightPopover"
    />
    <HighlightEditor
      v-if="editingNote"
      :note="editingNote"
      @close="editingNote = null"
      @updated="handleNoteUpdated"
      @deleted="handleNoteDeleted"
      @jump="jumpTo"
    />
  </main>
</template>

<style scoped>
.reader-stage {
  --page-width: min(84%, var(--preferred-width));
  /* Include the side gutter and the outer 3% padding of the EPUB page. */
  --turn-width: calc((100% - var(--page-width)) / 2 + var(--page-width) * 0.03);
}
</style>
