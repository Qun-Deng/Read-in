<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import {
  BookPlus,
  ChevronLeft,
  ChevronRight,
  LoaderCircle,
  Search,
  SlidersHorizontal,
  X,
} from 'lucide-vue-next'
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/vue-query'

import { useAuthStore } from '@/features/auth/auth-store'
import { ApiError } from '@/shared/api/api-error'
import ConfirmDialog from '@/shared/components/ConfirmDialog.vue'

import BookCard from './BookCard.vue'
import UploadDialog from './UploadDialog.vue'
import { bookApi } from './book-api'
import type { Book, ReadingStatus } from './types'
import { useBookDetails } from './useBookDetails'

type StatusFilter = 'ALL' | ReadingStatus

const auth = useAuthStore()
const queryClient = useQueryClient()
const page = ref(1)
const size = 12
const keyword = ref('')
const debouncedKeyword = ref('')
const statusFilter = ref<StatusFilter>('ALL')
const uploadOpen = ref(false)
const droppedFile = ref<File | null>(null)
const deleteTarget = ref<Book | null>(null)
const notice = ref<{ tone: 'success' | 'error'; message: string } | null>(null)
let searchTimer: number | undefined
let noticeTimer: number | undefined

watch(keyword, (value) => {
  window.clearTimeout(searchTimer)
  searchTimer = window.setTimeout(() => {
    debouncedKeyword.value = value.trim()
    page.value = 1
  }, 350)
})

watch(statusFilter, () => {
  page.value = 1
})

const booksQuery = useQuery({
  queryKey: computed(() => ['books', page.value, size, statusFilter.value, debouncedKeyword.value]),
  queryFn: () =>
    bookApi.list({
      page: page.value,
      size,
      status: statusFilter.value === 'ALL' ? undefined : statusFilter.value,
      keyword: debouncedKeyword.value || undefined,
    }),
  placeholderData: keepPreviousData,
})

const books = computed(() => booksQuery.data.value?.records ?? [])
const detailsQuery = useBookDetails(books)

const statusMutation = useMutation({
  mutationFn: ({ bookId, status }: { bookId: number; status: ReadingStatus }) =>
    bookApi.updateStatus(bookId, status),
  onSuccess: async () => {
    await queryClient.invalidateQueries({ queryKey: ['books'] })
    showNotice('success', '阅读状态已更新')
  },
  onError: (error) => showNotice('error', errorMessage(error, '状态更新失败')),
})

const deleteMutation = useMutation({
  mutationFn: (bookId: number) => bookApi.delete(bookId),
  onSuccess: async () => {
    deleteTarget.value = null
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: ['books'] }),
      queryClient.invalidateQueries({ queryKey: ['book-details'] }),
    ])
    if (books.value.length === 1 && page.value > 1) {
      page.value -= 1
    }
    showNotice('success', '书籍已删除')
  },
  onError: (error) => showNotice('error', errorMessage(error, '删除失败')),
})

const retryMutation = useMutation({
  mutationFn: (bookId: number) => bookApi.retryParse(bookId),
  onSuccess: async () => {
    await queryClient.invalidateQueries({ queryKey: ['book-details'] })
    showNotice('success', '解析任务已重新排队')
  },
  onError: (error) => showNotice('error', errorMessage(error, '重试失败')),
})

const filterOptions: { value: StatusFilter; label: string }[] = [
  { value: 'ALL', label: '全部' },
  { value: 'UNREAD', label: '未读' },
  { value: 'READING', label: '在读' },
  { value: 'FINISHED', label: '已读' },
]

const totalPages = computed(() => booksQuery.data.value?.pages ?? 0)
const totalBooks = computed(() => booksQuery.data.value?.total ?? 0)
const isFiltered = computed(() => statusFilter.value !== 'ALL' || Boolean(debouncedKeyword.value))

function openUpload(file?: File): void {
  droppedFile.value = file ?? null
  uploadOpen.value = true
}

function onDropFile(event: DragEvent): void {
  const file = event.dataTransfer?.files[0]
  if (file) {
    openUpload(file)
  }
}

function selectStatus(book: Book, status: ReadingStatus): void {
  if (book.status !== status) {
    statusMutation.mutate({ bookId: book.id, status })
  }
}

function showNotice(tone: 'success' | 'error', message: string): void {
  notice.value = { tone, message }
  window.clearTimeout(noticeTimer)
  noticeTimer = window.setTimeout(() => {
    notice.value = null
  }, 4_000)
}

function errorMessage(error: unknown, fallback: string): string {
  return error instanceof ApiError ? error.message : fallback
}

onBeforeUnmount(() => {
  window.clearTimeout(searchTimer)
  window.clearTimeout(noticeTimer)
})
</script>

<template>
  <main class="mx-auto min-h-screen w-full max-w-[1480px] px-5 py-7 sm:px-8 md:px-10 lg:px-12 lg:py-10">
    <header class="flex flex-col gap-6 border-b border-ink-950/8 pb-7 sm:flex-row sm:items-end sm:justify-between">
      <div>
        <p class="text-xs font-semibold uppercase tracking-[0.18em] text-sage-600">My library</p>
        <h1 class="mt-2 text-3xl font-semibold tracking-[-0.035em] text-ink-950">
          {{ auth.displayName }}，今天读点什么
        </h1>
        <p class="mt-2 text-sm text-ink-600">共 {{ totalBooks }} 本书</p>
      </div>
      <button
        type="button"
        class="focus-ring inline-flex items-center justify-center gap-2 rounded-xl bg-ink-950 px-4 py-3 text-sm font-semibold text-paper-50 transition hover:bg-ink-800"
        @click="openUpload()"
      >
        <BookPlus :size="18" />
        上传 EPUB
      </button>
    </header>

    <section class="mt-7 flex flex-col gap-3 lg:flex-row lg:items-center lg:justify-between">
      <label class="relative block max-w-xl flex-1">
        <span class="sr-only">搜索书名</span>
        <Search class="pointer-events-none absolute left-3.5 top-1/2 -translate-y-1/2 text-ink-400" :size="18" />
        <input
          v-model="keyword"
          type="search"
          class="focus-ring w-full rounded-xl border border-ink-950/10 bg-paper-50 py-3 pl-11 pr-10 text-sm text-ink-950 outline-none placeholder:text-ink-400"
          placeholder="搜索书名"
        />
        <button
          v-if="keyword"
          type="button"
          class="absolute right-2.5 top-1/2 grid size-7 -translate-y-1/2 place-items-center rounded-md text-ink-400 hover:bg-paper-200 hover:text-ink-800"
          aria-label="清除搜索"
          @click="keyword = ''"
        >
          <X :size="15" />
        </button>
      </label>

      <div class="flex items-center gap-1 overflow-x-auto rounded-xl border border-ink-950/9 bg-paper-50 p-1" role="group" aria-label="阅读状态筛选">
        <SlidersHorizontal class="ml-2 mr-1 shrink-0 text-ink-400" :size="15" />
        <button
          v-for="option in filterOptions"
          :key="option.value"
          type="button"
          class="focus-ring shrink-0 rounded-lg px-3 py-2 text-xs font-semibold transition"
          :class="statusFilter === option.value ? 'bg-ink-950 text-paper-50' : 'text-ink-600 hover:bg-paper-200 hover:text-ink-950'"
          @click="statusFilter = option.value"
        >
          {{ option.label }}
        </button>
      </div>
    </section>

    <div
      v-if="notice"
      role="status"
      class="mt-5 flex items-center justify-between rounded-xl px-4 py-3 text-sm"
      :class="notice.tone === 'success' ? 'bg-sage-100 text-sage-600' : 'bg-danger-100 text-[#8b3434]'"
    >
      <span>{{ notice.message }}</span>
      <button type="button" aria-label="关闭提示" @click="notice = null"><X :size="15" /></button>
    </div>

    <section v-if="booksQuery.isPending.value" class="mt-8 grid min-h-[390px] place-items-center">
      <LoaderCircle class="animate-spin text-sage-600" :size="27" />
    </section>

    <section
      v-else-if="booksQuery.isError.value"
      class="mt-8 grid min-h-[390px] place-items-center rounded-2xl border border-ink-950/10 bg-paper-50 px-6 text-center"
    >
      <div>
        <h2 class="text-lg font-semibold">书架暂时无法加载</h2>
        <button
          type="button"
          class="mt-4 rounded-lg bg-ink-950 px-4 py-2.5 text-sm font-semibold text-paper-50"
          @click="booksQuery.refetch()"
        >
          重新加载
        </button>
      </div>
    </section>

    <section
      v-else-if="books.length === 0 && !isFiltered"
      class="mt-8 grid min-h-[390px] place-items-center rounded-2xl border border-dashed border-ink-950/15 bg-paper-50/55 px-6 text-center transition hover:border-sage-600/35 hover:bg-paper-50"
      @dragover.prevent
      @drop.prevent="onDropFile"
    >
      <div class="max-w-md">
        <span class="mx-auto grid size-16 place-items-center rounded-2xl bg-sage-100 text-sage-600">
          <BookPlus :size="27" :stroke-width="1.7" />
        </span>
        <h2 class="mt-5 text-xl font-semibold tracking-[-0.02em] text-ink-950">书架还是空的</h2>
        <p class="mt-2 text-sm leading-6 text-ink-600">拖入一本 EPUB，建立你的个人书房。</p>
        <button
          type="button"
          class="focus-ring mt-6 rounded-xl bg-ink-950 px-4 py-3 text-sm font-semibold text-paper-50"
          @click="openUpload()"
        >
          选择文件
        </button>
      </div>
    </section>

    <section v-else-if="books.length === 0" class="mt-8 grid min-h-[310px] place-items-center rounded-2xl border border-ink-950/10 bg-paper-50 text-center">
      <div>
        <p class="text-sm font-semibold text-ink-950">没有匹配的书</p>
        <button
          type="button"
          class="mt-3 text-sm font-semibold text-sage-600"
          @click="keyword = ''; statusFilter = 'ALL'"
        >
          清除筛选
        </button>
      </div>
    </section>

    <template v-else>
      <section class="mt-8 grid gap-4 sm:grid-cols-2 xl:grid-cols-3 2xl:grid-cols-4">
        <BookCard
          v-for="book in books"
          :key="book.id"
          :book="book"
          :detail="detailsQuery.data.value?.[book.id]"
          :retrying="retryMutation.isPending.value && retryMutation.variables.value === book.id"
          :updating-status="statusMutation.isPending.value && statusMutation.variables.value?.bookId === book.id"
          @delete="deleteTarget = $event"
          @retry="retryMutation.mutate($event.id)"
          @update-status="selectStatus"
        />
      </section>

      <nav v-if="totalPages > 1" class="mt-8 flex items-center justify-center gap-3" aria-label="书架分页">
        <button
          type="button"
          :disabled="page <= 1"
          class="focus-ring grid size-9 place-items-center rounded-lg border border-ink-950/10 bg-paper-50 disabled:opacity-40"
          aria-label="上一页"
          @click="page -= 1"
        >
          <ChevronLeft :size="17" />
        </button>
        <span class="min-w-20 text-center text-xs font-semibold text-ink-600">{{ page }} / {{ totalPages }}</span>
        <button
          type="button"
          :disabled="page >= totalPages"
          class="focus-ring grid size-9 place-items-center rounded-lg border border-ink-950/10 bg-paper-50 disabled:opacity-40"
          aria-label="下一页"
          @click="page += 1"
        >
          <ChevronRight :size="17" />
        </button>
      </nav>
    </template>

    <UploadDialog
      :open="uploadOpen"
      :initial-file="droppedFile"
      @close="uploadOpen = false; droppedFile = null"
      @uploaded="showNotice('success', '书籍已上传，正在解析')"
    />

    <ConfirmDialog
      :open="Boolean(deleteTarget)"
      title="删除这本书？"
      :description="deleteTarget ? `《${deleteTarget.title}》的原文、进度和笔记都会被删除。` : ''"
      confirm-label="删除"
      destructive
      :busy="deleteMutation.isPending.value"
      @cancel="deleteTarget = null"
      @confirm="deleteTarget && deleteMutation.mutate(deleteTarget.id)"
    />
  </main>
</template>
