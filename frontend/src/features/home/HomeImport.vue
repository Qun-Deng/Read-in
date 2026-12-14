<script setup lang="ts">
import { onBeforeUnmount, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useQueryClient } from '@tanstack/vue-query'
import { BookOpen, LoaderCircle, Upload } from 'lucide-vue-next'

import { uploadBook } from '@/features/book/book-api'
import { validateEpubFile } from '@/features/book/book-file'
import { ApiError } from '@/shared/api/api-error'

defineProps<{ sample?: boolean }>()
const router = useRouter()
const cache = useQueryClient()
const input = ref<HTMLInputElement>()
const busy = ref<'sample' | 'upload' | null>(null)
const error = ref('')
let left = false
onBeforeUnmount(() => { left = true })

async function sampleBook() {
  const response = await fetch('/night-library.epub')
  if (!response.ok) throw new Error('Sample unavailable')
  const data = await response.blob()
  if (data.type.startsWith('text/')) throw new Error('Sample unavailable')
  return new File([data], '夜的图书馆.epub', { type: 'application/epub+zip' })
}

async function open(file?: File) {
  if (busy.value) return
  error.value = ''
  busy.value = file ? 'upload' : 'sample'
  try {
    const epub = file ?? await sampleBook()
    if (left) return
    const invalid = validateEpubFile(epub)
    if (invalid) {
      error.value = invalid
      return
    }
    const added = await uploadBook(epub)
    for (const key of ['home', 'bookshelf', 'plan-candidate-books']) {
      void cache.invalidateQueries({ queryKey: [key], refetchType: 'none' })
    }
    if (!left) await router.push({ name: 'reader', params: { bookId: added.id } })
  } catch (e) {
    error.value = e instanceof ApiError ? e.userMessage : '暂时未能打开这本书，请重试。'
    if (e instanceof ApiError && e.code === 409) void cache.invalidateQueries({ queryKey: ['home'] })
  } finally {
    busy.value = null
  }
}

function choose() {
  const file = input.value?.files?.[0]
  if (input.value) input.value.value = ''
  if (file) void open(file)
}
</script>

<template>
  <div>
    <div class="flex flex-wrap items-center gap-3">
      <input ref="input" class="hidden" aria-label="选择 EPUB 文件" type="file" accept=".epub,application/epub+zip" @change="choose" />
      <button v-if="sample" type="button" :disabled="!!busy"
        class="focus-ring inline-flex h-11 items-center gap-2 rounded bg-[#284f42] px-5 text-sm text-white hover:bg-[#1d4034] disabled:opacity-60" @click="open()">
        <LoaderCircle v-if="busy === 'sample'" class="animate-spin" :size="16" />
        <BookOpen v-else :size="16" />{{ busy === 'sample' ? '正在打开…' : '打开示例书' }}
      </button>
      <button type="button" :disabled="!!busy"
        class="focus-ring inline-flex items-center gap-2 rounded border border-[#CACBC4] text-[#34493F] hover:bg-[#F0F2EE] disabled:opacity-60"
        :class="sample ? 'h-11 px-5 text-sm' : 'h-9 px-3.5 text-xs'" @click="input?.click()">
        <LoaderCircle v-if="busy === 'upload'" class="animate-spin" :size="15" /><Upload v-else :size="15" />
        {{ busy === 'upload' ? '正在上传…' : '上传 EPUB' }}
      </button>
    </div>
    <p v-if="error" role="alert" class="mt-2 max-w-sm text-xs leading-5 text-[#924438]">{{ error }}</p>
  </div>
</template>
