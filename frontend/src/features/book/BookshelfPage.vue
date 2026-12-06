<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import {
  BookOpen,
  ChevronLeft,
  ChevronRight,
  LogOut,
  LoaderCircle,
  Search,
  X,
} from 'lucide-vue-next'
import { keepPreviousData, useQuery } from '@tanstack/vue-query'

import { ApiError } from '@/shared/api/api-error'
import { useAuthSession } from '@/features/auth/useAuthSession'

import { listBooks } from './book-api'
import type { Book, ReadingStatus } from './types'

type StatusFilter = 'ALL' | ReadingStatus
type PaginationItem = number | 'ellipsis'

const pageSize = 10
const page = ref(1)
const searchInput = ref('')
const debouncedKeyword = ref('')
const statusFilter = ref<StatusFilter>('ALL')
const { session, logout } = useAuthSession()
let searchTimer: number | undefined

const statusOptions: { value: StatusFilter; label: string }[] = [
  { value: 'ALL', label: '全部' },
  { value: 'UNREAD', label: '未读' },
  { value: 'READING', label: '在读' },
  { value: 'FINISHED', label: '已读' },
]

watch(searchInput, (value) => {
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

function statusLabel(status: ReadingStatus): string {
  return statusOptions.find((option) => option.value === status)?.label ?? status
}

function formatFileSize(bytes: number): string {
  if (bytes < 1024 * 1024) return `${Math.max(1, Math.round(bytes / 1024))} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}

function formatDate(value: string): string {
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '日期未知'
  return new Intl.DateTimeFormat('zh-CN', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).format(date)
}

function previousPage(): void {
  if (page.value > 1) page.value -= 1
}

function nextPage(): void {
  if (page.value < totalPages.value) page.value += 1
}

onBeforeUnmount(() => {
  window.clearTimeout(searchTimer)
})
</script>

<template>
  <main class="flex h-screen w-screen overflow-hidden bg-[#FCFBF9] text-[#1A1918]">
    <aside class="flex w-[232px] shrink-0 flex-col border-r border-[#E5E2DC] bg-[#F3F1EC] px-6 py-8">
      <div>
        <p class="font-serif text-[30px] leading-none">Read/In</p>
        <p class="mt-3 text-[10px] tracking-[0.18em] text-[#8C8881]">PRIVATE READING ROOM</p>
      </div>

      <nav class="mt-16" aria-label="主导航">
        <div class="flex w-full items-center gap-3 border-l-2 border-[#1A1918] py-2 pl-3 text-sm text-[#1A1918]" aria-current="page">
          <BookOpen :size="17" :stroke-width="1.6" aria-hidden="true" />
          我的书架
        </div>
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

          <div class="flex shrink-0 items-center gap-6" role="group" aria-label="阅读状态筛选">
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
        </section>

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
          </div>
        </div>

        <div v-else-if="books.length === 0" class="grid min-h-[430px] place-items-center text-center" role="status">
          <div>
            <p class="font-serif text-2xl">没有找到匹配的书</p>
            <button type="button" class="focus-ring mt-4 text-sm text-[#7A7770] underline underline-offset-4 hover:text-[#1A1918]" @click="searchInput = ''; statusFilter = 'ALL'">清除筛选</button>
          </div>
        </div>

        <template v-else>
          <div class="mt-3" :class="{ 'opacity-70': booksQuery.isFetching.value }" :aria-busy="booksQuery.isFetching.value">
            <article
              v-for="book in books"
              :key="book.id"
              class="book-row grid grid-cols-[minmax(0,1fr)_130px_110px] items-center gap-8 py-5"
            >
              <div class="flex min-w-0 items-center gap-4">
                <span class="grid size-11 shrink-0 place-items-center border border-[#E5E2DC] text-[#7A7770]">
                  <BookOpen :size="19" :stroke-width="1.35" aria-hidden="true" />
                </span>
                <div class="min-w-0">
                  <h2 class="truncate font-serif text-[19px] leading-tight">{{ book.title }}</h2>
                  <p class="mt-2 truncate text-xs text-[#8C8881]">{{ book.fileName }} · {{ formatFileSize(book.fileSize) }}</p>
                </div>
              </div>
              <p class="text-xs text-[#7A7770]">
                <span class="mr-2 inline-block size-1.5 rounded-full bg-[#8C8881] align-middle" aria-hidden="true" />
                {{ statusLabel(book.status) }}
              </p>
              <time class="text-right text-xs text-[#8C8881]" :datetime="book.createdAt">{{ formatDate(book.createdAt) }}</time>
            </article>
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
  </main>
</template>

<style scoped>
.book-row {
  border-bottom: 1px solid #e5e2dc;
  transition: background-color 160ms;
}

.book-row:hover {
  background: #f3f1ec;
}
</style>
