<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { ArrowUpRight, BookOpen, Check, ChevronDown, LoaderCircle, Pencil, Trash2 } from 'lucide-vue-next'

import { prefetchBookFile } from '@/features/reader/readerApi'

import type { Book, ReadingStatus } from './types'

const props = withDefaults(defineProps<{
  book: Book
  updating?: boolean
}>(), {
  updating: false,
})

const emit = defineEmits<{
  'update-status': [status: ReadingStatus]
  rename: []
  delete: []
}>()

const menuOpen = ref(false)
const menuRoot = ref<HTMLElement | null>(null)
const trigger = ref<HTMLButtonElement | null>(null)

const statusOptions: { value: ReadingStatus; label: string }[] = [
  { value: 'UNREAD', label: '未读' },
  { value: 'READING', label: '在读' },
  { value: 'FINISHED', label: '已读' },
]

const statusLabels: Record<ReadingStatus, string> = {
  UNREAD: '未读',
  READING: '在读',
  FINISHED: '已读',
}

function formatFileSize(bytes: number): string {
  if (bytes < 1024 * 1024) return `${Math.max(1, Math.round(bytes / 1024))} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}

function onDocumentPointerDown(event: PointerEvent): void {
  if (!menuRoot.value?.contains(event.target as Node)) menuOpen.value = false
}

function onDocumentKeydown(event: KeyboardEvent): void {
  if (event.key !== 'Escape' || !menuOpen.value) return
  event.preventDefault()
  menuOpen.value = false
  trigger.value?.focus()
}

function removeDocumentListeners(): void {
  document.removeEventListener('pointerdown', onDocumentPointerDown)
  document.removeEventListener('keydown', onDocumentKeydown)
}

watch(menuOpen, (open) => {
  removeDocumentListeners()
  if (open) {
    document.addEventListener('pointerdown', onDocumentPointerDown)
    document.addEventListener('keydown', onDocumentKeydown)
  }
})

function selectStatus(status: ReadingStatus): void {
  menuOpen.value = false
  if (status !== props.book.status && !props.updating) {
    emit('update-status', status)
  }
}

function requestRename(): void {
  menuOpen.value = false
  emit('rename')
}

function requestDelete(): void {
  menuOpen.value = false
  emit('delete')
}

onBeforeUnmount(removeDocumentListeners)
</script>

<template>
  <article
    class="book-card group relative flex min-h-[148px] flex-col border border-[#E5E2DC] p-4 text-[#1A1918]"
    :class="menuOpen ? 'z-30' : ''"
  >
    <RouterLink
      :to="{ name: 'book', params: { bookId: book.id } }"
      class="focus-ring absolute inset-0 z-0 rounded"
      :aria-label="`查看《${book.title}》`"
      data-testid="book-link"
    />

    <div
      class="pointer-events-none relative flex items-start justify-between"
      :class="menuOpen ? 'z-30' : 'z-10'"
    >
      <BookOpen :size="16" :stroke-width="1.35" class="mt-1 text-[#7A7770]" aria-hidden="true" />
      <div ref="menuRoot" class="pointer-events-auto relative">
        <button
          ref="trigger"
          type="button"
          class="focus-ring flex h-6 items-center gap-1 rounded-full border border-[#E5E2DC] bg-[#FCFBF9] px-2.5 text-[10px] tracking-[0.08em] text-[#7A7770] hover:text-[#1A1918]"
          :disabled="updating"
          :aria-label="`更改《${book.title}》的阅读状态`"
          aria-haspopup="menu"
          :aria-expanded="menuOpen"
          @click="menuOpen = !menuOpen"
        >
          <LoaderCircle v-if="updating" :size="12" class="animate-spin" aria-hidden="true" />
          <span v-else>{{ statusLabels[book.status] }}</span>
          <ChevronDown :size="12" aria-hidden="true" />
        </button>

        <div
          v-if="menuOpen"
          role="menu"
          :aria-label="`《${book.title}》操作`"
          class="absolute right-0 top-8 z-30 w-40 rounded border border-[#D8D4CC] bg-[#FCFBF9] p-1.5 text-left shadow-[0_8px_24px_rgba(26,25,24,0.08)]"
          @pointerdown.stop
        >
          <p class="px-2.5 pb-1 pt-1.5 text-[10px] tracking-[0.12em] text-[#9A968F]">阅读状态</p>
          <button
            v-for="option in statusOptions"
            :key="option.value"
            type="button"
            role="menuitemradio"
            :aria-checked="book.status === option.value"
            class="focus-ring flex w-full items-center justify-between rounded px-2.5 py-2 text-xs text-[#5F5C56] hover:bg-[#F3F1EC] hover:text-[#1A1918]"
            @click="selectStatus(option.value)"
          >
            {{ option.label }}
            <Check v-if="book.status === option.value" :size="13" aria-hidden="true" />
          </button>
          <div class="my-1 h-px bg-[#E5E2DC]" aria-hidden="true" />
          <button
            type="button"
            role="menuitem"
            class="focus-ring flex w-full items-center gap-2 rounded px-2.5 py-2 text-xs text-[#5F5C56] hover:bg-[#F3F1EC] hover:text-[#1A1918]"
            @click="requestRename"
          >
            <Pencil :size="13" aria-hidden="true" />
            重命名
          </button>
          <button
            type="button"
            role="menuitem"
            class="focus-ring flex w-full items-center gap-2 rounded px-2.5 py-2 text-xs text-[#8B4940] hover:bg-[#F3F1EC]"
            @click="requestDelete"
          >
            <Trash2 :size="13" aria-hidden="true" />
            删除
          </button>
        </div>
      </div>
    </div>

    <div class="pointer-events-none relative z-10 mt-4">
      <h2 class="line-clamp-2 font-serif text-[18px] leading-[1.3]">{{ book.title }}</h2>
      <p class="mt-1.5 truncate text-xs text-[#8C8881]">{{ book.author || '作者未录入' }}</p>
    </div>

    <div class="pointer-events-none relative z-10 mt-auto flex items-end justify-between gap-4 pt-4 text-[11px] text-[#8C8881]">
      <span>{{ formatFileSize(book.fileSize) }}</span>
      <RouterLink
        :to="{ name: 'reader', params: { bookId: book.id } }"
        class="focus-ring pointer-events-auto -m-1.5 inline-flex items-center gap-1 rounded p-1.5 text-[#7A7770] hover:text-[#1A1918]"
        :aria-label="`阅读《${book.title}》`"
        data-testid="book-read-link"
        @mouseenter="prefetchBookFile(book.id, book.fileSize)"
        @focus="prefetchBookFile(book.id, book.fileSize)"
        @pointerdown="prefetchBookFile(book.id, book.fileSize)"
      >
        阅读
        <ArrowUpRight
          :size="14"
          :stroke-width="1.4"
          class="transition-transform group-hover:-translate-y-0.5 group-hover:translate-x-0.5"
          aria-hidden="true"
        />
      </RouterLink>
    </div>
  </article>
</template>

<style scoped>
.book-card {
  border-radius: 4px;
  background: #fcfbf9;
  transition:
    border-color 180ms,
    background-color 180ms;
}

.book-card:hover {
  border-color: #b9b5ad;
  background: #f8f6f2;
}
</style>
