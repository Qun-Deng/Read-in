<script setup lang="ts">
import { computed, ref } from 'vue'
import { ArrowLeft, BookOpen, Download, LoaderCircle, Trash2 } from 'lucide-vue-next'
import { useInfiniteQuery, useQuery, useQueryClient } from '@tanstack/vue-query'
import { useRoute } from 'vue-router'

import { ApiError } from '@/shared/api/api-error'
import AppShell from '@/shared/components/AppShell.vue'
import ConfirmModal from '@/shared/components/ConfirmModal.vue'
import { groupByChapter } from '@/features/note/cfiOrder'
import NoteCard from '@/features/note/NoteCard.vue'
import { deleteNote, exportBookNotes, listNotes, type BookNote } from '@/features/note/noteApi'
import { getProgress } from '@/features/reader/readerApi'

import { getBook } from './book-api'
import type { ReadingStatus } from './types'

const NOTE_PAGE_SIZE = 100
const statusLabels: Record<ReadingStatus, string> = { UNREAD: '未读', READING: '在读', FINISHED: '已读' }

const route = useRoute()
const queryClient = useQueryClient()
const bookId = computed(() => Number(route.params.bookId))

const bookQuery = useQuery({
  queryKey: computed(() => ['book', bookId.value]),
  queryFn: () => getBook(bookId.value),
})
const progressQuery = useQuery({
  queryKey: computed(() => ['reading-progress', bookId.value]),
  queryFn: () => getProgress(bookId.value),
})
const notesQuery = useInfiniteQuery({
  queryKey: computed(() => ['book-notes', bookId.value]),
  queryFn: ({ pageParam }) => listNotes(bookId.value, pageParam, NOTE_PAGE_SIZE),
  initialPageParam: 1,
  getNextPageParam: (last) => (last.page < last.pages ? last.page + 1 : undefined),
})

const book = computed(() => bookQuery.data.value)
const progressPercent = computed(() => Math.round(progressQuery.data.value?.progressPercent ?? 0))
const notes = computed<BookNote[]>(() => notesQuery.data.value?.pages.flatMap((page) => page.records) ?? [])
const totalNotes = computed(() => notesQuery.data.value?.pages[0]?.total ?? 0)
const chapters = computed(() => groupByChapter(notes.value))
const readLabel = computed(() => (progressPercent.value > 0 ? '继续阅读' : '开始阅读'))
const bookError = computed(() => {
  const error = bookQuery.error.value
  if (error instanceof ApiError && (error.status === 404 || error.code === 404)) return '这本书不存在，或已被删除。'
  return error instanceof ApiError ? error.message : '书籍信息暂时无法加载'
})

const exporting = ref(false)
const notice = ref<{ tone: 'success' | 'error'; message: string } | null>(null)
const deleteTarget = ref<BookNote | null>(null)
const deleting = ref(false)
const deleteError = ref('')

async function runExport(): Promise<void> {
  exporting.value = true
  notice.value = null
  try {
    await exportBookNotes(bookId.value)
  } catch (error) {
    notice.value = { tone: 'error', message: error instanceof ApiError ? error.message : '导出失败，请稍后重试' }
  } finally {
    exporting.value = false
  }
}

async function confirmDelete(): Promise<void> {
  if (!deleteTarget.value) return
  deleting.value = true
  deleteError.value = ''
  try {
    await deleteNote(deleteTarget.value.id)
    deleteTarget.value = null
    notice.value = { tone: 'success', message: '笔记已删除' }
    await queryClient.invalidateQueries({ queryKey: ['book-notes', bookId.value] })
  } catch (error) {
    deleteError.value = error instanceof ApiError ? error.message : '删除失败，请稍后重试'
  } finally {
    deleting.value = false
  }
}
</script>

<template>
  <AppShell active="bookshelf">
    <RouterLink to="/" class="focus-ring inline-flex items-center gap-1.5 text-xs text-[#7A7770] hover:text-[#1A1918]">
      <ArrowLeft :size="14" aria-hidden="true" /> 我的书架
    </RouterLink>

    <div v-if="bookQuery.isPending.value" class="grid min-h-[420px] place-items-center" role="status">
      <LoaderCircle class="animate-spin text-[#7A7770]" :size="24" aria-label="正在加载" />
    </div>

    <div v-else-if="bookQuery.isError.value || !book" class="grid min-h-[420px] place-items-center text-center" role="alert">
      <div>
        <p class="font-serif text-2xl">{{ bookError }}</p>
        <RouterLink to="/" class="focus-ring mt-5 inline-block text-sm text-[#7A7770] underline underline-offset-4">回到书架</RouterLink>
      </div>
    </div>

    <template v-else>
      <header class="mt-5 border-b border-[#E5E2DC] pb-6">
        <div class="flex flex-wrap items-start justify-between gap-6">
          <div class="min-w-[min(100%,18rem)] flex-1">
            <p class="text-[10px] tracking-[0.2em] text-[#8C8881]">{{ statusLabels[book.status] }}</p>
            <h1 class="mt-2 font-serif text-[28px] leading-tight sm:text-[32px]">{{ book.title }}</h1>
            <p class="mt-2 text-sm text-[#7A7770]">{{ book.author || '作者未录入' }}</p>
          </div>
          <div class="flex items-center gap-3">
            <button
              type="button"
              class="focus-ring inline-flex h-10 items-center gap-2 rounded border border-[#E5E2DC] px-4 text-xs text-[#5F5C56] hover:border-[#1A1918] hover:text-[#1A1918] disabled:opacity-50"
              :disabled="exporting || totalNotes === 0"
              @click="runExport"
            >
              <LoaderCircle v-if="exporting" :size="14" class="animate-spin" aria-hidden="true" />
              <Download v-else :size="14" aria-hidden="true" />
              导出笔记
            </button>
            <RouterLink
              :to="{ name: 'reader', params: { bookId: book.id } }"
              class="focus-ring inline-flex h-10 items-center gap-2 rounded bg-[#1A1918] px-5 text-sm text-white"
            >
              <BookOpen :size="15" aria-hidden="true" />
              {{ readLabel }}
            </RouterLink>
          </div>
        </div>
        <div class="mt-6 flex items-center gap-4">
          <div class="h-1 flex-1 overflow-hidden rounded-full bg-[#ECE9E3]" role="progressbar" :aria-valuenow="progressPercent" aria-valuemin="0" aria-valuemax="100" aria-label="阅读进度">
            <div class="h-full bg-[#1A1918] transition-[width]" :style="{ width: `${progressPercent}%` }" />
          </div>
          <span class="w-12 text-right text-xs tabular-nums text-[#7A7770]">{{ progressPercent }}%</span>
        </div>
      </header>

      <section class="mt-7" aria-labelledby="book-notes-heading">
        <div class="flex items-end justify-between gap-4">
          <h2 id="book-notes-heading" class="font-serif text-2xl">划线批注</h2>
          <span class="text-xs text-[#7A7770]">共 {{ totalNotes }} 条</span>
        </div>

        <p v-if="notice" class="mt-4 text-xs" :class="notice.tone === 'error' ? 'text-[#8B4940]' : 'text-[#4F6B4A]'" role="status">{{ notice.message }}</p>

        <div v-if="notesQuery.isPending.value" class="grid min-h-[240px] place-items-center" role="status">
          <LoaderCircle class="animate-spin text-[#7A7770]" :size="20" aria-label="正在加载笔记" />
        </div>
        <div v-else-if="notesQuery.isError.value" class="grid min-h-[240px] place-items-center text-center" role="alert">
          <div>
            <p class="text-sm text-[#7A7770]">笔记暂时无法加载</p>
            <button type="button" class="focus-ring mt-4 text-sm underline underline-offset-4" @click="notesQuery.refetch()">重新加载</button>
          </div>
        </div>
        <div v-else-if="notes.length === 0" class="grid min-h-[240px] place-items-center text-center" role="status">
          <div>
            <p class="font-serif text-xl">还没有在这本书里留下划线</p>
            <p class="mt-2 text-xs text-[#8C8881]">在阅读器里选中文字即可划线、写批注。</p>
          </div>
        </div>

        <template v-else>
          <section v-for="chapter in chapters" :key="chapter.chapterTitle + chapter.notes[0]!.id" class="mt-7" :aria-label="chapter.chapterTitle">
            <h3 class="flex items-center gap-3 text-xs tracking-[0.12em] text-[#7A7770]">
              {{ chapter.chapterTitle }}
              <span class="h-px flex-1 bg-[#E5E2DC]" aria-hidden="true" />
              <span class="text-[10px] text-[#9A968F]">{{ chapter.notes.length }}</span>
            </h3>
            <div class="mt-3 grid gap-4 md:grid-cols-2 xl:grid-cols-3">
              <NoteCard v-for="note in chapter.notes" :key="note.id" :note="note" :show-chapter="false">
                <template #actions>
                  <button type="button" class="focus-ring grid size-7 place-items-center text-[#9A968F] hover:text-[#8B4940]" :aria-label="`删除笔记 ${note.id}`" @click="deleteTarget = note">
                    <Trash2 :size="14" aria-hidden="true" />
                  </button>
                </template>
              </NoteCard>
            </div>
          </section>
          <div v-if="notesQuery.hasNextPage.value" class="mt-8 text-center">
            <button type="button" class="focus-ring text-sm text-[#5F5C56] underline underline-offset-4" :disabled="notesQuery.isFetchingNextPage.value" @click="notesQuery.fetchNextPage()">
              {{ notesQuery.isFetchingNextPage.value ? '正在加载…' : '加载更多' }}
            </button>
          </div>
        </template>
      </section>
    </template>

    <ConfirmModal
      :open="Boolean(deleteTarget)"
      title="删除这条笔记？"
      :description="deleteTarget ? `“${deleteTarget.quoteText.slice(0, 50)}”将从书中移除。` : ''"
      confirm-label="删除"
      :busy="deleting"
      :error="deleteError"
      @cancel="deleteTarget = null"
      @confirm="confirmDelete"
    />
  </AppShell>
</template>
