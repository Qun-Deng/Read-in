<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { X } from 'lucide-vue-next'

import type { Book } from './types'

const props = withDefaults(defineProps<{
  book: Book | null
  busy?: boolean
  error?: string
}>(), {
  busy: false,
  error: '',
})

const emit = defineEmits<{
  cancel: []
  confirm: [title: string]
}>()

const inputRef = ref<HTMLInputElement | null>(null)
const titleInput = ref('')
const localError = ref('')
let previousFocus: HTMLElement | null = null
let previousOverflow = ''

const open = computed(() => Boolean(props.book))
const trimmed = computed(() => titleInput.value.trim())
const unchanged = computed(() => props.book !== null && trimmed.value === props.book.title)
const displayError = computed(() => localError.value || props.error)
const canSubmit = computed(() => !props.busy && trimmed.value.length > 0 && !unchanged.value)

function cancel(): void {
  if (!props.busy) emit('cancel')
}

function submit(): void {
  if (props.busy) return
  if (!trimmed.value) {
    localError.value = '书名不能为空'
    return
  }
  if (trimmed.value.length > 255) {
    localError.value = '书名不能超过 255 个字符'
    return
  }
  if (unchanged.value) {
    emit('cancel')
    return
  }
  localError.value = ''
  emit('confirm', trimmed.value)
}

function onKeydown(event: KeyboardEvent): void {
  if (!open.value) return
  if (event.key === 'Escape') {
    event.preventDefault()
    cancel()
  }
}

function activate(book: Book): void {
  titleInput.value = book.title
  localError.value = ''
  previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null
  previousOverflow = document.body.style.overflow
  document.body.style.overflow = 'hidden'
  document.addEventListener('keydown', onKeydown)
  void nextTick(() => {
    inputRef.value?.focus()
    inputRef.value?.select()
  })
}

function cleanup(): void {
  document.removeEventListener('keydown', onKeydown)
  document.body.style.overflow = previousOverflow
}

watch(() => props.book, (nextBook) => {
  cleanup()
  if (nextBook) activate(nextBook)
  else previousFocus?.focus()
}, { immediate: true })

watch(titleInput, () => {
  if (localError.value) localError.value = ''
})

onBeforeUnmount(cleanup)
</script>

<template>
  <Teleport to="body">
    <Transition name="modal">
      <div
        v-if="book"
        class="fixed inset-0 z-50 grid place-items-center bg-[#1A1918]/25 px-6"
        @mousedown.self="cancel"
      >
        <section
          role="dialog"
          aria-modal="true"
          aria-labelledby="rename-book-modal-title"
          :aria-busy="busy"
          class="w-full max-w-[440px] rounded border border-[#D8D4CC] bg-[#FCFBF9] p-7 text-[#1A1918] shadow-[0_12px_32px_rgba(26,25,24,0.12)]"
        >
          <div class="flex items-start justify-between gap-6">
            <div>
              <p class="text-[10px] tracking-[0.16em] text-[#8C8881]">RENAME BOOK</p>
              <h2 id="rename-book-modal-title" class="mt-2 font-serif text-2xl leading-tight">重命名书籍</h2>
            </div>
            <button
              type="button"
              class="focus-ring -mr-2 -mt-2 grid size-8 place-items-center rounded text-[#7A7770] hover:text-[#1A1918] disabled:opacity-40"
              :disabled="busy"
              aria-label="关闭重命名弹窗"
              @click="cancel"
            >
              <X :size="17" aria-hidden="true" />
            </button>
          </div>

          <form class="mt-5" @submit.prevent="submit">
            <label class="block">
              <span class="text-xs text-[#7A7770]">书名</span>
              <input
                ref="inputRef"
                v-model="titleInput"
                type="text"
                maxlength="255"
                :disabled="busy"
                placeholder="输入新的书名"
                class="focus-ring mt-2 h-10 w-full rounded border border-[#D8D4CC] bg-white/80 px-3 text-sm text-[#1A1918] placeholder:text-[#9A968F] disabled:opacity-60"
              />
            </label>

            <div class="mt-2 flex items-center justify-between gap-3 text-[11px] text-[#8C8881]">
              <span class="truncate" :title="book.fileName">原文件：{{ book.fileName }}</span>
              <span class="shrink-0 tabular-nums">{{ trimmed.length }}/255</span>
            </div>

            <p v-if="displayError" role="alert" class="mt-3 text-xs leading-5 text-[#8B4940]">{{ displayError }}</p>

            <div class="mt-7 flex justify-end gap-3">
              <button
                type="button"
                class="focus-ring h-10 rounded border border-[#E5E2DC] px-4 text-sm text-[#7A7770] hover:text-[#1A1918] disabled:opacity-40"
                :disabled="busy"
                @click="cancel"
              >
                取消
              </button>
              <button
                type="submit"
                class="focus-ring flex h-10 items-center gap-2 rounded bg-[#1A1918] px-5 text-sm text-white disabled:opacity-50"
                :disabled="!canSubmit"
              >
                <span v-if="busy" class="size-3 animate-spin rounded-full border border-white/35 border-t-white" aria-hidden="true" />
                {{ busy ? '保存中' : '保存' }}
              </button>
            </div>
          </form>
        </section>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.modal-enter-active,
.modal-leave-active {
  transition: opacity 140ms ease;
}

.modal-enter-from,
.modal-leave-to {
  opacity: 0;
}
</style>
