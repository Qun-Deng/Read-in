<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Download, LoaderCircle, PencilLine, Trash2, X } from 'lucide-vue-next'

import ConfirmModal from '@/shared/components/ConfirmModal.vue'
import { ApiError } from '@/shared/api/api-error'

import type { BookNote } from '@/features/note/noteApi'
import { deleteNote, exportBookNotes } from '@/features/note/noteApi'
import { highlightSwatch, HIGHLIGHT_OPTIONS } from '@/features/note/highlightOptions'
import type { Bookmark } from '../hooks/useBookmarks'
import type { TocItem } from '../engine/EpubEngine'
import TocBranch from './TocBranch.vue'

const props = defineProps<{
  open: boolean
  items: TocItem[]
  tocPageMap?: Record<string, number>
  notes: BookNote[]
  bookmarks?: Bookmark[]
  bookId: number
}>()

const emit = defineEmits<{
  close: []
  select: [item: TocItem]
  'select-note': [note: BookNote]
  'edit-note': [note: BookNote]
  deleted: [noteId: number]
  bookmark: [cfi: string]
  'remove-bookmark': [cfi: string]
}>()

const activeTab = ref<'toc' | 'notes' | 'bookmarks'>('toc')
const color = ref('')
const filter = ref('')
const filtered = computed(() => {
  const text = filter.value.trim().toLowerCase()
  return props.notes.filter(note => (!color.value || note.color === color.value)
    && [note.quoteText, note.noteContent, note.chapterTitle].some(part => part?.toLowerCase().includes(text)))
})
const deleteTarget = ref<BookNote | null>(null)
const deleting = ref(false)
const deleteError = ref('')
const exporting = ref(false)
const exportError = ref('')

watch(() => props.open, (open) => {
  if (!open) {
    activeTab.value = 'toc'
    deleteTarget.value = null
    deleteError.value = ''
  }
})

async function confirmDelete(): Promise<void> {
  if (!deleteTarget.value || deleting.value) return
  deleting.value = true
  deleteError.value = ''
  try {
    await deleteNote(deleteTarget.value.id)
    emit('deleted', deleteTarget.value.id)
    deleteTarget.value = null
  } catch (error) {
    deleteError.value = error instanceof ApiError ? error.userMessage : '删除失败，请稍后重试'
  } finally {
    deleting.value = false
  }
}

async function exportNotes(): Promise<void> {
  if (exporting.value) return
  exporting.value = true
  exportError.value = ''
  try {
    await exportBookNotes(props.bookId)
  } catch (error) {
    exportError.value = error instanceof ApiError ? error.userMessage : '导出失败，请稍后重试'
  } finally {
    exporting.value = false
  }
}
</script>

<template>
  <Transition name="drawer">
    <div v-if="open" class="absolute inset-0 z-40 bg-[#1A1918]/20" @click.self="emit('close')">
      <aside class="flex h-full w-[360px] max-w-full flex-col border-r border-[#E5E2DC] bg-[#FCFBF9] text-[#1A1918]">
        <div class="flex items-center justify-between border-b border-[#E5E2DC] px-5 py-4">
          <div>
            <p class="text-[10px] tracking-[0.18em] text-[#8C8881]">READING NOTES</p>
            <h2 class="mt-1 font-serif text-xl">书页之间</h2>
          </div>
          <button type="button" class="focus-ring grid size-8 place-items-center rounded text-[#7A7770] hover:text-[#1A1918]" aria-label="关闭阅读抽屉" @click="emit('close')">
            <X :size="17" aria-hidden="true" />
          </button>
        </div>

        <div class="grid grid-cols-[1fr_1.5fr_1fr] border-b border-[#E5E2DC] px-5" role="tablist" aria-label="阅读抽屉">
          <button
            id="reader-toc-tab"
            type="button"
            role="tab"
            :aria-selected="activeTab === 'toc'"
            aria-controls="reader-toc-panel"
            class="focus-ring relative py-3 text-xs text-[#7A7770] aria-selected:text-[#1A1918]"
            @click="activeTab = 'toc'"
          >
            目录
            <span v-if="activeTab === 'toc'" class="absolute inset-x-0 bottom-0 h-px bg-[#1A1918]" />
          </button>
          <button
            id="reader-notes-tab"
            type="button"
            role="tab"
            :aria-selected="activeTab === 'notes'"
            aria-controls="reader-notes-panel"
            class="focus-ring relative py-3 text-xs text-[#7A7770] aria-selected:text-[#1A1918]"
            @click="activeTab = 'notes'"
          >
            划线笔记 ({{ notes.length }})
            <span v-if="activeTab === 'notes'" class="absolute inset-x-0 bottom-0 h-px bg-[#1A1918]" />
          </button>
          <button type="button" id="reader-bookmarks-tab" role="tab" :aria-selected="activeTab === 'bookmarks'"
            aria-controls="reader-bookmarks-panel" @click="activeTab = 'bookmarks'"
            class="focus-ring relative py-3 text-xs text-[#7A7770] aria-selected:text-[#1A1918]">
            书签 ({{ bookmarks?.length ?? 0 }})
            <span v-if="activeTab === 'bookmarks'" class="absolute inset-x-0 bottom-0 h-px bg-[#1A1918]" />
          </button>
        </div>

        <nav v-if="activeTab === 'toc'" id="reader-toc-panel" role="tabpanel" aria-labelledby="reader-toc-tab" class="flex-1 overflow-y-auto py-2">
          <ul>
            <TocBranch
              v-for="item in items" :key="item.id" :item="item" :depth="0"
              :toc-page-map="tocPageMap" @select="emit('select', $event)"
            />
          </ul>
          <p v-if="items.length === 0" class="px-5 py-8 text-center text-sm text-[#7A7770]">这本书没有可用目录</p>
        </nav>

        <div v-else-if="activeTab === 'bookmarks'" id="reader-bookmarks-panel" role="tabpanel" aria-labelledby="reader-bookmarks-tab" class="flex-1 overflow-y-auto px-5 py-3">
          <p class="py-2 text-xs text-[#6e6a61]">{{ bookmarks?.length ? '本机书签' : '还没有书签' }}</p>
          <ul class="divide-y divide-[#E5E2DC]">
            <li v-for="mark in bookmarks" :key="mark.cfi" class="flex items-center gap-3 py-3 text-sm">
              <button type="button" class="focus-ring flex min-w-0 flex-1 items-center justify-between gap-2" @click="emit('bookmark', mark.cfi)">
                <span class="truncate">{{ mark.chapter }}</span>
                <span class="text-xs tabular-nums">{{ mark.percentage.toFixed(1) }}%</span>
              </button>
              <button type="button" class="focus-ring grid size-7 place-items-center" :aria-label="'移除书签 ' + mark.chapter" title="移除书签" @click="emit('remove-bookmark', mark.cfi)"><Trash2 :size="14" /></button>
            </li>
          </ul>
        </div>
        <div v-else id="reader-notes-panel" role="tabpanel" aria-labelledby="reader-notes-tab" class="flex-1 overflow-y-auto px-4 py-3">
          <div v-if="notes.length" class="mb-3 flex items-center gap-2">
            <input v-model="filter" type="search" aria-label="筛选划线" placeholder="搜索章节、划线或批注" class="focus-ring min-w-0 flex-1 rounded border border-[#dedcd7] px-2 py-2 text-xs" />
            <button v-for="option in HIGHLIGHT_OPTIONS" :key="option.value" type="button" :aria-pressed="color === option.value"
              :title="option.label" :aria-label="option.label" @click="color = color === option.value ? '' : option.value"
              class="focus-ring size-5 rounded-full border-2 border-white aria-pressed:ring-1" :style="{ background: option.swatch }" />
          </div>
          <div class="mb-2 flex items-center justify-between gap-3">
            <p v-if="exportError" role="alert" class="text-[10px] text-[#8B4940]">{{ exportError }}</p>
            <span v-else class="text-[10px] tracking-[0.08em] text-[#8C8881]">{{ notes.length }} HIGHLIGHTS</span>
            <button
              type="button"
              class="focus-ring flex h-8 items-center gap-1.5 rounded border border-[#E5E2DC] px-2.5 text-[10px] text-[#5F5C56] disabled:opacity-60"
              :disabled="exporting"
              @click="exportNotes"
            >
              <LoaderCircle v-if="exporting" :size="12" class="animate-spin" aria-hidden="true" />
              <Download v-else :size="12" aria-hidden="true" />
              导出 .md
            </button>
          </div>
          <ul v-if="filtered.length" class="space-y-1" aria-label="本书划线笔记">
            <li v-for="note in filtered" :key="note.id" class="group relative py-3 pl-4">
              <span class="absolute bottom-3 left-0 top-3 w-0.5" :style="{ backgroundColor: highlightSwatch(note.color) }" aria-hidden="true" />
              <button type="button" class="focus-ring block w-full text-left" @click="emit('select-note', note)">
                <blockquote class="line-clamp-3 font-serif text-sm leading-6 text-[#2C2A28]">{{ note.quoteText }}</blockquote>
                <p v-if="note.noteContent" class="mt-2 line-clamp-2 text-xs leading-5 text-[#7A7770]">{{ note.noteContent }}</p>
                <p class="mt-2 text-[10px] tracking-[0.08em] text-[#9A968F]">{{ note.chapterTitle || '未知章节' }}</p>
              </button>
              <div class="mt-2 flex items-center gap-3">
                <button type="button" class="focus-ring flex items-center gap-1 text-[10px] text-[#7A7770] hover:text-[#1A1918]" :aria-label="`编辑划线 ${note.id}`" @click.stop="emit('edit-note', note)">
                  <PencilLine :size="12" aria-hidden="true" />
                  编辑
                </button>
                <button type="button" class="focus-ring flex items-center gap-1 text-[10px] text-[#8B4940]" :aria-label="`删除划线 ${note.id}`" @click.stop="deleteTarget = note">
                  <Trash2 :size="12" aria-hidden="true" />
                  删除
                </button>
              </div>
            </li>
          </ul>
          <p v-else class="px-4 py-12 text-center text-sm text-[#7A7770]">{{ notes.length ? '没有匹配的划线' : '暂无划线' }}</p>
        </div>
      </aside>

      <ConfirmModal
        :open="Boolean(deleteTarget)"
        title="删除这条划线？"
        :description="deleteTarget ? `“${deleteTarget.quoteText.slice(0, 40)}”将从书页和笔记列表中移除。` : ''"
        confirm-label="删除"
        :busy="deleting"
        :error="deleteError"
        @cancel="deleteTarget = null"
        @confirm="confirmDelete"
      />
    </div>
  </Transition>
</template>

<style scoped>
.drawer-enter-active,
.drawer-leave-active {
  transition: opacity 180ms ease;
}

.drawer-enter-active aside,
.drawer-leave-active aside {
  transition: transform 220ms ease;
}

.drawer-enter-from,
.drawer-leave-to {
  opacity: 0;
}

.drawer-enter-from aside,
.drawer-leave-to aside {
  transform: translateX(-100%);
}
</style>
