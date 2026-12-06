<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { BookOpen, LoaderCircle, Send, Square, X } from 'lucide-vue-next'

import type { ParseJobStatus } from '@/features/book/types'
import { streamChapterReview, type ChapterAnswer, type ChapterRequest } from '@/features/review/chapterApi'
import { ApiError } from '@/shared/api/api-error'

const props = defineProps<{
  bookId: number
  spineIndex: number
  chapterTitle: string
  parseStatus: ParseJobStatus | null
}>()
const emit = defineEmits<{ close: []; jump: [] }>()
const dialog = ref<HTMLDialogElement>()
const thought = ref('')
const partial = ref('')
const error = ref('')
const answer = shallowRef<ChapterAnswer>()
const active = shallowRef<AbortController>()
const citations = computed(() => answer.value?.citations.filter(c => c.spineIndex === props.spineIndex) ?? [])
let lastRequest: ChapterRequest | undefined

onMounted(() => dialog.value?.showModal())
onBeforeUnmount(() => {
  active.value?.abort()
  dialog.value?.close()
})

function stop() {
  active.value?.abort()
  active.value = undefined
  partial.value = ''
  error.value = '已停止生成'
}

async function submit() {
  if (active.value || props.parseStatus !== 'READY') return
  const question = thought.value.trim() || '请用中文回顾本章的核心观点，并提出一个值得继续思考的问题。'
  if (lastRequest?.question !== question) {
    lastRequest = {
      question,
      requestId: crypto.randomUUID(),
      reviewSpineIndex: props.spineIndex,
      sessionId: answer.value?.sessionId,
    }
  }
  const controller = new AbortController()
  active.value = controller
  answer.value = undefined
  error.value = ''
  partial.value = ''
  try {
    const result = await streamChapterReview(props.bookId, lastRequest, controller.signal, text => {
      if (!controller.signal.aborted) partial.value += text
    })
    if (!controller.signal.aborted) answer.value = result
  } catch (cause) {
    if (controller.signal.aborted) return
    const code = cause instanceof ApiError ? cause.code : 0
    error.value = code === 504 ? '生成超时，请重试。'
      : code === 409 ? '章节暂不可用，请稍后再试。' : '章节回顾未完成，请重试。'
  } finally {
    if (active.value === controller) active.value = undefined
  }
}
</script>

<template>
  <dialog ref="dialog" aria-labelledby="review-heading" class="fixed inset-y-0 right-0 left-auto m-0 h-dvh max-h-dvh w-full max-w-[440px] border-l border-[#E5E2DC] bg-[#FCFBF9] text-[#1A1918] backdrop:bg-[#1A1918]/20"
    @cancel.prevent="emit('close')" @click.self="emit('close')">
    <div class="flex h-full flex-col">
      <header class="flex items-center justify-between gap-3 border-b border-[#E5E2DC] px-6 py-5">
        <div class="min-w-0">
          <h2 id="review-heading" class="font-serif text-2xl">章节回顾</h2>
          <p class="mt-1 truncate text-sm text-[#7A7770]">{{ chapterTitle || '当前章节' }}</p>
        </div>
        <button class="focus-ring grid size-9 shrink-0 place-items-center" aria-label="关闭章节回顾" @click="emit('close')"><X :size="18" /></button>
      </header>
      <div class="min-h-0 flex-1 overflow-y-auto px-6 py-6">
        <p v-if="parseStatus !== 'READY'" role="status" class="text-sm text-[#7A7770]">
          {{ parseStatus === 'FAILED' ? '书籍解析失败，请返回书架重试。' : '书籍解析中，暂时无法回顾。' }}
        </p>
        <template v-else>
          <form @submit.prevent="submit">
            <label class="block text-sm" for="thought">我的想法</label>
            <textarea id="thought" v-model="thought" rows="3" maxlength="4000" :disabled="!!active"
              class="focus-ring mt-3 block w-full resize-y rounded border border-[#E5E2DC] p-3 text-base leading-7 placeholder:text-[#7A7770]"
              placeholder="读到这里，你在想什么？（可选）" />
            <div class="mt-3 flex flex-wrap items-center justify-between gap-2">
              <span class="text-xs text-[#7A7770]">含本章未读部分</span>
              <button v-if="active" type="button" class="focus-ring flex items-center gap-2 rounded border border-[#E5E2DC] px-4 py-2 text-sm" @click="stop">
                <Square :size="14" /> 停止生成
              </button>
              <button v-else type="submit" class="focus-ring flex items-center gap-2 rounded bg-[#1A1918] px-4 py-2 text-sm text-[#FCFBF9]">
                <Send :size="14" /> {{ error ? '重试' : '回顾整章' }}
              </button>
            </div>
          </form>
          <p v-if="error" class="mt-6 text-sm text-[#7A7770]" role="alert">{{ error }}</p>
          <div v-else-if="active || answer" class="mt-7 border-t border-[#E5E2DC] pt-6">
            <p v-if="active" role="status" class="mb-3 flex items-center gap-2 text-xs text-[#7A7770]">
              <LoaderCircle class="animate-spin" :size="14" /> 正在生成
            </p>
            <p class="whitespace-pre-wrap font-serif text-lg leading-8 [overflow-wrap:anywhere]">{{ answer?.answer ?? partial }}</p>
            <section v-if="citations.length" class="mt-6" aria-label="原文引用">
              <h3 class="text-xs text-[#7A7770]">原文引用</h3>
              <blockquote v-for="citation in citations" :key="citation.label" class="mt-3 border-l-2 border-[#D2CEC5] pl-3 text-sm leading-6 [overflow-wrap:anywhere]">
                [{{ citation.label }}] {{ citation.excerpt }}
              </blockquote>
              <button class="focus-ring mt-5 flex items-center gap-2 text-sm" @click="emit('jump')">
                <BookOpen :size="16" /> 回到本章开头
              </button>
            </section>
          </div>
        </template>
      </div>
    </div>
  </dialog>
</template>
