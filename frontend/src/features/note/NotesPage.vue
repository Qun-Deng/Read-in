<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ChevronLeft, ChevronRight, Download, LoaderCircle, Search, Trash2, X } from 'lucide-vue-next'
import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/vue-query'

import { ApiError } from '@/shared/api/api-error'
import AppSidebar from '@/shared/components/AppSidebar.vue'
import ConfirmModal from '@/shared/components/ConfirmModal.vue'
import { listBooks } from '@/features/book/book-api'
import type { HighlightColor } from '@/features/reader/engine/EpubEngine'
import { HIGHLIGHT_OPTIONS, highlightSwatch } from './highlightOptions'
import { deleteNote, exportBookNotes, searchNotes, type CrossBookNote } from './noteApi'

type ColorFilter = 'ALL' | HighlightColor
type PaginationItem = number | 'ellipsis'

const queryClient = useQueryClient()
const page = ref(1)
const pageSize = 10
const keywordInput = ref('')
const debouncedKeyword = ref('')
const colorFilter = ref<ColorFilter>('ALL')
const selectedBookId = ref<number | ''>('')
const deleteTarget = ref<CrossBookNote | null>(null)
const deleting = ref(false)
const deleteError = ref('')
const notice = ref('')
const noticeTone = ref<'success' | 'error'>('success')
const exportingBookId = ref<number | null>(null)
let searchTimer: number | undefined

watch(keywordInput, (value) => {
  window.clearTimeout(searchTimer)
  searchTimer = window.setTimeout(() => {
    debouncedKeyword.value = value.trim()
    page.value = 1
  }, 300)
})

watch([colorFilter, selectedBookId], () => {
  page.value = 1
})

const booksQuery = useQuery({
  queryKey: ['notes-book-filter'],
  queryFn: () => listBooks({ page: 1, size: 100 }),
})

const notesQuery = useQuery({
  queryKey: computed(() => [
    'cross-book-notes',
    page.value,
    colorFilter.value,
    selectedBookId.value,
    debouncedKeyword.value,
  ]),
  queryFn: () => searchNotes({
    page: page.value,
    size: pageSize,
    keyword: debouncedKeyword.value || undefined,
    color: colorFilter.value === 'ALL' ? undefined : colorFilter.value,
    bookId: selectedBookId.value || undefined,
  }),
  placeholderData: keepPreviousData,
})

const notes = computed(() => notesQuery.data.value?.records ?? [])
const total = computed(() => notesQuery.data.value?.total ?? 0)
const totalPages = computed(() => notesQuery.data.value?.pages ?? 0)
const books = computed(() => booksQuery.data.value?.records ?? [])
const filtered = computed(() =>
  Boolean(debouncedKeyword.value) || colorFilter.value !== 'ALL' || selectedBookId.value !== '',
)
const errorMessage = computed(() =>
  notesQuery.error.value instanceof ApiError
    ? notesQuery.error.value.message
    : '笔记暂时无法加载',
)
const paginationItems = computed<PaginationItem[]>(() => {
  if (totalPages.value <= 7) {
    return Array.from({ length: totalPages.value }, (_, index) => index + 1)
  }
  const pages = new Set([1, totalPages.value, page.value - 1, page.value, page.value + 1])
  const ordered = [...pages].filter((item) => item >= 1 && item <= totalPages.value).sort((a, b) => a - b)
  const result: PaginationItem[] = []
  ordered.forEach((item, index) => {
    if (index > 0 && item - ordered[index - 1] > 1) result.push('ellipsis')
    result.push(item)
  })
  return result
})

function formatDate(value: string): string {
  const date = new Date(value)
  return Number.isNaN(date.getTime())
    ? ''
    : new Intl.DateTimeFormat('zh-CN', {
        year: 'numeric',
        month: '2-digit',
        day: '2-digit',
      }).format(date)
}

function clearFilters(): void {
  keywordInput.value = ''
  debouncedKeyword.value = ''
  colorFilter.value = 'ALL'
  selectedBookId.value = ''
  page.value = 1
}

async function confirmDelete(): Promise<void> {
  if (!deleteTarget.value || deleting.value) return
  deleting.value = true
  deleteError.value = ''
  try {
    await deleteNote(deleteTarget.value.id)
    await queryClient.invalidateQueries({ queryKey: ['cross-book-notes'] })
    deleteTarget.value = null
    notice.value = '笔记已删除'
    noticeTone.value = 'success'
  } catch (error) {
    deleteError.value = error instanceof ApiError ? error.message : '删除失败，请稍后重试'
  } finally {
    deleting.value = false
  }
}

async function runExport(bookId: number): Promise<void> {
  if (exportingBookId.value !== null) return
  exportingBookId.value = bookId
  notice.value = ''
  try {
    await exportBookNotes(bookId)
    notice.value = 'Markdown 已开始下载'
    noticeTone.value = 'success'
  } catch (error) {
    notice.value = error instanceof ApiError ? error.message : '导出失败，请稍后重试'
    noticeTone.value = 'error'
  } finally {
    exportingBookId.value = null
  }
}

onBeforeUnmount(() => {
  window.clearTimeout(searchTimer)
})
</script>

<template>
  <main class="flex h-screen w-screen overflow-hidden bg-[#FCFBF9] text-[#1A1918]">
    <AppSidebar active="notes" stats-available />

    <section class="min-w-0 flex-1 overflow-y-auto">
      <div class="mx-auto max-w-[1120px] px-12 py-11">
        <header class="flex items-end justify-between border-b border-[#E5E2DC] pb-7">
          <div>
            <p class="text-[10px] tracking-[0.2em] text-[#8C8881]">MARGINALIA</p>
            <h1 class="mt-3 font-serif text-[42px] leading-none">全部笔记</h1>
          </div>
          <p class="pb-1 text-sm text-[#7A7770]">共 {{ total }} 条</p>
        </header>

        <section class="mt-7 flex items-center gap-6 border-b border-[#E5E2DC] pb-4" aria-label="笔记筛选">
          <label class="relative min-w-0 max-w-[280px] flex-1">
            <span class="sr-only">搜索笔记</span>
            <Search class="pointer-events-none absolute left-0 top-1/2 -translate-y-1/2 text-[#8C8881]" :size="17" aria-hidden="true" />
            <input
              v-model="keywordInput"
              type="search"
              class="focus-ring w-full border-0 bg-transparent py-2 pl-7 pr-8 text-sm outline-none placeholder:text-[#8C8881]"
              placeholder="搜索原文、批注或书名"
            />
            <button v-if="keywordInput" type="button" class="focus-ring absolute right-0 top-1/2 grid size-7 -translate-y-1/2 place-items-center text-[#8C8881]" aria-label="清除搜索" @click="keywordInput = ''">
              <X :size="14" aria-hidden="true" />
            </button>
          </label>

          <div class="ml-auto flex items-center gap-2" role="group" aria-label="语义颜色筛选">
            <button type="button" class="focus-ring rounded px-2 py-1 text-xs text-[#7A7770]" :class="{ 'bg-[#F3F1EC] text-[#1A1918]': colorFilter === 'ALL' }" @click="colorFilter = 'ALL'">全部</button>
            <button
              v-for="color in HIGHLIGHT_OPTIONS"
              :key="color.value"
              type="button"
              class="focus-ring grid size-8 place-items-center rounded-full hover:bg-[#F3F1EC]"
              :aria-label="color.label"
              :aria-pressed="colorFilter === color.value"
              @click="colorFilter = color.value"
            >
              <span class="size-3.5 rounded-full border border-black/10" :class="{ 'ring-2 ring-[#1A1918] ring-offset-2 ring-offset-[#FCFBF9]': colorFilter === color.value }" :style="{ backgroundColor: color.swatch }" />
            </button>
          </div>

          <select v-model="selectedBookId" class="focus-ring h-9 max-w-[190px] border border-[#E5E2DC] bg-transparent px-2.5 text-xs text-[#5F5C56]" aria-label="按书籍筛选">
            <option value="">全部书籍</option>
            <option v-for="book in books" :key="book.id" :value="book.id">{{ book.title }}</option>
          </select>
          <button
            v-if="selectedBookId !== ''"
            type="button"
            class="focus-ring flex h-9 shrink-0 items-center gap-1.5 rounded bg-[#1A1918] px-3 text-xs text-white disabled:opacity-60"
            :disabled="exportingBookId !== null"
            @click="runExport(Number(selectedBookId))"
          >
            <LoaderCircle v-if="exportingBookId === selectedBookId" :size="13" class="animate-spin" aria-hidden="true" />
            <Download v-else :size="13" aria-hidden="true" />
            导出本书 Markdown
          </button>
        </section>

        <div v-if="notice" class="mt-4 flex items-center justify-between border-l-2 py-1 pl-3 text-xs" :class="noticeTone === 'error' ? 'border-[#8B4940] text-[#8B4940]' : 'border-[#1A1918] text-[#7A7770]'" role="status">
          {{ notice }}
          <button type="button" class="focus-ring grid size-7 place-items-center" aria-label="关闭提示" @click="notice = ''"><X :size="14" /></button>
        </div>

        <div v-if="notesQuery.isPending.value" class="grid min-h-[430px] place-items-center" role="status">
          <LoaderCircle class="animate-spin text-[#7A7770]" :size="24" aria-hidden="true" />
        </div>

        <div v-else-if="notesQuery.isError.value" class="grid min-h-[430px] place-items-center text-center" role="alert">
          <div>
            <p class="font-serif text-2xl">笔记暂时无法加载</p>
            <p class="mt-3 text-sm text-[#7A7770]">{{ errorMessage }}</p>
            <button type="button" class="focus-ring mt-6 rounded bg-[#1A1918] px-5 py-2.5 text-sm text-white" @click="notesQuery.refetch()">重新加载</button>
          </div>
        </div>

        <div v-else-if="notes.length === 0" class="grid min-h-[430px] place-items-center text-center" role="status">
          <div>
            <p class="font-serif text-2xl">{{ filtered ? '没有找到匹配的笔记' : '还没有留下划线' }}</p>
            <button v-if="filtered" type="button" class="focus-ring mt-4 text-sm text-[#7A7770] underline underline-offset-4" @click="clearFilters">清除筛选</button>
          </div>
        </div>

        <template v-else>
          <div class="mt-7 grid gap-5 md:grid-cols-2" :class="{ 'opacity-70': notesQuery.isFetching.value }">
            <article v-for="note in notes" :key="note.id" class="relative border border-[#E5E2DC] bg-[#FCFBF9] p-5" :style="{ borderLeftColor: highlightSwatch(note.color), borderLeftWidth: '2px' }">
              <div class="flex items-start justify-between gap-4">
                <span class="text-[10px] tracking-[0.12em] text-[#8C8881]">{{ note.chapterTitle || '未知章节' }}</span>
                <div class="flex items-center gap-1">
                  <button
                    type="button"
                    class="focus-ring grid size-7 place-items-center text-[#9A968F] hover:text-[#1A1918]"
                    :aria-label="`导出《${note.bookTitle}》笔记`"
                    :disabled="exportingBookId !== null"
                    @click="runExport(note.bookId)"
                  >
                    <LoaderCircle v-if="exportingBookId === note.bookId" :size="13" class="animate-spin" aria-hidden="true" />
                    <Download v-else :size="14" aria-hidden="true" />
                  </button>
                  <button type="button" class="focus-ring grid size-7 place-items-center text-[#9A968F] hover:text-[#8B4940]" :aria-label="`删除笔记 ${note.id}`" @click="deleteTarget = note">
                    <Trash2 :size="14" aria-hidden="true" />
                  </button>
                </div>
              </div>
              <blockquote class="mt-4 line-clamp-4 font-serif text-[18px] leading-7 text-[#2C2A28]">{{ note.quoteText }}</blockquote>
              <p v-if="note.noteContent" class="mt-3 line-clamp-3 text-xs leading-6 text-[#7A7770]">{{ note.noteContent }}</p>
              <div class="mt-5 flex items-end justify-between gap-4 border-t border-[#E5E2DC] pt-3">
                <div class="min-w-0">
                  <p class="truncate text-[10px] text-[#7A7770]">《{{ note.bookTitle }}》</p>
                  <time class="mt-1 block text-[10px] text-[#9A968F]" :datetime="note.createdAt">{{ formatDate(note.createdAt) }}</time>
                </div>
                <RouterLink
                  :to="{ name: 'reader', params: { bookId: note.bookId }, query: { cfi: note.cfiRange } }"
                  class="focus-ring shrink-0 text-xs text-[#5F5C56] underline underline-offset-4 hover:text-[#1A1918]"
                >
                  查看原文
                </RouterLink>
              </div>
            </article>
          </div>

          <nav v-if="totalPages > 1" class="mt-8 flex items-center justify-center gap-2 border-t border-[#E5E2DC] pt-6" aria-label="笔记分页">
            <button type="button" class="focus-ring grid size-9 place-items-center text-[#7A7770] disabled:opacity-30" :disabled="page <= 1" aria-label="上一页" @click="page -= 1"><ChevronLeft :size="17" /></button>
            <template v-for="(item, index) in paginationItems" :key="`${item}-${index}`">
              <span v-if="item === 'ellipsis'" class="grid size-9 place-items-center text-xs text-[#8C8881]">…</span>
              <button v-else type="button" class="focus-ring grid size-9 place-items-center text-xs" :class="page === item ? 'bg-[#1A1918] text-white' : 'text-[#7A7770]'" :aria-current="page === item ? 'page' : undefined" @click="page = item">{{ item }}</button>
            </template>
            <button type="button" class="focus-ring grid size-9 place-items-center text-[#7A7770] disabled:opacity-30" :disabled="page >= totalPages" aria-label="下一页" @click="page += 1"><ChevronRight :size="17" /></button>
          </nav>
        </template>
      </div>
    </section>

    <ConfirmModal
      :open="Boolean(deleteTarget)"
      title="删除这条笔记？"
      :description="deleteTarget ? `“${deleteTarget.quoteText.slice(0, 50)}”将从书中和笔记列表移除。` : ''"
      confirm-label="删除"
      :busy="deleting"
      :error="deleteError"
      @cancel="deleteTarget = null"
      @confirm="confirmDelete"
    />
  </main>
</template>
