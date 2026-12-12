<script setup lang="ts">
import { computed, ref } from 'vue'
import { ChevronDown, LoaderCircle } from 'lucide-vue-next'

import type { AssistantStep } from '@/features/assistant/assistantApi'

const props = defineProps<{
  steps: AssistantStep[]
  streaming?: boolean
  liveNote?: string
  evidenceCount?: number
  testId?: string
}>()

const expanded = ref(false)

const TOOL_NAME_LABELS: Record<string, string> = {
  search_passages: '检索原文',
  read_chapter: '翻阅章节',
  get_book_outline: '梳理章节脉络',
  search_notes_and_reflections: '查阅个人笔记',
  explore_knowledge_graph: '探索知识图谱',
  get_reading_state: '查看阅读进度',
  propose_note_or_reflection: '起草笔记建议',
  propose_graph_link: '生成图谱关联',
  propose_plan_adjustment: '调整阅读计划',
  lookup_wikipedia: '查询百科背景',
  search_web_background: '联网查背景',
  lookup_open_library: '查询书目信息',
}

function humanizeText(raw?: string): string {
  if (!raw) return ''
  let text = raw.trim()
  for (const [toolId, label] of Object.entries(TOOL_NAME_LABELS)) {
    if (text.includes(toolId)) {
      text = text.replaceAll(toolId, label)
    }
  }
  return text
}

const visibleSteps = computed(() => (
  props.steps
    .map((step) => ({
      ...step,
      displayText: humanizeText(step.summary) || humanizeText(step.label),
    }))
    .filter((step) => Boolean(step.displayText))
))

const latestStepText = computed(() => {
  const last = visibleSteps.value[visibleSteps.value.length - 1]
  if (last) return last.displayText
  return humanizeText(props.liveNote) || '正在思考…'
})

const collapsedSummary = computed(() => {
  const count = visibleSteps.value.length
  const parts: string[] = []
  if (count > 0) parts.push(`已检索 ${count} 步`)
  if (props.evidenceCount && props.evidenceCount > 0) parts.push(`${props.evidenceCount} 条依据`)
  return parts.join(' · ')
})

const shouldRender = computed(() => (
  Boolean(props.streaming) || visibleSteps.value.length > 0
))

function formatDuration(ms?: number): string {
  if (ms == null || !Number.isFinite(ms) || ms <= 0) return ''
  if (ms < 1000) return `${Math.round(ms)}ms`
  return `${(ms / 1000).toFixed(1)}s`
}
</script>

<template>
  <div v-if="shouldRender" class="mt-1.5 mb-2 text-left" :data-testid="testId ?? 'agent-trace-bar'">
    <button
      type="button"
      class="focus-ring inline-flex max-w-full items-center gap-1.5 rounded-full border border-[#EAE6DE] bg-[#F8F6F2] px-2.5 py-0.5 text-[11px] text-[#7A7770] transition-colors hover:border-[#D8D3C9] hover:text-[#3F3D39] disabled:cursor-default"
      :aria-expanded="visibleSteps.length > 0 ? expanded : undefined"
      :disabled="visibleSteps.length === 0"
      data-testid="agent-trace-toggle"
      @click="visibleSteps.length > 0 && (expanded = !expanded)"
    >
      <LoaderCircle
        v-if="streaming"
        :size="11"
        class="shrink-0 animate-spin text-[#B8894A]"
        aria-hidden="true"
      />
      <span
        v-else
        class="size-1.5 shrink-0 rounded-full bg-[#B8894A]/75"
        aria-hidden="true"
      />
      <span class="truncate">
        {{ streaming ? latestStepText : collapsedSummary }}
      </span>
      <ChevronDown
        v-if="visibleSteps.length > 0"
        :size="11"
        class="shrink-0 text-[#9A968F] transition-transform duration-150"
        :class="expanded ? 'rotate-180' : ''"
        aria-hidden="true"
      />
    </button>

    <ol
      v-if="expanded && visibleSteps.length > 0"
      class="mt-1.5 ml-2 space-y-1 border-l border-[#E5E2DC] pl-3"
      aria-label="检索轨迹"
      data-testid="agent-trace-timeline"
    >
      <li
        v-for="(step, idx) in visibleSteps"
        :key="`${step.node}-${idx}`"
        class="flex items-center justify-between gap-3 text-[11px] leading-5 text-[#6F6C65]"
      >
        <span class="flex min-w-0 items-center gap-1.5">
          <span class="size-1 shrink-0 rounded-full bg-[#C7BFB2]" aria-hidden="true" />
          <span class="truncate">{{ step.displayText }}</span>
        </span>
        <span v-if="formatDuration(step.durationMs)" class="shrink-0 tabular-nums text-[10px] text-[#9A968F]">
          {{ formatDuration(step.durationMs) }}
        </span>
      </li>
    </ol>
  </div>
</template>
