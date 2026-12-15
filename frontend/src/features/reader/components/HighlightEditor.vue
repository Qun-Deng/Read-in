<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Trash2, X } from 'lucide-vue-next'

import ConfirmModal from '@/shared/components/ConfirmModal.vue'
import { useDraft } from '@/shared/useDraft'
import { ApiError } from '@/shared/api/api-error'

import type { BookNote } from '@/features/note/noteApi'
import { deleteNote, updateNote } from '@/features/note/noteApi'
import { HIGHLIGHT_OPTIONS, highlightAccent } from '@/features/note/highlightOptions'
import NoteLinks from '@/features/graph/NoteLinks.vue'
import type { HighlightColor } from '../engine/EpubEngine'

const props = defineProps<{
  note: BookNote
}>()

const emit = defineEmits<{
  close: []
  updated: [note: BookNote]
  deleted: [noteId: number]
  jump: [cfi: string]
}>()

const { text: noteContent, retained, clear: clearDraft } = useDraft(
  () => 'note.' + props.note.bookId + '.' + props.note.id, () => props.note.noteContent ?? '',
)
const selectedColor = ref<HighlightColor>(props.note.color)
const saving = ref(false)
const errorMessage = ref('')
const deleteOpen = ref(false)
const deleting = ref(false)
const deleteError = ref('')

watch(() => props.note, (note) => {
  selectedColor.value = note.color
  errorMessage.value = ''
})

function onKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape' && !deleteOpen.value) emit('close')
}

function handleNoteKeydown(event: KeyboardEvent): void {
  if ((event.metaKey || event.ctrlKey) && event.key === 'Enter') {
    event.preventDefault()
    void save()
  }
}

async function save(): Promise<void> {
  if (saving.value) return
  saving.value = true
  errorMessage.value = ''
  try {
    const updated = await updateNote(props.note.id, {
      noteContent: noteContent.value.trim() || null,
      color: selectedColor.value,
    })
    clearDraft()
    emit('updated', updated)
    emit('close')
  } catch (error) {
    errorMessage.value = error instanceof ApiError ? error.userMessage : '保存失败，请稍后重试'
  } finally {
    saving.value = false
  }
}

async function confirmDelete(): Promise<void> {
  if (deleting.value) return
  deleting.value = true
  deleteError.value = ''
  try {
    await deleteNote(props.note.id)
    clearDraft()
    emit('deleted', props.note.id)
    deleteOpen.value = false
    emit('close')
  } catch (error) {
    deleteError.value = error instanceof ApiError ? error.userMessage : '删除失败，请稍后重试'
  } finally {
    deleting.value = false
  }
}

onMounted(() => document.addEventListener('keydown', onKeydown))
onBeforeUnmount(() => document.removeEventListener('keydown', onKeydown))
</script>

<template>
  <div class="fixed inset-0 z-50 grid place-items-center bg-[#1A1918]/25 px-6 backdrop-blur-[1px]" @mousedown.self="emit('close')">
    <section role="dialog" aria-modal="true" aria-label="编辑划线笔记" class="readin-popover-enter w-full max-w-[430px] rounded-xl border border-[#DDD7CC] bg-[#FCFBF9] p-6 text-[#1A1918] shadow-[0_16px_40px_rgba(26,25,24,0.14)]">
      <div class="flex items-start justify-between gap-4">
        <div>
          <p class="text-[10px] tracking-[0.16em] text-[#8C8881]">HIGHLIGHT</p>
          <h2 class="mt-2 font-serif text-xl">编辑划线</h2>
        </div>
        <button type="button" class="focus-ring grid size-8 place-items-center rounded text-[#7A7770] hover:text-[#1A1918]" aria-label="关闭编辑" @click="emit('close')">
          <X :size="17" aria-hidden="true" />
        </button>
      </div>

      <blockquote
        class="mt-5 border-l-2 pl-3 font-serif text-sm leading-6 text-[#5F5C56] transition-colors"
        :style="{ borderLeftColor: highlightAccent(selectedColor) }"
      >
        {{ note.quoteText }}
      </blockquote>

      <div class="mt-5 flex items-center gap-2">
        <button
          v-for="color in HIGHLIGHT_OPTIONS"
          :key="color.value"
          type="button"
          class="group focus-ring grid size-8 place-items-center rounded-full transition-colors hover:bg-[#F3F1EC]"
          :aria-label="color.label"
          :title="color.label"
          :aria-pressed="selectedColor === color.value"
          @click="selectedColor = color.value"
        >
          <span
            class="size-4 rounded-full border border-black/10 transition-transform duration-150 group-hover:scale-110"
            :class="selectedColor === color.value ? 'scale-110 ring-2 ring-[#B8894A] ring-offset-2 ring-offset-[#FCFBF9]' : ''"
            :style="{ backgroundColor: color.swatch }"
          />
        </button>
        <span class="ml-auto min-w-0 truncate text-[10px] text-[#8C8881]" :title="note.chapterTitle ?? undefined">{{ note.chapterTitle }}</span>
      </div>

      <textarea
        v-model="noteContent"
        :disabled="saving || deleting"
        rows="4"
        maxlength="10000"
        class="focus-ring mt-4 block w-full resize-none rounded-lg border border-[#E5E2DC] bg-white/80 p-3 text-xs leading-5 outline-none placeholder:text-[#9A968F]"
        placeholder="写下你的想法（Ctrl / ⌘ + Enter 保存）"
        @keydown="handleNoteKeydown"
      />
      <p v-if="errorMessage" role="alert" class="mt-2 text-xs text-[#8B4940]">{{ errorMessage }}</p>

      <NoteLinks :note-id="note.id" :book-id="note.bookId" @jump="emit('jump', $event); emit('close')" />

      <div class="mt-5 flex items-center justify-between">
        <button type="button" class="focus-ring flex items-center gap-1.5 text-xs text-[#8B4940]" @click="deleteOpen = true">
          <Trash2 :size="14" aria-hidden="true" />
          删除
        </button>
        <div class="flex gap-3">
          <button type="button" class="focus-ring h-9 rounded border border-[#E5E2DC] px-4 text-xs text-[#7A7770]" :disabled="saving" @click="clearDraft(); emit('close')">{{ retained ? '丢弃草稿' : '取消' }}</button>
          <button type="button" class="focus-ring h-9 rounded bg-[#1A1918] px-5 text-xs text-white disabled:opacity-60" :disabled="saving" @click="save">
            {{ saving ? '保存中' : '保存' }}
          </button>
        </div>
      </div>
    </section>

    <ConfirmModal
      :open="deleteOpen"
      title="删除这条划线？"
      description="删除后，书页高亮和笔记列表中的内容会同时移除。"
      confirm-label="删除"
      :busy="deleting"
      :error="deleteError"
      @cancel="deleteOpen = false"
      @confirm="confirmDelete"
    />
  </div>
</template>
