<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { X } from 'lucide-vue-next'

const props = withDefaults(defineProps<{
  open: boolean
  contained?: boolean
  title: string
  description?: string
  confirmLabel?: string
  busy?: boolean
  error?: string
}>(), {
  description: '',
  confirmLabel: '确认',
  busy: false,
  error: '',
})

const emit = defineEmits<{
  cancel: []
  confirm: []
}>()

const dialog = ref<HTMLElement | null>(null)
const cancelButton = ref<HTMLButtonElement | null>(null)
let previousFocus: HTMLElement | null = null
let previousOverflow = ''

function cancel(): void {
  if (!props.busy) emit('cancel')
}

function onKeydown(event: KeyboardEvent): void {
  if (!props.open) return
  if (event.key === 'Escape') {
    event.preventDefault()
    cancel()
    return
  }
  if (event.key !== 'Tab' || !dialog.value) return
  const focusable = [...dialog.value.querySelectorAll<HTMLElement>('button:not(:disabled)')]
  if (focusable.length === 0) return
  const first = focusable[0]!
  const last = focusable.at(-1)!
  if (event.shiftKey && document.activeElement === first) {
    event.preventDefault()
    last.focus()
  } else if (!event.shiftKey && document.activeElement === last) {
    event.preventDefault()
    first.focus()
  }
}

function activate(): void {
  previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null
  previousOverflow = document.body.style.overflow
  document.body.style.overflow = 'hidden'
  document.addEventListener('keydown', onKeydown)
  void nextTick(() => cancelButton.value?.focus())
}

function cleanup(): void {
  document.removeEventListener('keydown', onKeydown)
  document.body.style.overflow = previousOverflow
}

watch(() => props.open, (open) => {
  cleanup()
  if (open) activate()
  else previousFocus?.focus()
}, { immediate: true })

onBeforeUnmount(cleanup)
</script>

<template>
  <Teleport to="body" :disabled="contained">
    <Transition name="modal">
      <div
        v-if="open"
        class="inset-0 z-50 grid place-items-center overflow-y-auto bg-[#1A1918]/25 px-6"
        :class="contained ? 'absolute' : 'fixed'"
        @mousedown.self="cancel"
      >
        <section
          ref="dialog"
          role="dialog"
          aria-modal="true"
          aria-labelledby="confirm-modal-title"
          :aria-describedby="description ? 'confirm-modal-description' : undefined"
          :aria-busy="busy"
          class="w-full max-w-[420px] rounded border border-[#D8D4CC] bg-[#FCFBF9] p-7 text-[#1A1918]"
        >
          <div class="flex items-start justify-between gap-6">
            <h2 id="confirm-modal-title" class="font-serif text-2xl leading-tight">{{ title }}</h2>
            <button
              type="button"
              class="focus-ring -mr-2 -mt-2 grid size-8 place-items-center rounded text-[#7A7770] hover:text-[#1A1918] disabled:opacity-40"
              :disabled="busy"
              aria-label="关闭确认弹窗"
              @click="cancel"
            >
              <X :size="17" aria-hidden="true" />
            </button>
          </div>
          <p v-if="description" id="confirm-modal-description" class="mt-4 text-sm leading-6 text-[#7A7770]">
            {{ description }}
          </p>
          <p v-if="error" role="alert" class="mt-4 text-xs leading-5 text-[#8B4940]">{{ error }}</p>
          <div class="mt-8 flex justify-end gap-3">
            <button
              ref="cancelButton"
              type="button"
              class="focus-ring h-10 rounded border border-[#E5E2DC] px-4 text-sm text-[#7A7770] hover:text-[#1A1918] disabled:opacity-40"
              :disabled="busy"
              @click="cancel"
            >
              取消
            </button>
            <button
              type="button"
              class="focus-ring flex h-10 items-center gap-2 rounded bg-[#1A1918] px-5 text-sm text-white disabled:opacity-60"
              :disabled="busy"
              @click="emit('confirm')"
            >
              <span v-if="busy" class="size-3 animate-spin rounded-full border border-white/35 border-t-white" aria-hidden="true" />
              {{ busy ? '处理中' : confirmLabel }}
            </button>
          </div>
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
