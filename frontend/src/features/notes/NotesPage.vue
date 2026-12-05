<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import {
  BookOpen,
  ChevronLeft,
  ChevronRight,
  Download,
  LoaderCircle,
  NotebookPen,
  Pencil,
  Search,
  Trash2,
  X,
} from 'lucide-vue-next'
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/vue-query'
import { RouterLink } from 'vue-router'

import ConfirmDialog from '@/shared/components/ConfirmDialog.vue'

import NoteEditDialog from './NoteEditDialog.vue'
import { noteApi } from './note-api'
import type { NoteWithBook, UpdateNoteInput } from './types'

const queryClient = useQueryClient()
const page = ref(1)
const size = 20
const keyword = ref('')
const debouncedKeyword = ref('')
const editTarget = ref<NoteWithBook | null>(null)
const deleteTarget = ref<NoteWithBook | null>(null)
const notice = ref('')
let searchTimer: number | undefined
let noticeTimer: number | undefined

watch(keyword, (value) => {
  window.clearTimeout(searchTimer)
  searchTimer = window.setTimeout(() => {
    debouncedKeyword.value = value.trim()
    page.value = 1
  }, 350)
})

const notesQuery = useQuery({
  queryKey: computed(() => ['notes', page.value, size, debouncedKeyword.value]),
  queryFn: () => noteApi.list({
    page: page.value,
    size,
    keyword: debouncedKeyword.value || undefined,
  }),
  placeholderData: keepPreviousData,
})

const notes = computed(() => notesQuery.data.value?.records ?? [])
const totalPages = computed(() => notesQuery.data.value?.pages ?? 0)
const totalNotes = computed(() => notesQuery.data.value?.total ?? 0)
const editOpen = computed(() => Boolean(editTarget.value))

const updateMutation = useMutation({
  mutationFn: ({ noteId, payload }: { noteId: number; payload: UpdateNoteInput }) =>
    noteApi.update(noteId, payload),
  onSuccess: async () => {
    editTarget.value = null
    await queryClient.invalidateQueries({ queryKey: ['notes'] })
    showNotice('笔记已更新')
  },
})

const deleteMutation = useMutation({
  mutationFn: (noteId: number) => noteApi.delete(noteId),
  onSuccess: async () => {
    deleteTarget.value = null
    await queryClient.invalidateQueries({ queryKey: ['notes'] })
    if (notes.value.length === 1 && page.value > 1) {
      page.value -= 1
    }
    showNotice('笔记已删除')
  },
})

function saveNote(payload: UpdateNoteInput): void {
  if (editTarget.value) {
    updateMutation.mutate({ noteId: editTarget.value.id, payload })
  }
}

function exportCurrentResults(): void {
  if (!notes.value.length) {
    return
  }
  const markdown = notes.value.map((note) => {
    const quote = note.quote ? `\n> ${note.quote.replace(/\n/g, '\n> ')}\n` : ''
    return `## ${note.bookTitle}\n${quote}\n${note.content}\n\n_${formatDate(note.createdAt)}_`
  }).join('\n\n---\n\n')
  const blob = new Blob([`# Read-in notes\n\n${markdown}\n`], { type: 'text/markdown;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = 'read-in-notes.md'
  link.click()
  URL.revokeObjectURL(url)
}

function showNotice(message: string): void {
  notice.value = message
  window.clearTimeout(noticeTimer)
  noticeTimer = window.setTimeout(() => {
    notice.value = ''
  }, 3_500)
}

function formatDate(value: string): string {
  return new Intl.DateTimeFormat('zh-CN', {
    year: 'numeric',
    month: 'short',
    day: 'numeric',
  }).format(new Date(value))
}

onBeforeUnmount(() => {
  window.clearTimeout(searchTimer)
  window.clearTimeout(noticeTimer)
})
</script>

<template>
  <main class="mx-auto min-h-screen w-full max-w-[1280px] px-5 py-8 sm:px-8 lg:px-12 lg:py-10">
    <header class="flex flex-col gap-5 border-b border-ink-950/8 pb-7 sm:flex-row sm:items-end sm:justify-between">
      <div>
        <p class="text-xs font-semibold uppercase tracking-[0.18em] text-sage-600">Knowledge</p>
        <h1 class="mt-2 text-3xl font-semibold tracking-[-0.035em] text-ink-950">阅读笔记</h1>
        <p class="mt-2 text-sm text-ink-600">共 {{ totalNotes }} 条笔记</p>
      </div>
      <button
        type="button"
        :disabled="notes.length === 0"
        class="focus-ring inline-flex items-center justify-center gap-2 rounded-xl border border-ink-950/12 bg-paper-50 px-4 py-3 text-sm font-semibold text-ink-800 disabled:opacity-45"
        @click="exportCurrentResults"
      >
        <Download :size="17" />
        导出当前页
      </button>
    </header>

    <label class="relative mt-6 block max-w-xl">
      <span class="sr-only">搜索笔记</span>
      <Search class="pointer-events-none absolute left-3.5 top-1/2 -translate-y-1/2 text-ink-400" :size="18" />
      <input
        v-model="keyword"
        type="search"
        class="focus-ring w-full rounded-xl border border-ink-950/10 bg-paper-50 py-3 pl-11 pr-10 text-sm text-ink-950 outline-none placeholder:text-ink-400"
        placeholder="搜索书名、摘录或笔记"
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

    <div v-if="notice" class="mt-5 rounded-xl bg-sage-100 px-4 py-3 text-sm text-sage-600">{{ notice }}</div>

    <section v-if="notesQuery.isPending.value" class="mt-8 grid min-h-[360px] place-items-center">
      <LoaderCircle class="animate-spin text-sage-600" :size="27" />
    </section>

    <section
      v-else-if="notesQuery.isError.value"
      class="mt-8 grid min-h-[320px] place-items-center rounded-2xl border border-ink-950/10 bg-paper-50"
    >
      <div class="text-center">
        <p class="text-sm font-semibold">笔记暂时无法加载</p>
        <button class="mt-3 text-sm font-semibold text-sage-600" @click="notesQuery.refetch()">重新加载</button>
      </div>
    </section>

    <section
      v-else-if="notes.length === 0"
      class="mt-8 grid min-h-[360px] place-items-center rounded-2xl border border-dashed border-ink-950/15 bg-paper-50/65 px-6 text-center"
    >
      <div class="max-w-sm">
        <span class="mx-auto grid size-16 place-items-center rounded-2xl bg-sage-100 text-sage-600">
          <NotebookPen :size="27" :stroke-width="1.7" />
        </span>
        <h2 class="mt-5 text-xl font-semibold text-ink-950">{{ debouncedKeyword ? '没有匹配的笔记' : '还没有阅读笔记' }}</h2>
        <p class="mt-2 text-sm leading-6 text-ink-600">
          {{ debouncedKeyword ? '尝试换一个关键词。' : '在阅读器中记录摘录与想法。' }}
        </p>
      </div>
    </section>

    <template v-else>
      <section class="mt-7 grid gap-4 lg:grid-cols-2">
        <article
          v-for="note in notes"
          :key="note.id"
          class="flex min-h-[240px] flex-col rounded-2xl border border-ink-950/9 bg-paper-50 p-5"
        >
          <div class="flex items-start justify-between gap-3">
            <div class="min-w-0">
              <p class="text-[10px] font-semibold uppercase tracking-[0.16em] text-sage-600">Book note</p>
              <h2 class="mt-1.5 truncate text-base font-semibold text-ink-950">{{ note.bookTitle }}</h2>
            </div>
            <time class="shrink-0 text-[11px] text-ink-400">{{ formatDate(note.createdAt) }}</time>
          </div>

          <blockquote v-if="note.quote" class="mt-4 border-l-2 border-accent-600/40 pl-3 font-serif text-[15px] leading-7 text-ink-800">
            {{ note.quote }}
          </blockquote>
          <p class="mt-4 whitespace-pre-line text-sm leading-7 text-ink-600">{{ note.content }}</p>

          <div class="mt-auto flex items-center gap-2 pt-5">
            <RouterLink
              :to="{ name: 'reader', params: { bookId: note.bookId } }"
              class="focus-ring inline-flex items-center gap-1.5 rounded-lg px-2.5 py-2 text-xs font-semibold text-sage-600 hover:bg-sage-100"
            >
              <BookOpen :size="14" />
              回到原书
            </RouterLink>
            <span class="flex-1" />
            <button
              type="button"
              class="focus-ring grid size-8 place-items-center rounded-lg text-ink-600 hover:bg-paper-200"
              title="编辑笔记"
              @click="editTarget = note"
            >
              <Pencil :size="14" />
            </button>
            <button
              type="button"
              class="focus-ring grid size-8 place-items-center rounded-lg text-ink-600 hover:bg-danger-100 hover:text-[#8b3434]"
              title="删除笔记"
              @click="deleteTarget = note"
            >
              <Trash2 :size="14" />
            </button>
          </div>
        </article>
      </section>

      <nav v-if="totalPages > 1" class="mt-8 flex items-center justify-center gap-3" aria-label="笔记分页">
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

    <NoteEditDialog
      :open="editOpen"
      :note="editTarget"
      :busy="updateMutation.isPending.value"
      @close="editTarget = null"
      @save="saveNote"
    />

    <ConfirmDialog
      :open="Boolean(deleteTarget)"
      title="删除这条笔记？"
      description="删除后无法恢复，但不会影响原书和其他笔记。"
      confirm-label="删除"
      destructive
      :busy="deleteMutation.isPending.value"
      @cancel="deleteTarget = null"
      @confirm="deleteTarget && deleteMutation.mutate(deleteTarget.id)"
    />
  </main>
</template>
