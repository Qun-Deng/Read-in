<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { LoaderCircle, X } from 'lucide-vue-next'

import { ApiError } from '@/shared/api/api-error'
import ConfirmModal from '@/shared/components/ConfirmModal.vue'
import { useDraft } from '@/shared/useDraft'

import {
  createReflection,
  REFLECTION_MAX_LENGTH,
  reflectionScope,
  updateReflection,
  type Reflection,
} from './reflectionApi'

/**
 * Writes a new reflection (bookId + scope) or edits an existing one (reflection).
 */
const props = defineProps<{
  bookTitle: string
  bookId?: number
  spineIndex?: number | null
  chapterTitle?: string | null
  reflection?: Reflection
  draft?: { key: string; initial: string; submit: (content: string) => Promise<number> }
}>()

const emit = defineEmits<{
  close: []
  saved: [reflection: Reflection]
  confirmed: [id: number]
}>()

const { text: content, retained, clear } = useDraft(
  () => 'reflection.' + (props.draft?.key ?? (props.reflection ? 'edit.' + props.reflection.id : props.bookId + '.' + (props.spineIndex ?? 'book'))),
  () => props.draft?.initial ?? props.reflection?.content ?? '',
)
const dirty = computed(() => content.value !== (props.draft?.initial ?? props.reflection?.content ?? ''))
const discardOpen = ref(false)
function requestClose() {
  if (saving.value) return
  if (dirty.value) discardOpen.value = true
  else emit('close')
}
function discard() {
  clear()
  emit('close')
}
const saving = ref(false)
const errorMessage = ref('')
const textarea = ref<HTMLTextAreaElement | null>(null)
const dialog = ref<HTMLDialogElement>()

const scope = computed(() => reflectionScope(props.reflection ?? {
  spineIndex: props.spineIndex ?? null,
  chapterTitle: props.chapterTitle ?? null,
}))
const trimmedLength = computed(() => content.value.trim().length)
const canSave = computed(() => trimmedLength.value > 0 && content.value.length <= REFLECTION_MAX_LENGTH && !saving.value)

async function save(): Promise<void> {
  if (!canSave.value || discardOpen.value) return
  saving.value = true
  errorMessage.value = ''
  try {
    if (props.draft) {
      const id = await props.draft.submit(content.value)
      clear()
      emit('confirmed', id)
      return
    }
    const saved = props.reflection
      ? await updateReflection(props.reflection.id, content.value)
      : await createReflection(props.bookId!, {
          spineIndex: props.spineIndex ?? null,
          chapterTitle: props.chapterTitle ?? null,
          content: content.value,
        })
    clear()
    emit('saved', saved)
  } catch (error) {
    errorMessage.value = error instanceof ApiError ? error.userMessage : '保存失败，请稍后重试'
  } finally {
    saving.value = false
  }
}

function onKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape' && !discardOpen.value) {
    event.preventDefault()
    requestClose()
  }
  if (event.key === 'Enter' && (event.metaKey || event.ctrlKey)) void save()
}

onMounted(() => {
  // The reading companion itself is a modal dialog. A body overlay would be inert below it.
  dialog.value?.showModal?.()
  document.addEventListener('keydown', onKeydown)
  void nextTick(() => textarea.value?.focus())
})
onBeforeUnmount(() => {
  dialog.value?.close?.()
  document.removeEventListener('keydown', onKeydown)
})
</script>

<template>
  <Teleport to="body">
      <dialog
        ref="dialog"
        @cancel.prevent="requestClose"
        aria-modal="true"
        aria-labelledby="reflection-editor-title"
        class="fixed inset-0 m-auto max-h-[90dvh] w-full max-w-[560px] flex-col rounded border border-[#D8D4CC] bg-[#FCFBF9] p-7 text-[#1A1918] open:flex backdrop:bg-[#1A1918]/25"
      >
        <div class="flex items-start justify-between gap-6">
          <div class="min-w-0">
            <p class="truncate text-[10px] tracking-[0.16em] text-[#8C8881]">《{{ bookTitle }}》 · {{ scope }}</p>
            <h2 id="reflection-editor-title" class="mt-2 font-serif text-2xl leading-tight">{{ reflection ? '修改札记' : '写下读后札记' }}</h2>
          </div>
          <button type="button" class="focus-ring -mr-2 -mt-1 grid size-8 shrink-0 place-items-center rounded text-[#7A7770] hover:text-[#1A1918]" :disabled="saving" aria-label="关闭札记编辑" @click="requestClose">
            <X :size="17" aria-hidden="true" />
          </button>
        </div>
        <details v-if="draft" class="mt-4 max-h-36 shrink-0 overflow-auto text-xs leading-5">
          <summary class="cursor-pointer text-[#365f50]">模型归纳与依据</summary>
          <p class="my-2 whitespace-pre-wrap break-words">{{ draft.initial }}</p>
          <slot name="sources" />
        </details>
        <label class="mt-5 block min-h-0 flex-1">
          <span v-if="draft" class="mb-2 block text-sm">我的正文</span>
          <span class="sr-only">札记内容</span>
          <textarea
            ref="textarea"
            v-model="content"
            :disabled="saving"
            rows="9"
            class="focus-ring h-full max-h-[50dvh] min-h-[180px] w-full resize-y rounded border border-[#E5E2DC] bg-white/60 p-3.5 font-serif text-[15px] leading-7 outline-none placeholder:text-[#B4B0A8]"
            placeholder="这一章 / 这本书让你想到了什么？"
          />
        </label>
        <div class="mt-2 flex items-center justify-between text-[11px] text-[#9A968F]">
          <span>⌘/Ctrl + Enter 保存</span>
          <span :class="{ 'text-[#8B4940]': content.length > REFLECTION_MAX_LENGTH }">{{ content.length }} / {{ REFLECTION_MAX_LENGTH }}</span>
        </div>
        <p v-if="errorMessage" role="alert" class="mt-3 text-xs text-[#8B4940]">{{ errorMessage }}</p>
        <div class="mt-5 flex justify-end gap-3">
          <button type="button" class="focus-ring h-10 rounded border border-[#E5E2DC] px-4 text-sm text-[#7A7770] hover:text-[#1A1918]" :disabled="saving" @click="retained ? emit('close') : requestClose()">{{ retained ? '保留草稿并关闭' : '取消' }}</button>
          <button type="button" class="focus-ring flex h-10 items-center gap-2 rounded bg-[#1A1918] px-5 text-sm text-white disabled:opacity-50" :disabled="!canSave" @click="save">
            <LoaderCircle v-if="saving" :size="14" class="animate-spin" aria-hidden="true" />
            保存
          </button>
        </div>
        <ConfirmModal contained :open="discardOpen" title="放弃未保存的札记？" confirm-label="放弃修改"
          :description="retained ? '取消后可继续编辑，或保留草稿到本标签页关闭。' : '关闭后本次修改将丢失。'"
          @cancel="discardOpen = false" @confirm="discard" />
      </dialog>
  </Teleport>
</template>
