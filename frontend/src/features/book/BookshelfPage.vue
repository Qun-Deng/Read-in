<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import {
  BookOpen,
  ChartColumn,
  ChevronLeft,
  ChevronRight,
  LoaderCircle,
  LogOut,
  NotebookPen,
  Search,
  Upload,
  UserRound,
  X,
} from 'lucide-vue-next'
import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/vue-query'

import { ApiError } from '@/shared/api/api-error'
import { useAuthSession } from '@/features/auth/useAuthSession'
import type { PageResult } from '@/shared/types/api'
import ConfirmModal from '@/shared/components/ConfirmModal.vue'

import { deleteBook, listBooks, updateBookStatus, uploadBook } from './book-api'
import { validateEpubFile } from './book-file'
import type { Book, ReadingStatus } from './types'
import BookCard from './BookCard.vue'

type StatusFilter = 'ALL' | ReadingStatus
type PaginationItem = number | 'ellipsis'
type Notice = { tone: 'success' | 'error'; message: string }

const pageSize = 10
const queryClient = useQueryClient()
const page = ref(1)
const searchInput = ref('')
const debouncedKeyword = ref('')
const statusFilter = ref<StatusFilter>('ALL')
const fileInput = ref<HTMLInputElement | null>(null)
const uploading = ref(false)
const uploadProgress = ref(0)
const dragActive = ref(false)
const updatingBookId = ref<number | null>(null)
const deleteTarget = ref<Book | null>(null)
const deleting = ref(false)
const deleteError = ref('')
const notice = ref<Notice | null>(null)
const { session, logout } = useAuthSession()
let searchTimer: number | undefined
let noticeTimer: number | undefined
let dragDepth = 0

const statusOptions: { value: StatusFilter; label: string }[] = [
  { value: 'ALL', label: '全部' },
  { value: 'UNREAD', label: '未读' },
  { value: 'READING', label: '在读' },
  { value: 'FINISHED', label: '已读' },
]

const navItems = [
  { label: '我的书架', icon: BookOpen, active: true },
  { label: '全部笔记', icon: NotebookPen, active: false },
  { label: '阅读统计', icon: ChartColumn, active: false },
  { label: '画像与计划', icon: UserRound, active: false },
]

watch(searchInput, (value) => {
  window.clearTimeout(searchTimer)
  searchTimer = window.setTimeout(() => {
    debouncedKeyword.value = value.trim()
    page.value = 1
  }, 300)
})

watch(statusFilter, () => {
  page.value = 1
})

const booksQuery = useQuery({
  queryKey: computed(() => ['bookshelf', page.value, statusFilter.value, debouncedKeyword.value]),
  queryFn: () => listBooks({
    page: page.value,
    size: pageSize,
    status: statusFilter.value === 'ALL' ? undefined : statusFilter.value,
    keyword: debouncedKeyword.value || undefined,
  }),
  placeholderData: keepPreviousData,
})

const books = computed<Book[]>(() => booksQuery.data.value?.records ?? [])
const total = computed(() => booksQuery.data.value?.total ?? 0)
const totalPages = computed(() => booksQuery.data.value?.pages ?? 0)
const filtered = computed(() => statusFilter.value !== 'ALL' || Boolean(debouncedKeyword.value))
const displayName = computed(() => session.user?.nickname || session.user?.username || '读者')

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

const errorMessage = computed(() => {
  const error = booksQuery.error.value
  return error instanceof ApiError ? error.message : '书架暂时无法加载'
})

function clearSearch(): void {
  searchInput.value = ''
}

function showNotice(tone: Notice['tone'], message: string): void {
  notice.value = { tone, message }
  window.clearTimeout(noticeTimer)
  noticeTimer = window.setTimeout(() => {
    notice.value = null
  }, 4_500)
}

function apiErrorMessage(error: unknown, fallback: string): string {
  return error instanceof ApiError && error.code !== 0 ? error.message : fallback
}

function openFilePicker(): void {
  if (!uploading.value) fileInput.value?.click()
}

async function startUpload(file: File): Promise<void> {
  if (uploading.value) return
  const validationError = validateEpubFile(file)
  if (validationError) {
    showNotice('error', validationError)
    return
  }

  uploading.value = true
  uploadProgress.value = 0
  try {
    const created = await uploadBook(file, (percent) => {
      uploadProgress.value = percent
    })
    window.clearTimeout(searchTimer)
    searchInput.value = ''
    debouncedKeyword.value = ''
    statusFilter.value = 'ALL'
    page.value = 1
    await queryClient.invalidateQueries({ queryKey: ['bookshelf'] })
    showNotice('success', `已上传《${created.title}》`)
  } catch (error) {
    showNotice('error', apiErrorMessage(error, '上传失败，请稍后重试'))
  } finally {
    uploading.value = false
    uploadProgress.value = 0
  }
}

function onFileSelected(event: Event): void {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (file) void startUpload(file)
}

function onDragEnter(event: DragEvent): void {
  if (!event.dataTransfer?.types.includes('Files')) return
  dragDepth += 1
  dragActive.value = true
}

function onDragLeave(): void {
  dragDepth = Math.max(0, dragDepth - 1)
  if (dragDepth === 0) dragActive.value = false
}

function onDrop(event: DragEvent): void {
  dragDepth = 0
  dragActive.value = false
  const file = event.dataTransfer?.files[0]
  if (file) void startUpload(file)
}

async function changeStatus(book: Book, status: ReadingStatus): Promise<void> {
  if (updatingBookId.value !== null) return
  updatingBookId.value = book.id
  try {
    const updated = await updateBookStatus(book.id, status)
    queryClient.setQueriesData<PageResult<Book>>({ queryKey: ['bookshelf'] }, (data) => {
      if (!data) return data
      const stillVisible = statusFilter.value === 'ALL' || statusFilter.value === updated.status
      const records = data.records
        .filter((item) => stillVisible || item.id !== updated.id)
        .map((item) => item.id === updated.id ? updated : item)
      return {
        ...data,
        records,
        total: Math.max(0, data.total + (stillVisible ? 0 : -1)),
      }
    })
    await queryClient.invalidateQueries({ queryKey: ['bookshelf'] })
    showNotice('success', '阅读状态已更新')
  } catch (error) {
    showNotice('error', apiErrorMessage(error, '状态更新失败'))
  } finally {
    updatingBookId.value = null
  }
}

function requestDelete(book: Book): void {
  deleteTarget.value = book
  deleteError.value = ''
}

function cancelDelete(): void {
  if (deleting.value) return
  deleteTarget.value = null
  deleteError.value = ''
}

async function confirmDelete(): Promise<void> {
  const target = deleteTarget.value
  if (!target || deleting.value) return
  deleting.value = true
  deleteError.value = ''
  try {
    await deleteBook(target.id)
    if (books.value.length === 1 && page.value > 1) page.value -= 1
    await queryClient.invalidateQueries({ queryKey: ['bookshelf'] })
    deleteTarget.value = null
    showNotice('success', `已删除《${target.title}》`)
  } catch (error) {
    deleteError.value = apiErrorMessage(error, '删除失败，请稍后重试')
  } finally {
    deleting.value = false
  }
}

function previousPage(): void {
  if (page.value > 1) page.value -= 1
}

function nextPage(): void {
  if (page.value < totalPages.value) page.value += 1
}

onBeforeUnmount(() => {
  window.clearTimeout(searchTimer)
  window.clearTimeout(noticeTimer)
})
</script>

<template>
  <main
    class="relative flex h-screen w-screen overflow-hidden bg-[#FCFBF9] text-[#1A1918]"
    @dragenter.prevent="onDragEnter"
    @dragover.prevent
    @dragleave.prevent="onDragLeave"
    @drop.prevent="onDrop"
  >
    <input
      ref="fileInput"
      type="file"
      class="sr-only"
      accept=".epub,application/epub+zip"
      aria-label="选择 EPUB 文件"
      @change="onFileSelected"
    />

    <div v-if="dragActive" class="pointer-events-none absolute inset-4 z-40 grid place-items-center border border-[#1A1918]/25 bg-[#FCFBF9]/95" aria-hidden="true">
      <div class="flex items-center gap-3 text-sm text-[#1A1918]">
        <Upload :size="18" aria-hidden="true" />
        松开以上传 EPUB
      </div>
    </div>

    <aside class="flex w-[232px] shrink-0 flex-col border-r border-[#E5E2DC] bg-[#F3F1EC] px-6 py-8">
      <div>
        <p class="font-serif text-[30px] leading-none">Read/In</p>
        <p class="mt-3 text-[10px] tracking-[0.18em] text-[#8C8881]">PRIVATE READING ROOM</p>
      </div>

      <nav class="mt-16 space-y-1" aria-label="主导航">
        <template v-for="item in navItems" :key="item.label">
          <RouterLink
            v-if="item.active"
            to="/"
            class="focus-ring flex w-full items-center gap-3 border-l-2 border-[#1A1918] py-2.5 pl-3 text-sm text-[#1A1918]"
            aria-current="page"
          >
            <component :is="item.icon" :size="17" :stroke-width="1.6" aria-hidden="true" />
            {{ item.label }}
          </RouterLink>
          <span
            v-else
            class="flex w-full cursor-not-allowed items-center gap-3 border-l-2 border-transparent py-2.5 pl-3 text-sm text-[#B4B0A8]"
            aria-disabled="true"
          >
            <component :is="item.icon" :size="17" :stroke-width="1.6" aria-hidden="true" />
            {{ item.label }}
          </span>
        </template>
      </nav>

      <div class="mt-auto border-t border-[#E5E2DC] pt-5">
        <div class="flex items-center gap-3">
          <span class="grid size-9 place-items-center rounded-full bg-[#1A1918] text-xs text-[#FCFBF9]">
            {{ displayName.slice(0, 1).toUpperCase() }}
          </span>
          <div class="min-w-0">
            <p class="truncate text-sm text-[#1A1918]">{{ displayName }}</p>
            <p class="mt-0.5 truncate text-[11px] text-[#8C8881]">@{{ session.user?.username }}</p>
          </div>
        </div>
        <button type="button" class="focus-ring mt-5 flex items-center gap-2 text-xs text-[#7A7770] transition-colors hover:text-[#1A1918]" @click="logout">
          <LogOut :size="15" aria-hidden="true" />
          退出登录
        </button>
      </div>
    </aside>

    <section class="min-w-0 flex-1 overflow-y-auto">
      <div class="mx-auto max-w-[1120px] px-12 py-11">
        <header class="flex items-end justify-between border-b border-[#E5E2DC] pb-7">
          <div>
            <p class="text-[10px] tracking-[0.2em] text-[#8C8881]">YOUR LIBRARY</p>
            <h1 class="mt-3 font-serif text-[42px] leading-none">我的书架</h1>
          </div>
          <p class="pb-1 text-sm text-[#7A7770]">共 {{ total }} 本</p>
        </header>

        <section class="mt-7 flex items-center gap-8 border-b border-[#E5E2DC] pb-4" aria-label="书架筛选">
          <label class="relative min-w-0 max-w-[320px] flex-1">
            <span class="sr-only">搜索书名</span>
            <Search class="pointer-events-none absolute left-0 top-1/2 -translate-y-1/2 text-[#8C8881]" :size="17" aria-hidden="true" />
            <input
              v-model="searchInput"
              type="search"
              class="focus-ring w-full border-0 bg-transparent py-2 pl-7 pr-8 text-sm outline-none placeholder:text-[#8C8881]"
              placeholder="搜索书名"
            />
            <button
              v-if="searchInput"
              type="button"
              class="focus-ring absolute right-0 top-1/2 grid size-7 -translate-y-1/2 place-items-center text-[#8C8881] hover:text-[#1A1918]"
              aria-label="清除搜索"
              @click="clearSearch"
            >
              <X :size="15" aria-hidden="true" />
            </button>
          </label>

          <div class="ml-auto flex shrink-0 items-center gap-6" role="group" aria-label="阅读状态筛选">
            <button
              v-for="option in statusOptions"
              :key="option.value"
              type="button"
              class="focus-ring relative pb-1 text-xs transition-colors"
              :class="statusFilter === option.value ? 'text-[#1A1918]' : 'text-[#8C8881] hover:text-[#1A1918]'"
              :aria-pressed="statusFilter === option.value"
              @click="statusFilter = option.value"
            >
              {{ option.label }}
              <span v-if="statusFilter === option.value" class="absolute inset-x-0 -bottom-[17px] h-px bg-[#1A1918]" aria-hidden="true" />
            </button>
          </div>

          <button
            type="button"
            class="focus-ring flex h-10 shrink-0 items-center gap-2 rounded-md bg-[#1A1918] px-4 text-sm text-white transition-colors hover:bg-[#2C2A28] disabled:opacity-60"
            :disabled="uploading"
            @click="openFilePicker"
          >
            <LoaderCircle v-if="uploading" :size="15" class="animate-spin" aria-hidden="true" />
            <Upload v-else :size="15" aria-hidden="true" />
            {{ uploading ? (uploadProgress > 0 ? `上传中 ${uploadProgress}%` : '上传中') : '上传书籍' }}
          </button>
        </section>

        <div
          v-if="notice"
          role="status"
          class="mt-4 flex items-center justify-between border-l-2 py-1 pl-3 text-xs leading-5"
          :class="notice.tone === 'error' ? 'border-[#8B4940] text-[#8B4940]' : 'border-[#1A1918] text-[#7A7770]'"
        >
          <span>{{ notice.message }}</span>
          <button type="button" class="focus-ring grid size-7 place-items-center hover:text-[#1A1918]" aria-label="关闭提示" @click="notice = null">
            <X :size="14" aria-hidden="true" />
          </button>
        </div>

        <div v-if="booksQuery.isPending.value" class="grid min-h-[430px] place-items-center" role="status" aria-live="polite">
          <div class="flex items-center gap-3 text-sm text-[#7A7770]">
            <LoaderCircle class="motion-safe:animate-spin" :size="18" aria-hidden="true" />
            正在整理书架
          </div>
        </div>

        <div v-else-if="booksQuery.isError.value" class="grid min-h-[430px] place-items-center" role="alert">
          <div class="text-center">
            <p class="font-serif text-2xl">书架暂时无法加载</p>
            <p class="mt-3 text-sm text-[#7A7770]">{{ errorMessage }}</p>
            <button type="button" class="focus-ring mt-6 rounded-md bg-[#1A1918] px-5 py-2.5 text-sm text-white" @click="booksQuery.refetch()">重新加载</button>
          </div>
        </div>

        <div v-else-if="books.length === 0 && !filtered" class="grid min-h-[430px] place-items-center text-center" role="status">
          <div>
            <BookOpen class="mx-auto text-[#8C8881]" :size="30" :stroke-width="1.2" aria-hidden="true" />
            <p class="mt-5 font-serif text-2xl">书架还是空的</p>
            <p class="mt-3 text-sm text-[#7A7770]">你的阅读空间会从这里开始。</p>
            <button type="button" class="focus-ring mt-6 rounded-md bg-[#1A1918] px-5 py-2.5 text-sm text-white" @click="openFilePicker">
              上传第一本书
            </button>
          </div>
        </div>

        <div v-else-if="books.length === 0" class="grid min-h-[430px] place-items-center text-center" role="status">
          <div>
            <p class="font-serif text-2xl">没有找到匹配的书</p>
            <button type="button" class="focus-ring mt-4 text-sm text-[#7A7770] underline underline-offset-4 hover:text-[#1A1918]" @click="searchInput = ''; statusFilter = 'ALL'">清除筛选</button>
          </div>
        </div>

        <template v-else>
          <div
            class="mt-7 grid grid-cols-1 gap-5 md:grid-cols-2 xl:grid-cols-3"
            :class="{ 'opacity-70': booksQuery.isFetching.value }"
            :aria-busy="booksQuery.isFetching.value"
          >
            <BookCard
              v-for="book in books"
              :key="book.id"
              :book="book"
              :updating="updatingBookId === book.id"
              @update-status="changeStatus(book, $event)"
              @delete="requestDelete(book)"
            />
          </div>

          <nav v-if="totalPages > 1" class="mt-8 flex items-center justify-center gap-2 border-t border-[#E5E2DC] pt-6" aria-label="书架分页">
            <button type="button" class="focus-ring grid size-9 place-items-center text-[#7A7770] disabled:opacity-30" :disabled="page <= 1" aria-label="上一页" @click="previousPage">
              <ChevronLeft :size="17" aria-hidden="true" />
            </button>
            <template v-for="(item, index) in paginationItems" :key="`${item}-${index}`">
              <span v-if="item === 'ellipsis'" class="grid size-9 place-items-center text-xs text-[#8C8881]" aria-hidden="true">…</span>
              <button
                v-else
                type="button"
                class="focus-ring grid size-9 place-items-center text-xs"
                :class="page === item ? 'bg-[#1A1918] text-white' : 'text-[#7A7770] hover:text-[#1A1918]'"
                :aria-current="page === item ? 'page' : undefined"
                @click="page = item"
              >
                {{ item }}
              </button>
            </template>
            <button type="button" class="focus-ring grid size-9 place-items-center text-[#7A7770] disabled:opacity-30" :disabled="page >= totalPages" aria-label="下一页" @click="nextPage">
              <ChevronRight :size="17" aria-hidden="true" />
            </button>
          </nav>
        </template>
      </div>
    </section>

    <ConfirmModal
      :open="Boolean(deleteTarget)"
      title="删除这本书？"
      :description="deleteTarget ? `《${deleteTarget.title}》及其阅读进度将被永久删除。` : ''"
      confirm-label="删除"
      :busy="deleting"
      :error="deleteError"
      @cancel="cancelDelete"
      @confirm="confirmDelete"
    />
  </main>
</template>
