<script setup lang="ts">
import { ref, watch } from 'vue'
import { FileUp, LoaderCircle, X } from 'lucide-vue-next'
import { useMutation, useQueryClient } from '@tanstack/vue-query'

import { ApiError } from '@/shared/api/api-error'

import { bookApi } from './book-api'

const props = defineProps<{
  open: boolean
  initialFile?: File | null
}>()

const emit = defineEmits<{
  close: []
  uploaded: []
}>()

const queryClient = useQueryClient()
const dialog = ref<HTMLDialogElement | null>(null)
const input = ref<HTMLInputElement | null>(null)
const file = ref<File | null>(null)
const dragging = ref(false)
const errorMessage = ref('')

const uploadMutation = useMutation({
  mutationFn: (selected: File) => bookApi.upload(selected),
  onSuccess: async () => {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: ['books'] }),
      queryClient.invalidateQueries({ queryKey: ['book-details'] }),
    ])
    file.value = null
    errorMessage.value = ''
    emit('uploaded')
    emit('close')
  },
  onError: (error) => {
    errorMessage.value = error instanceof ApiError ? error.message : '上传失败，请稍后重试'
  },
})

watch(
  () => props.open,
  (open) => {
    if (open) {
      selectFile(props.initialFile ?? undefined)
    }
    if (open && !dialog.value?.open) {
      dialog.value?.showModal()
    } else if (!open && dialog.value?.open) {
      dialog.value.close()
    }
  },
)

function close(): void {
  if (!uploadMutation.isPending.value) {
    emit('close')
  }
}

function chooseFile(): void {
  input.value?.click()
}

function selectFile(candidate: File | undefined): void {
  errorMessage.value = ''
  file.value = null
  if (!candidate) {
    return
  }
  if (!candidate.name.toLowerCase().endsWith('.epub')) {
    errorMessage.value = '只支持 EPUB 文件'
    return
  }
  if (candidate.size > 20 * 1024 * 1024) {
    errorMessage.value = '文件不能超过 20 MB'
    return
  }
  file.value = candidate
}

function onFileInput(event: Event): void {
  const target = event.target as HTMLInputElement
  selectFile(target.files?.[0])
  target.value = ''
}

function onDrop(event: DragEvent): void {
  dragging.value = false
  selectFile(event.dataTransfer?.files[0])
}

function upload(): void {
  if (file.value) {
    uploadMutation.mutate(file.value)
  }
}
</script>

<template>
  <Teleport to="body">
    <dialog
      ref="dialog"
      class="m-auto w-[min(520px,calc(100vw-2rem))] rounded-2xl border border-ink-950/10 bg-paper-50 p-0 text-ink-950 shadow-[0_28px_90px_rgba(24,34,29,0.26)] backdrop:bg-ink-950/35"
      @cancel.prevent="close"
    >
      <div class="flex items-start justify-between border-b border-ink-950/8 px-6 py-5">
        <div>
          <p class="text-xs font-semibold uppercase tracking-[0.16em] text-sage-600">EPUB</p>
          <h2 class="mt-1 text-xl font-semibold tracking-[-0.025em]">上传到书架</h2>
        </div>
        <button
          type="button"
          class="focus-ring rounded-lg p-2 text-ink-600 hover:bg-paper-200"
          aria-label="关闭上传窗口"
          @click="close"
        >
          <X :size="19" />
        </button>
      </div>

      <div class="p-6">
        <input ref="input" type="file" class="hidden" accept=".epub,application/epub+zip" @change="onFileInput" />
        <button
          type="button"
          class="focus-ring grid w-full place-items-center rounded-2xl border border-dashed px-6 py-10 text-center transition"
          :class="dragging ? 'border-sage-600 bg-sage-100' : 'border-ink-950/18 bg-white hover:border-ink-950/35'"
          @click="chooseFile"
          @dragenter.prevent="dragging = true"
          @dragover.prevent="dragging = true"
          @dragleave.prevent="dragging = false"
          @drop.prevent="onDrop"
        >
          <span class="grid size-12 place-items-center rounded-xl bg-sage-100 text-sage-600">
            <FileUp :size="23" :stroke-width="1.8" />
          </span>
          <span class="mt-4 block text-sm font-semibold text-ink-950">
            {{ file ? file.name : '选择或拖入 EPUB' }}
          </span>
          <span class="mt-1.5 block text-xs text-ink-600">
            {{ file ? `${(file.size / 1024 / 1024).toFixed(1)} MB` : '单个文件，最大 20 MB' }}
          </span>
        </button>

        <p v-if="errorMessage" role="alert" class="mt-4 rounded-xl bg-danger-100 px-3.5 py-3 text-sm text-[#8b3434]">
          {{ errorMessage }}
        </p>

        <div class="mt-6 flex justify-end gap-2">
          <button
            type="button"
            class="focus-ring rounded-lg px-4 py-2.5 text-sm font-semibold text-ink-600 hover:bg-paper-200"
            @click="close"
          >
            取消
          </button>
          <button
            type="button"
            :disabled="!file || uploadMutation.isPending.value"
            class="focus-ring inline-flex min-w-28 items-center justify-center gap-2 rounded-lg bg-ink-950 px-4 py-2.5 text-sm font-semibold text-paper-50 disabled:opacity-55"
            @click="upload"
          >
            <LoaderCircle v-if="uploadMutation.isPending.value" :size="16" class="animate-spin" />
            {{ uploadMutation.isPending.value ? '上传中' : '上传' }}
          </button>
        </div>
      </div>
    </dialog>
  </Teleport>
</template>
