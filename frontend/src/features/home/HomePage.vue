<script setup lang="ts">
import { computed } from 'vue'
import { ArrowRight, BookOpen, Feather, Flame, LoaderCircle, Upload, Waypoints } from 'lucide-vue-next'
import { useQuery } from '@tanstack/vue-query'

import { HIGHLIGHT_OPTIONS } from '@/features/note/highlightOptions'
import { activePlanQuery } from '@/features/plan/planApi'
import { reflectionScope } from '@/features/reflection/reflectionApi'
import AppShell from '@/shared/components/AppShell.vue'
import PageHeader from '@/shared/components/PageHeader.vue'

import { formatMinutes, getHome, todayLine, type ContinueBook } from './homeApi'

const homeQuery = useQuery({ queryKey: ['home'], queryFn: getHome, staleTime: 30_000 })
const planQuery = useQuery({ ...activePlanQuery(), retry: false })

const home = computed(() => homeQuery.data.value)
const leadBook = computed(() => home.value?.continueReading[0] ?? null)
const otherBooks = computed(() => home.value?.continueReading.slice(1) ?? [])
const isNewReader = computed(() => home.value !== undefined && home.value.counts.books === 0)

const dailyTarget = computed(() => {
  const plan = planQuery.data.value
  return plan && plan.status === 'ACTIVE' ? plan.dailyMinutes : null
})
const todayMinutes = computed(() => Math.floor((home.value?.rhythm.todaySeconds ?? 0) / 60))
const targetRatio = computed(() => (dailyTarget.value ? Math.min(1, todayMinutes.value / dailyTarget.value) : 0))
const maxConceptMentions = computed(() => Math.max(1, ...(home.value?.topConcepts.map((concept) => concept.mentions) ?? [])))

function percent(book: ContinueBook): number {
  return book.progressPercent === null ? 0 : Math.round(book.progressPercent)
}

function swatch(color: string): string {
  return HIGHLIGHT_OPTIONS.find((option) => option.value === color)?.swatch ?? '#E5E2DC'
}

const subtitle = computed(() => {
  const streak = home.value?.rhythm.streakDays ?? 0
  return streak > 1 ? `${todayLine()} · 已连续阅读 ${streak} 天` : todayLine()
})
</script>

<template>
  <AppShell active="home">
    <PageHeader eyebrow="AT A GLANCE" title="仪表盘">{{ subtitle }}</PageHeader>

    <div v-if="homeQuery.isPending.value" class="grid min-h-[420px] place-items-center text-xs text-[#8C8881]" role="status">
      <span class="flex items-center gap-2"><LoaderCircle :size="16" class="animate-spin" aria-hidden="true" />正在整理书桌</span>
    </div>
    <div v-else-if="homeQuery.isError.value || !home" class="grid min-h-[420px] place-items-center text-center" role="alert">
      <div>
        <p class="font-serif text-xl">仪表盘暂时打不开</p>
        <button type="button" class="focus-ring mt-4 text-xs text-[#7A7770] underline underline-offset-4" @click="homeQuery.refetch()">重新加载</button>
      </div>
    </div>

    <section v-else-if="isNewReader" class="mt-8 rounded border border-dashed border-[#D8D4CC] px-6 py-16 text-center" data-testid="home-welcome">
      <BookOpen :size="24" class="mx-auto text-[#B8894A]" aria-hidden="true" />
      <h2 class="mt-4 font-serif text-2xl">书桌还空着</h2>
      <p class="mx-auto mt-3 max-w-md text-sm leading-6 text-[#7A7770]">
        放上第一本书。读的时候划线、写批注，读完一章留下札记，这里会慢慢长出你的阅读节奏和互文图谱。
      </p>
      <RouterLink to="/books" class="focus-ring mt-6 inline-flex h-10 items-center gap-2 rounded bg-[#1A1918] px-5 text-sm text-white">
        <Upload :size="15" aria-hidden="true" />去书架上传
      </RouterLink>
    </section>

    <div v-else class="mt-6 space-y-5">
      <!-- 今日概览 -->
      <section
        class="grid gap-5 rounded border border-[#E5E2DC] p-5 sm:p-6 lg:grid-cols-[minmax(0,1.1fr)_minmax(0,1fr)] lg:items-center"
        aria-labelledby="home-rhythm"
        data-testid="home-rhythm"
      >
        <div class="min-w-0">
          <div class="flex items-center justify-between gap-3">
            <h2 id="home-rhythm" class="text-[11px] tracking-[0.14em] text-[#8C8881]">今日节奏</h2>
            <RouterLink :to="{ name: 'progress', query: { tab: 'stats' } }" class="focus-ring text-[11px] text-[#7A7770] hover:text-[#1A1918]">阅读进程</RouterLink>
          </div>
          <div class="mt-3 flex flex-wrap items-baseline gap-x-3 gap-y-1">
            <p class="font-serif text-[32px] leading-none tabular-nums">{{ formatMinutes(home.rhythm.todaySeconds) }}</p>
          </div>
          <template v-if="dailyTarget">
            <div class="mt-4 flex items-center gap-3">
              <div class="h-1 flex-1 bg-[#EFECE6]" role="progressbar" :aria-valuenow="todayMinutes" aria-valuemin="0" :aria-valuemax="dailyTarget" aria-label="今日计划完成度">
                <div class="h-full bg-[#B8894A]" :style="{ width: `${targetRatio * 100}%` }" />
              </div>
              <span class="w-9 text-right text-[11px] tabular-nums text-[#7A7770]">{{ Math.round(targetRatio * 100) }}%</span>
            </div>
            <p class="mt-2 text-[11px] text-[#7A7770]">计划每日 {{ dailyTarget }} 分{{ targetRatio >= 1 ? ' · 已完成' : '' }}</p>
          </template>
          <p v-else class="mt-3 text-[11px] text-[#7A7770]">
            <RouterLink :to="{ name: 'progress' }" class="focus-ring underline underline-offset-4">定一个阅读计划</RouterLink>，这里会显示每日目标。
          </p>
        </div>
        <dl class="grid grid-cols-3 gap-2 border-t border-[#EFECE6] pt-4 lg:border-l lg:border-t-0 lg:pl-6 lg:pt-0">
          <div>
            <dt class="text-[10px] text-[#8C8881]">近 7 天</dt>
            <dd class="mt-1.5 text-base tabular-nums">{{ formatMinutes(home.rhythm.weekSeconds) }}</dd>
          </div>
          <div>
            <dt class="text-[10px] text-[#8C8881]">读书天数</dt>
            <dd class="mt-1.5 text-base tabular-nums">{{ home.rhythm.activeDaysThisWeek }} / 7</dd>
          </div>
          <div>
            <dt class="text-[10px] text-[#8C8881]">连续</dt>
            <dd class="mt-1.5 flex items-center gap-1 text-base tabular-nums">
              <Flame v-if="home.rhythm.streakDays > 1" :size="13" class="text-[#B8894A]" aria-hidden="true" />{{ home.rhythm.streakDays }} 天
            </dd>
          </div>
        </dl>
      </section>

      <div class="grid gap-5 lg:grid-cols-2 xl:grid-cols-3">
        <!-- 继续阅读 -->
        <section class="rounded border border-[#E5E2DC] p-5 lg:col-start-1 lg:row-start-1 xl:col-span-2" aria-labelledby="home-continue">
          <h2 id="home-continue" class="text-[11px] tracking-[0.14em] text-[#8C8881]">继续阅读</h2>
          <template v-if="leadBook">
            <div class="mt-4 flex flex-wrap items-end justify-between gap-4">
              <div class="min-w-0">
                <RouterLink :to="{ name: 'book', params: { bookId: leadBook.bookId } }" class="focus-ring block truncate font-serif text-2xl hover:underline">{{ leadBook.title }}</RouterLink>
                <p v-if="leadBook.author" class="mt-1 text-xs text-[#7A7770]">{{ leadBook.author }}</p>
              </div>
              <RouterLink
                :to="{ name: 'reader', params: { bookId: leadBook.bookId } }"
                class="focus-ring inline-flex h-10 shrink-0 items-center gap-2 rounded bg-[#1A1918] px-5 text-sm text-white"
                data-testid="home-continue-link"
              >
                <BookOpen :size="15" aria-hidden="true" />{{ leadBook.progressPercent === null ? '开始阅读' : '继续阅读' }}
              </RouterLink>
            </div>
            <div class="mt-4 flex items-center gap-3">
              <div class="h-1 flex-1 bg-[#EFECE6]" role="progressbar" :aria-valuenow="percent(leadBook)" aria-valuemin="0" aria-valuemax="100" :aria-label="`${leadBook.title} 阅读进度`">
                <div class="h-full bg-[#1A1918]" :style="{ width: `${percent(leadBook)}%` }" />
              </div>
              <span class="w-10 text-right text-xs tabular-nums text-[#7A7770]">{{ percent(leadBook) }}%</span>
            </div>
            <ul v-if="otherBooks.length" class="mt-5 divide-y divide-[#EFECE6] border-t border-[#EFECE6]">
              <li v-for="book in otherBooks" :key="book.bookId" class="flex items-center gap-4 py-3">
                <RouterLink :to="{ name: 'book', params: { bookId: book.bookId } }" class="focus-ring min-w-0 flex-1 truncate text-sm hover:underline">{{ book.title }}</RouterLink>
                <span class="text-xs tabular-nums text-[#8C8881]">{{ book.progressPercent === null ? '未开始' : `${percent(book)}%` }}</span>
                <RouterLink :to="{ name: 'reader', params: { bookId: book.bookId } }" class="focus-ring text-xs text-[#4F6D8B] hover:underline">阅读</RouterLink>
              </li>
            </ul>
          </template>
          <p v-else class="mt-4 text-sm text-[#7A7770]">
            书架上的书都读完了。<RouterLink to="/books" class="focus-ring underline underline-offset-4">挑一本新的</RouterLink>
          </p>
        </section>

        <!-- 最近划线 -->
        <section class="rounded border border-[#E5E2DC] p-5 lg:col-start-1 lg:row-start-2 xl:col-span-2" aria-labelledby="home-notes">
          <h2 id="home-notes" class="text-[11px] tracking-[0.14em] text-[#8C8881]">最近划线</h2>
          <ul v-if="home.recentNotes.length" class="mt-3 divide-y divide-[#EFECE6]">
            <li v-for="note in home.recentNotes" :key="note.id" class="py-3">
              <RouterLink :to="{ name: 'reader', params: { bookId: note.bookId }, query: { cfi: note.cfiRange } }" class="focus-ring group flex gap-3">
                <span class="mt-1.5 size-2 shrink-0 rounded-full" :style="{ backgroundColor: swatch(note.color) }" aria-hidden="true" />
                <span class="min-w-0">
                  <span class="line-clamp-2 font-serif text-sm leading-6 group-hover:underline">{{ note.quoteText }}</span>
                  <span v-if="note.noteContent" class="mt-1 line-clamp-1 block text-xs text-[#5F5C56]">{{ note.noteContent }}</span>
                  <span class="mt-1 block text-[11px] text-[#8C8881]">{{ note.bookTitle }}<template v-if="note.chapterTitle"> · {{ note.chapterTitle }}</template></span>
                </span>
              </RouterLink>
            </li>
          </ul>
          <p v-else class="mt-3 text-sm text-[#7A7770]">读到心动的句子时，选中它就能划线。</p>
        </section>

        <!-- 最新札记 -->
        <section class="flex flex-col rounded border border-[#E5E2DC] p-5 lg:col-start-2 lg:row-start-1 xl:col-start-3" aria-labelledby="home-reflection">
          <div class="flex items-center justify-between">
            <h2 id="home-reflection" class="text-[11px] tracking-[0.14em] text-[#8C8881]">最新札记</h2>
          </div>
          <template v-if="home.latestReflection">
            <p class="mt-3 line-clamp-6 whitespace-pre-line font-serif text-sm leading-6">{{ home.latestReflection.content }}</p>
            <RouterLink
              :to="{ name: 'book', params: { bookId: home.latestReflection.bookId }, query: { tab: 'reflections' } }"
              class="focus-ring mt-auto pt-3 text-[11px] text-[#8C8881] hover:text-[#1A1918]"
            >
              <Feather :size="11" class="mr-1 inline" aria-hidden="true" />{{ home.latestReflection.bookTitle }} · {{ reflectionScope(home.latestReflection) }}
            </RouterLink>
          </template>
          <div v-else class="flex flex-1 flex-col justify-center py-2">
            <p class="text-sm leading-6 text-[#7A7770]">读完一章时，阅读器会提醒你留下几句。</p>
            <RouterLink
              v-if="leadBook"
              :to="{ name: 'book', params: { bookId: leadBook.bookId }, query: { tab: 'reflections' } }"
              class="focus-ring mt-3 inline-flex w-fit items-center gap-1.5 text-xs text-[#5F5C56] hover:text-[#1A1918]"
            >
              <Feather :size="12" aria-hidden="true" />为《{{ leadBook.title }}》写札记
            </RouterLink>
          </div>
        </section>

        <!-- 图谱一瞥 -->
        <section class="flex flex-col rounded border border-[#E5E2DC] p-5 lg:col-start-2 lg:row-start-2 xl:col-start-3" aria-labelledby="home-graph" data-testid="home-graph">
          <div class="flex flex-wrap items-center justify-between gap-2">
            <h2 id="home-graph" class="text-[11px] tracking-[0.14em] text-[#8C8881]">互文图谱</h2>
            <p class="text-[10px] text-[#9A968F]">{{ home.counts.books }} 本书 · {{ home.counts.notes }} 条划线 · {{ home.counts.reflections }} 篇札记</p>
          </div>
          <ul v-if="home.topConcepts.length" class="mt-4 space-y-2">
            <li v-for="concept in home.topConcepts.slice(0, 5)" :key="concept.id">
              <div class="flex items-baseline justify-between gap-3">
                <span class="truncate text-xs text-[#2C2A28]">{{ concept.name }}</span>
                <span class="shrink-0 text-[10px] tabular-nums text-[#9A968F]">{{ concept.mentions }} 次<template v-if="concept.books > 1"> · {{ concept.books }} 本</template></span>
              </div>
              <div class="mt-1 h-0.5 bg-[#EFECE6]">
                <div class="h-full bg-[#B8894A]" :style="{ width: `${Math.max(8, (concept.mentions / maxConceptMentions) * 100)}%` }" />
              </div>
            </li>
          </ul>
          <p v-else class="mt-4 text-sm text-[#7A7770]">划线和札记多起来以后，反复出现的概念会在这里浮现。</p>
          <div class="mt-auto flex flex-col gap-2 border-t border-[#EFECE6] pt-4 text-[11px]">
            <p class="flex items-center gap-1 text-[#5F5C56]">
              <Waypoints :size="13" class="text-[#B8894A]" aria-hidden="true" />
              {{ home.linksThisWeek > 0 ? `本周新发现 ${home.linksThisWeek} 处书与书之间的呼应` : '本周还没有新的呼应' }}
            </p>
            <p class="text-[#9A968F]">{{ home.counts.concepts }} 个概念 · {{ home.counts.links }} 处呼应</p>
            <RouterLink :to="{ name: 'progress', query: { tab: 'graph' } }" class="focus-ring mt-1 inline-flex w-fit items-center gap-1 text-xs text-[#1A1918] hover:underline">
              打开互文图谱<ArrowRight :size="12" aria-hidden="true" />
            </RouterLink>
          </div>
        </section>
      </div>
    </div>
  </AppShell>
</template>
