<script setup lang="ts">
import { ref, watch } from 'vue'
import { LoaderCircle, X } from 'lucide-vue-next'

import type { NoteWithBook, UpdateNoteInput } from './types'

const props = defineProps<{
  open: boolean
  note: NoteWithBook | null
  busy?: boolean
}>()

const emit = defineEmits<{
  close: []
  save: [payload: UpdateNoteInput]
}>()

const dialog = ref<HTMLDialogElement | null>(null)
const content = ref('')
const quote = ref('')

watch(
  () => props.open,
  (open) => {
    if (open && props.note) {
      content.value = props.note.content
      quote.value = props.note.quote ?? ''
      dialog.value?.showModal()
    } else if (!open && dialog.value?.open) {
      dialog.value.close()
    }
  },
)

function save(): void {
  const normalized = content.value.trim()
  if (!normalized) {
    return
  }
  emit('save', {
    content: normalized,
    quote: quote.value.trim() || null,
  })
}
</script>

<template>
  <Teleport to="body">
    <dialog
      ref="dialog"
      class="m-auto w-[min(560px,calc(100vw-2rem))] rounded-2xl border border-ink-950/10 bg-paper-50 p-0 text-ink-950 shadow-[0_28px_90px_rgba(24,34,29,0.26)] backdrop:bg-ink-950/35"
      @cancel.prevent="emit('close')"
    >
      <div class="flex items-start justify-between border-b border-ink-950/8 px-6 py-5">
        <div>
          <p class="text-xs font-semibold uppercase tracking-[0.16em] text-sage-600">Edit note</p>
          <h2 class="mt-1 text-xl font-semibold tracking-[-0.025em]">{{ note?.bookTitle }}</h2>
        </div>
        <button
          type="button"
          class="focus-ring rounded-lg p-2 text-ink-600 hover:bg-paper-200"
          aria-label="关闭编辑窗口"
          @click="emit('close')"
        >
          <X :size="19" />
        </button>
      </div>
      <form class="space-y-4 p-6" @submit.prevent="save">
        <label class="block">
          <span class="mb-2 block text-xs font-semibold text-ink-800">原文摘录</span>
          <textarea
            v-model="quote"
            rows="3"
            maxlength="10000"
            class="focus-ring w-full resize-y rounded-xl border border-ink-950/12 bg-white px-3.5 py-3 text-sm leading-6 outline-none"
            placeholder="可选的原文摘录"
          />
        </label>
        <label class="block">
          <span class="mb-2 block text-xs font-semibold text-ink-800">笔记内容</span>
          <textarea
            v-model="content"
            rows="6"
            required
            maxlength="10000"
            class="focus-ring w-full resize-y rounded-xl border border-ink-950/12 bg-white px-3.5 py-3 text-sm leading-6 outline-none"
          />
        </label>
        <div class="flex justify-end gap-2 pt-2">
          <button
            type="button"
            class="focus-ring rounded-lg px-4 py-2.5 text-sm font-semibold text-ink-600 hover:bg-paper-200"
            @click="emit('close')"
          >
            取消
          </button>
          <button
            type="submit"
            :disabled="busy"
            class="focus-ring inline-flex min-w-24 items-center justify-center gap-2 rounded-lg bg-ink-950 px-4 py-2.5 text-sm font-semibold text-paper-50 disabled:opacity-55"
          >
            <LoaderCircle v-if="busy" :size="16" class="animate-spin" />
            保存
          </button>
        </div>
      </form>
    </dialog>
  </Teleport>
</template>
