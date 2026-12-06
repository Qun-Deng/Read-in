<script setup lang="ts">
import { computed } from 'vue'
import { ArrowLeft, LoaderCircle } from 'lucide-vue-next'
import { useQuery } from '@tanstack/vue-query'

import { ApiError } from '@/shared/api/api-error'
import AppSidebar from '@/shared/components/AppSidebar.vue'
import ReadingPatterns from './ReadingPatterns.vue'

import {
  buildHeatmap,
  calculateReadingMetrics,
  formatHeatmapRange,
  formatReadingDuration,
  HEATMAP_COLORS,
  WEEKDAY_LABELS,
} from './heatmap'
import { getReadingHeatmap, getReadingSummary } from './statsApi'

const CELL_SIZE = 13
const CELL_GAP = 3

const summaryQuery = useQuery({
  queryKey: ['reading-stats-summary'],
  queryFn: getReadingSummary,
})

const heatmapQuery = useQuery({
  queryKey: ['reading-heatmap'],
  queryFn: () => getReadingHeatmap(365),
})

const summary = computed(() => summaryQuery.data.value ?? {
  totalSeconds: 0,
  todaySeconds: 0,
  totalSessions: 0,
})
const heatmap = computed(() => buildHeatmap(heatmapQuery.data.value ?? [], 365))
const hasReading = computed(() => heatmap.value.cells.some((day) => day.totalSeconds > 0))
const metrics = computed(() => calculateReadingMetrics(heatmap.value.cells))
const rangeLabel = computed(() => formatHeatmapRange(heatmap.value.cells))
const gridWidth = computed(() => heatmap.value.weeks.length * CELL_SIZE
  + Math.max(0, heatmap.value.weeks.length - 1) * CELL_GAP)
const errorMessage = computed(() => {
  const error = summaryQuery.error.value ?? heatmapQuery.error.value
  return error instanceof ApiError ? error.message : '阅读统计暂时无法加载'
})

function tooltip(seconds: number, date: string): string {
  return seconds > 0
    ? `${date} · 阅读 ${formatReadingDuration(seconds)}`
    : `${date} · 无阅读记录`
}
</script>

<template>
  <main class="flex h-screen w-screen overflow-hidden bg-[#FCFBF9] text-[#1A1918]">
    <AppSidebar class="max-md:hidden" active="stats" stats-available />

    <section class="min-w-0 flex-1 overflow-y-auto">
      <div class="mx-auto max-w-[1120px] px-5 py-6 sm:px-8 lg:px-12 lg:py-11">
        <header class="border-b border-[#E5E2DC] pb-5">
          <RouterLink to="/" class="focus-ring mb-5 flex items-center gap-2 text-sm md:hidden">
            <ArrowLeft :size="16" /> 我的书架
          </RouterLink>
          <p class="text-[10px] tracking-[0.2em] text-[#8C8881]">READING TIME</p>
          <h1 class="mt-3 font-serif text-3xl leading-none sm:text-[42px]">阅读统计</h1>
        </header>

        <div v-if="summaryQuery.isPending.value || heatmapQuery.isPending.value" class="grid min-h-[520px] place-items-center" role="status">
          <LoaderCircle class="animate-spin text-[#7A7770]" :size="24" aria-hidden="true" />
        </div>

        <div v-else-if="summaryQuery.isError.value || heatmapQuery.isError.value" class="grid min-h-[520px] place-items-center text-center" role="alert">
          <div>
            <p class="font-serif text-2xl">阅读统计暂时无法加载</p>
            <p class="mt-3 text-sm text-[#7A7770]">{{ errorMessage }}</p>
            <button type="button" class="focus-ring mt-6 rounded bg-[#1A1918] px-5 py-2.5 text-sm text-white" @click="summaryQuery.refetch(); heatmapQuery.refetch()">重新加载</button>
          </div>
        </div>

        <template v-else>
          <section class="mt-6 grid grid-cols-2 gap-3 lg:grid-cols-4 max-lg:[&>article]:p-3 max-lg:[&>article>p+p]:mt-2 max-lg:[&>article>p+p]:text-xl" aria-label="阅读统计概览">
            <article class="border border-[#E5E2DC] bg-[#FCFBF9] p-5">
              <p class="text-[10px] tracking-[0.12em] text-[#8C8881]">累计阅读</p>
              <p class="mt-5 font-serif text-[25px] leading-tight">{{ formatReadingDuration(summary.totalSeconds) }}</p>
            </article>
            <article class="border border-[#E5E2DC] bg-[#FCFBF9] p-5">
              <p class="text-[10px] tracking-[0.12em] text-[#8C8881]">今日阅读</p>
              <p class="mt-5 font-serif text-[25px] leading-tight">{{ formatReadingDuration(summary.todaySeconds) }}</p>
            </article>
            <article class="border border-[#E5E2DC] bg-[#FCFBF9] p-5">
              <p class="text-[10px] tracking-[0.12em] text-[#8C8881]">日均阅读</p>
              <p class="mt-5 font-serif text-[25px] leading-tight">{{ formatReadingDuration(metrics.averageSeconds) }}</p>
            </article>
            <article class="border border-[#E5E2DC] bg-[#FCFBF9] p-5">
              <p class="text-[10px] tracking-[0.12em] text-[#8C8881]">连续阅读</p>
              <p class="mt-5 font-serif text-[25px] leading-tight">{{ metrics.currentStreak }} <span class="font-sans text-sm text-[#7A7770]">天</span></p>
            </article>
          </section>

          <ReadingPatterns />

          <section class="mt-8 border-t border-[#E5E2DC] pt-6" aria-labelledby="heatmap-title">
            <div class="flex flex-wrap items-center justify-between gap-3">
              <div>
                <h2 id="heatmap-title" class="font-serif text-2xl">阅读热力图</h2>
              </div>
              <span class="text-[11px] tracking-[0.05em] text-[#8C8881]">{{ rangeLabel }}</span>
            </div>

            <div class="mt-6 w-full min-w-0 overflow-x-auto pb-2" dir="rtl">
              <div dir="ltr" class="min-w-max">
              <div class="flex">
                <div class="w-7 shrink-0" aria-hidden="true" />
                <div class="relative h-5 shrink-0" :style="{ width: `${gridWidth}px` }" aria-hidden="true">
                  <span
                    v-for="month in heatmap.monthLabels"
                    :key="`${month.weekIndex}-${month.label}`"
                    class="absolute top-0 whitespace-nowrap text-[11px] leading-none text-[#8C8881]"
                    :style="{ left: `${month.weekIndex * (CELL_SIZE + CELL_GAP)}px` }"
                  >
                    {{ month.label }}
                  </span>
                </div>
              </div>

              <div class="flex items-start">
                <div
                  class="mr-2 grid w-5 shrink-0"
                  :style="{ gridTemplateRows: `repeat(7, ${CELL_SIZE}px)`, gap: `${CELL_GAP}px` }"
                  aria-hidden="true"
                >
                  <span
                    v-for="(weekday, index) in WEEKDAY_LABELS"
                    :key="index"
                    class="flex h-[13px] items-center justify-end text-[11px] leading-none text-[#8C8881]"
                  >
                    {{ weekday }}
                  </span>
                </div>

                <div
                  class="flex shrink-0"
                  :style="{ gap: `${CELL_GAP}px`, width: `${gridWidth}px` }"
                  role="grid"
                  aria-label="近 365 天阅读热力图"
                >
                  <div
                    v-for="(week, weekIndex) in heatmap.weeks"
                    :key="weekIndex"
                    class="grid shrink-0"
                    :style="{ gridTemplateRows: `repeat(7, ${CELL_SIZE}px)`, gap: `${CELL_GAP}px` }"
                    role="rowgroup"
                  >
                    <template v-for="(day, dayIndex) in week.days" :key="day?.date ?? `${weekIndex}-${dayIndex}`">
                      <span
                        v-if="!day"
                        class="block size-[13px]"
                        aria-hidden="true"
                      />
                      <div
                        v-else
                        class="heat-cell group relative size-[13px] cursor-default rounded-[2px] ring-1 ring-inset ring-black/[0.04] transition-shadow hover:ring-black/30 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#1A1918]"
                        :style="{ backgroundColor: HEATMAP_COLORS[day.level] }"
                        :aria-label="tooltip(day.totalSeconds, day.date)"
                        role="gridcell"
                        tabindex="0"
                      >
                        <span class="pointer-events-none absolute bottom-[18px] left-1/2 z-20 hidden -translate-x-1/2 whitespace-nowrap rounded-[2px] bg-[#1A1918] px-2 py-1 text-[10px] leading-none text-[#FCFBF9] group-hover:block group-focus-within:block">
                          {{ tooltip(day.totalSeconds, day.date) }}
                        </span>
                      </div>
                    </template>
                  </div>
                </div>
              </div>
            </div>

            </div>
            <div class="mt-5 flex flex-wrap items-center justify-between gap-2 border-t border-[#E5E2DC] pt-4">
              <p v-if="!hasReading" class="text-xs text-[#7A7770]">这段时间还没有阅读记录，翻开一本书开始积累吧。</p>
              <span v-else />
              <div class="ml-auto flex items-center gap-1.5 text-[10px] text-[#8C8881]" aria-label="阅读热力图图例">
                少
                <span v-for="color in HEATMAP_COLORS" :key="color" class="size-[12px] rounded-[2px] ring-1 ring-inset ring-black/[0.04]" :style="{ backgroundColor: color }" />
                多
              </div>
            </div>
          </section>
        </template>
      </div>
    </section>
  </main>
</template>
