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
  heatmapLeadingBlanks,
} from './heatmap'
import { getReadingHeatmap, getReadingSummary } from './statsApi'

const ranges = [90, 180, 365] as const
const selectedDays = ref<(typeof ranges)[number]>(180)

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
const leadingBlanks = computed(() => heatmapLeadingBlanks(heatmap.value))
const hasReading = computed(() => heatmap.value.some((day) => day.totalSeconds > 0))
const errorMessage = computed(() => {
  const error = summaryQuery.error.value ?? heatmapQuery.error.value
  return error instanceof ApiError ? error.message : '阅读统计暂时无法加载'
})

function tooltip(seconds: number, date: string): string {
  return seconds > 0
    ? `${date} · 阅读 ${formatReadingDuration(seconds)}`
    : `${date} · 未阅读`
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

            <div class="mt-7 overflow-x-auto pb-2">
              <div
                class="grid w-max gap-[3px]"
                :style="{ gridTemplateRows: 'repeat(7, 11px)', gridAutoFlow: 'column', gridAutoColumns: '11px' }"
                role="grid"
                :aria-label="`近 ${selectedDays} 天阅读热力图`"
              >
                <span v-for="index in leadingBlanks" :key="`blank-${index}`" class="size-[11px]" aria-hidden="true" />
                <div
                  v-for="day in heatmap"
                  :key="day.date"
                  class="heat-cell group relative size-[11px]"
                  :style="{ backgroundColor: HEATMAP_COLORS[day.level] }"
                  :aria-label="tooltip(day.totalSeconds, day.date)"
                  role="gridcell"
                  tabindex="0"
                >
                  <span class="pointer-events-none absolute bottom-4 left-1/2 z-20 hidden -translate-x-1/2 whitespace-nowrap rounded border border-[#D8D4CC] bg-[#FCFBF9] px-2 py-1 text-[10px] text-[#1A1918] group-hover:block group-focus:block">
                    {{ tooltip(day.totalSeconds, day.date) }}
                  </span>
                </div>
              </div>
            </div>

            <div class="mt-5 flex items-center justify-between border-t border-[#E5E2DC] pt-4">
              <p v-if="!hasReading" class="text-xs text-[#7A7770]">这段时间还没有阅读记录，翻开一本书开始积累吧。</p>
              <span v-else />
              <div class="flex items-center gap-1.5 text-[10px] text-[#8C8881]" aria-label="阅读热力图图例">
                少
                <span v-for="color in HEATMAP_COLORS" :key="color" class="size-[11px]" :style="{ backgroundColor: color }" />
                多
              </div>
            </div>
          </section>
        </template>
      </div>
    </section>
  </main>
</template>
