<script setup lang="ts">
import { ref, watch } from 'vue'
import { Download, LoaderCircle, PencilLine, Trash2, X } from 'lucide-vue-next'

import ConfirmModal from '@/shared/components/ConfirmModal.vue'
import { ApiError } from '@/shared/api/api-error'

import type { BookNote } from '@/features/note/noteApi'
import { deleteNote, exportBookNotes } from '@/features/note/noteApi'
import { highlightSwatch } from '@/features/note/highlightOptions'
import type { TocItem } from '../engine/EpubEngine'
import TocBranch from './TocBranch.vue'

const props = defineProps<{
  open: boolean
  items: TocItem[]
  tocPageMap?: Record<string, number>
  notes: BookNote[]
  bookId: number
}>()

const emit = defineEmits<{
  close: []
  select: [item: TocItem]
  'select-note': [note: BookNote]
  'edit-note': [note: BookNote]
  deleted: [noteId: number]
}>()

const activeTab = ref<'toc' | 'notes'>('toc')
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

        <div class="grid grid-cols-2 border-b border-[#E5E2DC] px-5" role="tablist" aria-label="阅读抽屉">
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

        <div v-else id="reader-notes-panel" role="tabpanel" aria-labelledby="reader-notes-tab" class="flex-1 overflow-y-auto px-4 py-3">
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
          <ul v-if="notes.length" class="space-y-1" aria-label="本书划线笔记">
            <li v-for="note in notes" :key="note.id" class="group relative py-3 pl-4">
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
          <p v-else class="px-4 py-12 text-center text-sm text-[#7A7770]">选中正文，留下第一条划线。</p>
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
