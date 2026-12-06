<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ChevronLeft, ChevronRight, LoaderCircle } from 'lucide-vue-next'
import { useQuery } from '@tanstack/vue-query'

import { patternsQuery, type Period } from '@/features/review/reviewApi'
import ReadingReflection from './ReadingReflection.vue'
import { formatReadingDuration, localIsoDate, parseLocalDate } from './heatmap'

const period = ref<Period>('WEEK')
const today = localIsoDate(new Date())
const date = ref(today)
const weekly = computed(() => period.value === 'WEEK')
const days = computed(() => weekly.value ? 7 : 1)
const first = computed(() => {
  const cursor = parseLocalDate(date.value)
  return shift(date.value, weekly.value ? -((cursor.getDay() + 6) % 7) : 0)
})
const next = computed(() => shift(first.value, days.value))
const range = computed(() => ({ period: period.value, date: first.value }))
const { data, isPending, isError, refetch } = useQuery(computed(() => patternsQuery(range.value)))

const hours = computed(() => new Map(data.value?.hours.map(item => [item.hour, item.totalSeconds])))
const bars = computed(() => {
  if (!weekly.value) {
    return Array.from({ length: 24 }, (_, hour) => ({
      label: hour % 6 === 0 ? String(hour).padStart(2, '0') : '',
      name: hour + ':00',
      seconds: hours.value.get(hour) ?? 0,
    }))
  }
  return [...'一二三四五六日'].map((label, index) => {
    const day = shift(first.value, index)
    return { label, name: day, seconds: data.value?.daily.find(item => item.date === day)?.totalSeconds ?? 0 }
  })
})
const peak = computed(() => Math.max(...bars.value.map(bar => bar.seconds), 1))
const busiest = computed(() => data.value?.hours.toSorted((a, b) => b.totalSeconds - a.totalSeconds)[0])
const selectedHour = ref<number | null>(null)
watch(range, () => { selectedHour.value = null })

function selectBar(index: number) {
  if (weekly.value) {
    date.value = shift(first.value, index)
    period.value = 'DAY'
  } else {
    selectedHour.value = index
  }
}

function shift(day: string, offset: number) {
  const cursor = parseLocalDate(day)
  cursor.setDate(cursor.getDate() + offset)
  return localIsoDate(cursor)
}

function chooseDate(event: Event) {
  const input = event.target as HTMLInputElement
  if (input.validity.valid) date.value = input.value
}

function duration(seconds: number) {
  return seconds < 60 ? seconds + ' 秒' : formatReadingDuration(seconds)
}
</script>

<template>
  <section class="mt-8" aria-labelledby="patterns-heading">
    <div class="flex flex-wrap items-center gap-x-4 gap-y-3 border-b border-[#E5E2DC] pb-4">
      <h2 id="patterns-heading" class="mr-auto font-serif text-2xl">阅读节奏</h2>
      <div class="flex rounded bg-[#F3F1EC] p-0.5">
        <button v-for="item in (['DAY', 'WEEK'] as const)" :key="item" type="button"
          class="focus-ring rounded-sm px-4 py-1.5 text-xs aria-pressed:bg-[#1A1918] aria-pressed:text-white"
          :aria-pressed="period === item" @click="period = item">
          {{ item === 'DAY' ? '按日' : '按周' }}
        </button>
      </div>
      <div class="flex items-center justify-between gap-2 text-xs tabular-nums max-sm:w-full">
        <button class="focus-ring p-2" type="button" :aria-label="weekly ? '上一周' : '前一天'"
          @click="date = shift(first, -days)"><ChevronLeft :size="16" /></button>
        <label class="relative cursor-pointer rounded py-1 focus-within:ring-1">
          {{ first.replaceAll('-', '.') }}<template v-if="weekly"> 至 {{ shift(first, 6).replaceAll('-', '.') }}</template>
          <input :value="date" @change="chooseDate" class="absolute inset-0 w-full cursor-pointer opacity-0" type="date"
            aria-label="选择日期" :max="today" required @click="($event.target as HTMLInputElement).showPicker?.()" />
        </label>
        <button class="focus-ring p-2 disabled:opacity-25" type="button" :aria-label="weekly ? '下一周' : '后一天'"
          :disabled="next > today" @click="date = next"><ChevronRight :size="16" /></button>
      </div>
    </div>
    <div v-if="isPending" role="status" class="grid h-44 place-items-center"><LoaderCircle :size="20" class="animate-spin" /></div>
    <p v-else-if="isError" role="alert" class="py-10 text-sm">阅读分布加载失败
      <button type="button" class="focus-ring ml-2 underline" @click="refetch()">重试</button>
    </p>
    <p v-else-if="!data?.totalSeconds" class="py-12 text-center text-sm text-[#7A7770]">这段时间暂无阅读记录</p>
    <div v-else class="mt-5 grid gap-7 lg:grid-cols-2 lg:gap-12">
      <div>
        <div class="flex flex-wrap items-baseline gap-2">
          <strong class="font-serif text-xl font-normal">{{ duration(data.totalSeconds) }}</strong>
          <span v-if="weekly" class="text-xs text-[#7A7770]">阅读 {{ data.activeDays }} 天</span>
          <span v-if="selectedHour !== null" class="ml-auto text-xs text-[#7A7770]">
            {{ selectedHour }} 点 · {{ duration(hours.get(selectedHour) ?? 0) }}
          </span>
          <span v-else-if="busiest" class="ml-auto text-xs text-[#7A7770]">阅读高峰 · {{ busiest.hour }} 点</span>
        </div>
        <div v-if="weekly || hours.size" class="mt-5 flex justify-between gap-1" :aria-label="weekly ? '每日时长' : '分时阅读'">
          <button v-for="(bar, i) in bars" :key="bar.name" type="button" class="focus-ring group min-w-0 flex-1 text-xs disabled:cursor-default"
            :title="bar.name + ' · ' + duration(bar.seconds)" :aria-label="bar.name + ' · ' + duration(bar.seconds)"
            :disabled="weekly && bar.name > today" @click="selectBar(i)">
            <span class="flex h-24 items-end justify-center border-b border-[#E5E2DC]">
              <span class="block w-full max-w-8 rounded-t-sm group-enabled:group-hover:bg-[#1A1918]"
                :class="bar.seconds === peak ? 'bg-[#1A1918]' : 'bg-[#9B968B]'"
                :style="{ height: bar.seconds ? Math.max(3, bar.seconds / peak * 100) + '%' : '0' }" />
            </span>
            <span class="mt-2 block h-4 text-[#7A7770]">{{ bar.label }}</span>
          </button>
        </div>
        <p v-else class="mt-6 text-sm text-[#7A7770]">暂无本地时段记录</p>
      </div>
      <div class="min-w-0">
        <h3 class="text-sm">在读书目 · {{ data.books.length }}</h3>
        <ol class="mt-2 max-h-48 overflow-y-auto">
          <li v-for="book in data.books" :key="book.bookId" class="py-2">
            <div class="flex items-baseline gap-3 text-sm">
              <RouterLink :to="'/read/' + book.bookId" class="min-w-0 flex-1 truncate hover:underline" :title="book.title">{{ book.title }}</RouterLink>
              <span class="text-xs text-[#7A7770]">{{ duration(book.totalSeconds) }}</span>
            </div>
            <div class="mt-2 h-1 bg-[#F3F1EC]"><div class="h-full bg-[#7A7770]" :style="{ width: book.totalSeconds / data.totalSeconds * 100 + '%' }" /></div>
          </li>
        </ol>
      </div>
    </div>
    <ReadingReflection v-if="data?.totalSeconds && !isError" :key="period + first" :range="range" />
  </section>
</template>
