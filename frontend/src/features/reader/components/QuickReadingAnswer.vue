<script setup lang="ts">
import { computed } from 'vue'
import { ArrowUpRight, BookOpen, History, Library, LoaderCircle, MessageCircle, Quote, ShieldCheck, X } from 'lucide-vue-next'
import type { ReadingAgentDone } from '@/features/agent/agentApi'
import type { AssistantCitation } from '@/features/assistant/assistantApi'
import MarkdownContent from '@/shared/markdown/MarkdownContent.vue'
import type { ReadingBrief } from '../readingBrief'

const props = defineProps<{
  brief: ReadingBrief
  bookId: number
  answer: ReadingAgentDone | null
  partial: string
  error: string
  ended: boolean
}>()
const emit = defineEmits<{
  close: []
  expand: []
  link: []
  retry: []
  preview: [source: AssistantCitation]
}>()
const sources = computed(() => props.answer?.citations.filter(c => c.bookId === props.bookId) ?? [])
const title = computed(() => props.brief.kind === 'resume' ? props.brief.chapter : props.brief.selection.quoteText)
function sourceByLabel(label: string) {
  return sources.value.find(source => source.label === label && (source.spineIndex || source.cfi))
}
function previewLabel(label: string) {
  const source = sourceByLabel(label)
  if (source) emit('preview', source)
}
</script>

<template>
  <div class="flex min-h-0 flex-1 flex-col" data-testid="reading-brief">
    <header class="flex items-center justify-between gap-3 px-5 pt-3">
      <div class="flex items-center gap-2 text-xs text-[var(--accent)]">
        <History v-if="brief.kind === 'resume'" :size="16" />
        <BookOpen v-else-if="brief.kind === 'person'" :size="16" />
        <Quote v-else :size="15" />
        {{ brief.kind === 'resume' ? `续读回顾 · 相隔 ${brief.days} 天` : brief.kind === 'person' ? '人物回查' : '选句解读' }}
      </div>
      <button class="focus-ring -mr-2 grid size-8 place-items-center rounded hover:bg-black/5" type="button"
        aria-label="关闭短答" @click="emit('close')"><X :size="17" /></button>
    </header>
    <div data-chat-scroll class="min-h-0 overflow-y-auto px-5 pb-4">
      <h2 id="companion-heading" class="mb-2 line-clamp-2 break-words font-serif text-lg leading-7">{{ title }}</h2>
      <p v-if="partial && !answer" class="mb-2 whitespace-pre-wrap break-words text-sm leading-6">{{ partial }}</p>
      <div v-if="error" role="alert" class="text-sm leading-6">
        {{ error }}
        <button class="focus-ring ml-1 underline underline-offset-4" type="button" @click="emit('retry')">
          {{ ended ? '重新生成' : '重试' }}
        </button>
      </div>
      <MarkdownContent v-else-if="answer" :content="answer.content" size="compact"
        class="brief-answer" :hide-unknown-citations="true"
        :resolve-citation="label => sourceByLabel(label) ? { ariaLabel: '查看依据 ' + label } : undefined"
        @citation-click="previewLabel" />
      <p v-else-if="!partial" role="status" class="flex items-center gap-2 py-2 text-sm opacity-75">
        <LoaderCircle :size="15" class="animate-spin" />
        {{ brief.kind === 'resume' ? '正在整理此前的阅读片段…' : '正在回看前文…' }}
      </p>
      <div v-if="sources.length" class="mt-3 space-y-2">
        <button v-for="source in sources" :key="source.label" type="button"
          class="focus-ring block w-full border-l-2 border-[var(--accent)] pl-3 text-left text-xs leading-5 hover:underline"
          :disabled="!source.spineIndex && !source.cfi" @click="emit('preview', source)">
          <span class="flex items-center gap-1 text-[var(--accent)]">
            <span class="truncate">[{{ source.label }}] {{ source.type === 'NOTE' ? '我的划线' : source.chapterTitle || '书中原文' }}</span>
            <ArrowUpRight v-if="source.spineIndex || source.cfi" class="shrink-0" :size="13" />
          </span>
          <span v-if="brief.kind !== 'person'" class="line-clamp-2 break-words opacity-85">{{ source.excerpt }}</span>
        </button>
      </div>
    </div>
    <footer class="flex shrink-0 items-center justify-between gap-2 border-t border-current/10 px-5 py-3">
      <span class="inline-flex items-center gap-1 text-xs opacity-75"><ShieldCheck :size="14" />已读防剧透</span>
      <div v-if="answer" class="flex flex-wrap items-center justify-end gap-2">
        <button v-if="sources.some(c => c.type === 'PASSAGE') || (brief.kind === 'explain' && title.length >= 2 && title.length <= 150)" type="button"
          class="focus-ring inline-flex items-center gap-1 py-2 text-xs text-[var(--accent)]"
          @click="emit('link')"><Library :size="14" />跨书联想</button>
        <button type="button" class="focus-ring inline-flex items-center gap-2 rounded bg-[var(--ink)] px-3 py-2 text-xs text-[var(--paper)]"
          @click="emit('expand')"><MessageCircle :size="14" />继续追问</button>
      </div>
      <button v-else class="focus-ring py-2 text-xs" type="button" @click="emit('close')">{{ error ? '返回阅读' : '停止生成' }}</button>
    </footer>
  </div>
</template>

<style scoped>
.brief-answer, .brief-answer :deep(:is(h1, h2, h3, h4, strong)) { color: inherit; }
</style>
