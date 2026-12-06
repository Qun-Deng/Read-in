<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ArrowLeft, ChevronLeft, ChevronRight, LoaderCircle } from 'lucide-vue-next'
import { useRoute, useRouter } from 'vue-router'

import { ApiError } from '@/shared/api/api-error'

import { EpubEngine } from './engine/EpubEngine'
import { getDownloadUrl } from './readerApi'

const route = useRoute()
const router = useRouter()
const bookId = Number(route.params.bookId)
const viewer = ref<HTMLElement | null>(null)
const loading = ref(true)
const errorMessage = ref('')
let engine: EpubEngine | null = null

onMounted(async () => {
  await nextTick()
  if (!viewer.value || !Number.isFinite(bookId) || bookId <= 0) {
    loading.value = false
    errorMessage.value = '书籍地址无效'
    return
  }

  try {
    const url = await getDownloadUrl(bookId)
    const nextEngine = new EpubEngine()
    await nextEngine.open(url, viewer.value)
    engine?.destroy()
    engine = nextEngine
    loading.value = false
  } catch (error) {
    loading.value = false
    errorMessage.value = error instanceof ApiError ? error.message : '无法打开这本书'
  }
})

onBeforeUnmount(() => {
  engine?.destroy()
  engine = null
})

async function nextPage(): Promise<void> {
  await engine?.next()
}

async function previousPage(): Promise<void> {
  await engine?.prev()
}

async function exitReader(): Promise<void> {
  await router.push('/')
}

function retry(): void {
  window.location.reload()
}
</script>

<template>
  <main class="flex h-[100dvh] flex-col overflow-hidden bg-[#FCFBF9] text-[#1A1918]">
    <header class="flex h-14 shrink-0 items-center justify-between border-b border-[#E5E2DC] px-5">
      <div class="flex items-center gap-3">
        <button type="button" class="focus-ring grid size-9 place-items-center rounded hover:bg-[#F3F1EC]" aria-label="返回书架" @click="exitReader">
          <ArrowLeft :size="18" aria-hidden="true" />
        </button>
        <p class="font-serif text-lg">阅读器</p>
      </div>
      <span class="text-[10px] tracking-[0.14em] text-[#8C8881]">READING</span>
    </header>

    <section class="relative min-h-0 flex-1">
      <div ref="viewer" class="absolute inset-y-0 left-1/2 w-[70%] max-w-[860px] -translate-x-1/2" aria-label="EPUB 阅读区域" />

      <div v-if="loading" class="absolute inset-0 z-20 grid place-items-center bg-[#FCFBF9]" role="status">
        <div class="text-center">
          <LoaderCircle class="mx-auto animate-spin" :size="25" aria-hidden="true" />
          <p class="mt-3 text-xs tracking-[0.12em] text-[#7A7770]">正在打开书页</p>
        </div>
      </div>

      <div v-else-if="errorMessage" class="absolute inset-0 z-20 grid place-items-center bg-[#FCFBF9] px-6" role="alert">
        <div class="max-w-sm text-center">
          <p class="font-serif text-2xl">这本书暂时无法打开</p>
          <p class="mt-3 text-sm text-[#7A7770]">{{ errorMessage }}</p>
          <button type="button" class="focus-ring mt-6 rounded bg-[#1A1918] px-5 py-2.5 text-sm text-white" @click="retry">重试</button>
        </div>
      </div>

      <button
        v-if="!loading && !errorMessage"
        type="button"
        class="focus-ring absolute inset-y-0 left-0 z-10 grid w-[15%] place-items-center text-[#8C8881] opacity-0 transition hover:opacity-100 focus:opacity-100"
        aria-label="上一页"
        @click="engine?.prev()"
      >
        <ChevronLeft :size="24" aria-hidden="true" />
      </button>
      <button
        v-if="!loading && !errorMessage"
        type="button"
        class="focus-ring absolute inset-y-0 right-0 z-10 grid w-[15%] place-items-center text-[#8C8881] opacity-0 transition hover:opacity-100 focus:opacity-100"
        aria-label="下一页"
        @click="engine?.next()"
      >
        <ChevronRight :size="24" aria-hidden="true" />
      </button>
    </section>
  </main>
</template>
