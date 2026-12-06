<script setup lang="ts">
import { computed, ref } from 'vue'
import { LoaderCircle } from 'lucide-vue-next'
import { keepPreviousData, useQuery } from '@tanstack/vue-query'

import { ApiError } from '@/shared/api/api-error'
import AppSidebar from '@/shared/components/AppSidebar.vue'

import {
  buildHeatmap,
  formatReadingDuration,
  HEATMAP_COLORS,
  WEEKDAY_LABELS,
} from './heatmap'
import { getReadingHeatmap, getReadingSummary } from './statsApi'

const ranges = [90, 180, 365] as const
const selectedDays = ref<(typeof ranges)[number]>(365)
const CELL_SIZE = 13
const CELL_GAP = 3

const summaryQuery = useQuery({
  queryKey: ['reading-stats-summary'],
  queryFn: getReadingSummary,
})

const heatmapQuery = useQuery({
  queryKey: computed(() => ['reading-heatmap', selectedDays.value]),
  queryFn: () => getReadingHeatmap(selectedDays.value),
  placeholderData: keepPreviousData,
})

const summary = computed(() => summaryQuery.data.value ?? {
  totalSeconds: 0,
  todaySeconds: 0,
  totalSessions: 0,
})
const heatmap = computed(() => buildHeatmap(heatmapQuery.data.value ?? [], selectedDays.value))
const hasReading = computed(() => heatmap.value.cells.some((day) => day.totalSeconds > 0))
const gridWidth = computed(() => heatmap.value.weeks.length * CELL_SIZE
  + Math.max(0, heatmap.value.weeks.length - 1) * CELL_GAP)
const errorMessage = computed(() => {
  const error = summaryQuery.error.value ?? heatmapQuery.error.value
  return error instanceof ApiError ? error.message : '阅读统计暂时无法加载'
})

function tooltip(seconds: number, date: string): string {
  const [year, month, day] = date.split('-').map(Number)
  const dateLabel = `${year}年${month}月${day}日`
  return seconds > 0
    ? `${dateLabel} · 阅读 ${formatReadingDuration(seconds)}`
    : `${dateLabel} · 无阅读记录`
}
</script>

<template>
  <main class="flex h-screen w-screen overflow-hidden bg-[#FCFBF9] text-[#1A1918]">
    <AppSidebar active="stats" stats-available />

    <section class="min-w-0 flex-1 overflow-y-auto">
      <div class="mx-auto max-w-[1120px] px-12 py-11">
        <header class="border-b border-[#E5E2DC] pb-7">
          <p class="text-[10px] tracking-[0.2em] text-[#8C8881]">READING TIME</p>
          <h1 class="mt-3 font-serif text-[42px] leading-none">阅读统计</h1>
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
          <section class="mt-8 grid grid-cols-3 gap-4" aria-label="阅读统计概览">
            <article class="border border-[#E5E2DC] bg-[#FCFBF9] p-5">
              <p class="text-[10px] tracking-[0.12em] text-[#8C8881]">累计阅读时长</p>
              <p class="mt-5 font-serif text-[28px] leading-tight">{{ formatReadingDuration(summary.totalSeconds) }}</p>
            </article>
            <article class="border border-[#E5E2DC] bg-[#FCFBF9] p-5">
              <p class="text-[10px] tracking-[0.12em] text-[#8C8881]">今日阅读时长</p>
              <p class="mt-5 font-serif text-[28px] leading-tight">{{ formatReadingDuration(summary.todaySeconds) }}</p>
            </article>
            <article class="border border-[#E5E2DC] bg-[#FCFBF9] p-5">
              <p class="text-[10px] tracking-[0.12em] text-[#8C8881]">累计阅读次数</p>
              <p class="mt-5 font-serif text-[28px] leading-tight">{{ summary.totalSessions }} <span class="font-sans text-sm text-[#7A7770]">次</span></p>
            </article>
          </section>

          <section class="mt-6 border border-[#E5E2DC] bg-[#FCFBF9] p-6" aria-labelledby="heatmap-title">
            <div class="flex items-center justify-between gap-6">
              <div>
                <h2 id="heatmap-title" class="font-serif text-2xl">阅读热力图</h2>
                <p class="mt-1 text-xs text-[#8C8881]">每一次翻开书页，都在这里留下一点墨色。</p>
              </div>
              <div class="flex items-center gap-1 rounded border border-[#E5E2DC] p-1" role="group" aria-label="热力图时间跨度">
                <button
                  v-for="days in ranges"
                  :key="days"
                  type="button"
                  class="focus-ring rounded px-2.5 py-1.5 text-[10px]"
                  :class="selectedDays === days ? 'bg-[#1A1918] text-white' : 'text-[#7A7770] hover:text-[#1A1918]'"
                  :aria-pressed="selectedDays === days"
                  @click="selectedDays = days"
                >
                  近 {{ days }} 天
                </button>
              </div>
            </div>

            <div class="mt-7 w-full min-w-0">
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
                  :aria-label="`近 ${selectedDays} 天阅读热力图`"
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

            <div class="mt-5 flex items-center justify-between border-t border-[#E5E2DC] pt-4">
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
