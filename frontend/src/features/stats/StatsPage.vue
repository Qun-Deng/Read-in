<script setup lang="ts">
import { computed, ref } from 'vue'
import { BookCheck, Clock3, Flame, LoaderCircle, RefreshCw, TimerReset } from 'lucide-vue-next'
import { useQuery } from '@tanstack/vue-query'

import { statsApi } from './stats-api'
import { fillHeatmap, formatDuration, heatLevel, heatmapCells } from './stats-utils'

const range = ref(90)
const ranges = [30, 90, 365]
const heatColors = ['#e7e9e2', '#dcebdd', '#b8d6c0', '#82b091', '#4d7c64']

const summaryQuery = useQuery({
  queryKey: ['reading-summary'],
  queryFn: statsApi.summary,
})

const heatmapQuery = useQuery({
  queryKey: computed(() => ['reading-heatmap', range.value]),
  queryFn: () => statsApi.heatmap(range.value),
})

const summary = computed(() => summaryQuery.data.value)
const days = computed(() => fillHeatmap(heatmapQuery.data.value ?? [], range.value))
const cells = computed(() => heatmapCells(days.value))
const activeDays = computed(() => days.value.filter((day) => day.totalSeconds > 0).length)

const metrics = computed(() => [
  {
    label: '总阅读时长',
    value: formatDuration(summary.value?.totalSeconds ?? 0),
    icon: Clock3,
    tone: 'bg-sage-100 text-sage-600',
  },
  {
    label: '今日阅读',
    value: formatDuration(summary.value?.todaySeconds ?? 0),
    icon: Flame,
    tone: 'bg-accent-100 text-accent-600',
  },
  {
    label: '阅读次数',
    value: `${summary.value?.totalSessions ?? 0} 次`,
    icon: TimerReset,
    tone: 'bg-paper-200 text-ink-800',
  },
  {
    label: '读完书籍',
    value: `${summary.value?.finishedBooks ?? 0} 本`,
    icon: BookCheck,
    tone: 'bg-warning-100 text-[#78632e]',
  },
])
</script>

<template>
  <main class="mx-auto min-h-screen w-full max-w-[1280px] px-5 py-8 sm:px-8 lg:px-12 lg:py-10">
    <header class="flex items-end justify-between border-b border-ink-950/8 pb-7">
      <div>
        <p class="text-xs font-semibold uppercase tracking-[0.18em] text-sage-600">Reading rhythm</p>
        <h1 class="mt-2 text-3xl font-semibold tracking-[-0.035em] text-ink-950">阅读统计</h1>
        <p class="mt-2 text-sm text-ink-600">看见时间如何落在一页页文字上。</p>
      </div>
      <button
        type="button"
        class="focus-ring grid size-10 place-items-center rounded-xl border border-ink-950/10 bg-paper-50 text-ink-600 hover:bg-paper-200"
        aria-label="刷新阅读统计"
        @click="summaryQuery.refetch(); heatmapQuery.refetch()"
      >
        <RefreshCw :size="17" />
      </button>
    </header>

    <section v-if="summaryQuery.isPending.value" class="mt-8 grid min-h-[220px] place-items-center">
      <LoaderCircle class="animate-spin text-sage-600" :size="27" />
    </section>

    <section v-else class="mt-8 grid gap-3 sm:grid-cols-2 xl:grid-cols-4">
      <article v-for="metric in metrics" :key="metric.label" class="rounded-2xl border border-ink-950/9 bg-paper-50 p-5">
        <div class="flex items-start justify-between">
          <p class="text-xs font-semibold text-ink-600">{{ metric.label }}</p>
          <span class="grid size-9 place-items-center rounded-xl" :class="metric.tone">
            <component :is="metric.icon" :size="17" :stroke-width="1.8" />
          </span>
        </div>
        <p class="mt-7 text-[24px] font-semibold tracking-[-0.025em] text-ink-950">{{ metric.value }}</p>
      </article>
    </section>

    <section class="mt-5 rounded-2xl border border-ink-950/9 bg-paper-50 p-5 sm:p-7">
      <div class="flex flex-col gap-4 sm:flex-row sm:items-end sm:justify-between">
        <div>
          <p class="text-[10px] font-semibold uppercase tracking-[0.18em] text-sage-600">Daily activity</p>
          <h2 class="mt-1.5 text-xl font-semibold tracking-[-0.025em] text-ink-950">阅读热力图</h2>
          <p class="mt-1 text-xs text-ink-600">最近 {{ range }} 天，活跃 {{ activeDays }} 天</p>
        </div>
        <div class="flex rounded-lg bg-paper-100 p-1">
          <button
            v-for="option in ranges"
            :key="option"
            type="button"
            class="focus-ring rounded-md px-3 py-1.5 text-[11px] font-semibold"
            :class="range === option ? 'bg-paper-50 text-ink-950 shadow-sm' : 'text-ink-600'"
            @click="range = option"
          >
            {{ option }} 天
          </button>
        </div>
      </div>

      <div v-if="heatmapQuery.isPending.value" class="mt-10 grid min-h-32 place-items-center">
        <LoaderCircle class="animate-spin text-sage-600" :size="23" />
      </div>
      <div v-else class="mt-8 overflow-x-auto pb-2">
        <div class="flex min-w-max items-start gap-3">
          <div class="grid grid-rows-7 gap-1.5 pt-0.5 text-[9px] leading-[13px] text-ink-400">
            <span v-for="label in ['日', '一', '二', '三', '四', '五', '六']" :key="label" class="h-[13px] w-3 text-center">
              {{ label }}
            </span>
          </div>
          <div class="grid grid-flow-col grid-rows-7 gap-1.5">
            <template v-for="(cell, index) in cells" :key="cell?.date ?? `blank-${index}`">
              <span v-if="!cell" class="size-[13px]" />
              <span
                v-else
                class="size-[13px] rounded-[3px] ring-1 ring-inset ring-black/4"
                :style="{ backgroundColor: heatColors[heatLevel(cell.totalSeconds)] }"
                :title="`${cell.date} · ${formatDuration(cell.totalSeconds)}`"
              />
            </template>
          </div>
        </div>
      </div>

      <div class="mt-6 flex items-center justify-end gap-1.5 text-[10px] text-ink-400">
        <span>少</span>
        <span v-for="color in heatColors" :key="color" class="size-[11px] rounded-[2px] ring-1 ring-inset ring-black/4" :style="{ backgroundColor: color }" />
        <span>多</span>
      </div>
    </section>
  </main>
</template>
