<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { BookOpen, LoaderCircle, Send, Square } from 'lucide-vue-next'

import type { ParseJobStatus } from '@/features/book/types'
import { streamChapterReview, type ChapterAnswer, type ChapterRequest } from '@/features/review/chapterApi'
import { ApiError } from '@/shared/api/api-error'

const props = defineProps<{
  bookId: number
  spineIndex: number
  chapterTitle: string
  parseStatus: ParseJobStatus | null
}>()
const emit = defineEmits<{ jump: [] }>()
const thought = ref('')
const partial = ref('')
const error = ref('')
const answer = shallowRef<ChapterAnswer>()
const active = shallowRef<AbortController>()
const citations = computed(() => answer.value?.citations.filter(c => c.spineIndex === props.spineIndex) ?? [])
let lastRequest: ChapterRequest | undefined

function stop() {
  active.value?.abort()
  active.value = undefined
  error.value = '已停止生成'
}

watch(() => [props.bookId, props.spineIndex], () => {
  stop()
  lastRequest = undefined
  thought.value = ''
  partial.value = ''
  answer.value = undefined
  error.value = ''
})

async function submit() {
  if (active.value || props.parseStatus !== 'READY') return
  const question = thought.value.trim() || '请用中文回顾本章的核心观点，并提出一个值得继续思考的问题。'
  if (lastRequest?.question !== question) {
    partial.value = ''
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
  let received = ''
  try {
    const result = await streamChapterReview(props.bookId, lastRequest, controller.signal, (text) => {
      if (!controller.signal.aborted && text) {
        received += text
        partial.value = received
      }
    })
    if (!controller.signal.aborted) {
      answer.value = result
      partial.value = ''
    }
  } catch (cause) {
    if (controller.signal.aborted) return
    const code = cause instanceof ApiError ? cause.code : 0
    error.value = code === 504 ? '生成超时，请重试。'
      : code === 409 ? '章节暂不可用，请稍后再试。' : '章节回顾未完成，请重试。'
  } finally {
    if (active.value === controller) active.value = undefined
  }
}

onBeforeUnmount(() => active.value?.abort())
</script>

<template>
  <div class="min-h-0 flex-1 overflow-y-auto px-5 py-5">
    <div class="border-b border-[#E5E2DC] pb-4">
      <p class="text-[10px] tracking-[0.12em] text-[#8C8881]">CURRENT CHAPTER</p>
      <p class="mt-2 truncate font-serif text-xl">{{ chapterTitle || '当前章节' }}</p>
    </div>

    <p v-if="parseStatus !== 'READY'" class="mt-6 text-sm text-[#7A7770]" role="status">
      {{ parseStatus === 'FAILED' ? '书籍解析失败，请返回书架重试。' : '书籍解析中，暂时无法回顾。' }}
    </p>
    <template v-else>
      <form class="mt-5" @submit.prevent="submit">
        <label class="block text-sm" for="chapter-thought">我的想法</label>
        <textarea
          id="chapter-thought"
          v-model="thought"
          rows="4"
          maxlength="4000"
          :disabled="!!active"
          class="focus-ring mt-3 block w-full resize-y border border-[#E5E2DC] bg-transparent p-3 text-base leading-7 placeholder:text-[#7A7770]"
          placeholder="读到这里，你在想什么？（可选）"
        />
        <div class="mt-3 flex flex-wrap items-center justify-between gap-2">
          <span class="text-xs text-[#7A7770]">含本章未读部分</span>
          <button v-if="active" type="button" class="focus-ring flex items-center gap-2 rounded border border-[#E5E2DC] px-4 py-2 text-sm" @click="stop">
            <Square :size="14" aria-hidden="true" /> 停止生成
          </button>
          <button v-else type="submit" class="focus-ring flex items-center gap-2 rounded bg-[#1A1918] px-4 py-2 text-sm text-[#FCFBF9]">
            <Send :size="14" aria-hidden="true" /> {{ error ? '重试' : '回顾整章' }}
          </button>
        </div>
      </form>

      <p v-if="error" class="mt-6 text-sm text-[#7A7770]" role="alert">{{ error }}</p>
      <div v-if="active || answer || partial" class="mt-7 border-t border-[#E5E2DC] pt-6">
        <p v-if="error && partial" class="mb-3 text-xs text-[#75664e]">未完成的回答</p>
        <p v-if="active" role="status" class="mb-3 flex items-center gap-2 text-xs text-[#7A7770]">
          <LoaderCircle class="animate-spin" :size="14" aria-hidden="true" /> 正在生成
        </p>
        <p class="whitespace-pre-wrap font-serif text-lg leading-8 [overflow-wrap:anywhere]">{{ answer?.answer ?? partial }}</p>
        <section v-if="citations.length" class="mt-6" aria-label="原文引用">
          <h3 class="text-xs text-[#7A7770]">原文引用</h3>
          <blockquote v-for="citation in citations" :key="citation.label" class="mt-3 border-l-2 border-[#D2CEC5] pl-3 text-sm leading-6 [overflow-wrap:anywhere]">
            [{{ citation.label }}] {{ citation.excerpt }}
          </blockquote>
          <button type="button" class="focus-ring mt-5 flex items-center gap-2 text-sm" @click="emit('jump')">
            <BookOpen :size="16" aria-hidden="true" /> 回到本章开头
          </button>
        </section>
      </div>
    </template>
  </div>
</template>
