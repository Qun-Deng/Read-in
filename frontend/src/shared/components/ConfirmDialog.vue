<script setup lang="ts">
import { ref, watch } from 'vue'

const props = withDefaults(
  defineProps<{
    open: boolean
    title: string
    description: string
    confirmLabel?: string
    busy?: boolean
    destructive?: boolean
  }>(),
  {
    confirmLabel: '确认',
    busy: false,
    destructive: false,
  },
)

const emit = defineEmits<{
  cancel: []
  confirm: []
}>()

const dialog = ref<HTMLDialogElement | null>(null)

watch(
  () => props.open,
  (open) => {
    if (open && !dialog.value?.open) {
      dialog.value?.showModal()
    } else if (!open && dialog.value?.open) {
      dialog.value.close()
    }
  },
)
</script>

<template>
  <Teleport to="body">
    <dialog
      ref="dialog"
      class="m-auto w-[min(430px,calc(100vw-2rem))] rounded-2xl border border-ink-950/10 bg-paper-50 p-0 text-ink-950 shadow-[0_28px_90px_rgba(24,34,29,0.26)] backdrop:bg-ink-950/35"
      @cancel.prevent="emit('cancel')"
    >
      <div class="p-6">
        <h2 class="text-lg font-semibold tracking-[-0.02em]">{{ title }}</h2>
        <p class="mt-2 text-sm leading-6 text-ink-600">{{ description }}</p>
        <div class="mt-6 flex justify-end gap-2">
          <button
            type="button"
            class="focus-ring rounded-lg px-4 py-2.5 text-sm font-semibold text-ink-600 hover:bg-paper-200"
            @click="emit('cancel')"
          >
            取消
          </button>
          <button
            type="button"
            :disabled="busy"
            class="focus-ring rounded-lg px-4 py-2.5 text-sm font-semibold text-white disabled:opacity-60"
            :class="destructive ? 'bg-[#9f3f3f]' : 'bg-ink-950'"
            @click="emit('confirm')"
          >
            {{ busy ? '处理中' : confirmLabel }}
          </button>
        </div>
      </div>
    </dialog>
  </Teleport>
</template>
