<script setup lang="ts">
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { ArrowRight, BookOpen, BookMarked, Feather, History, LoaderCircle, Highlighter, Waypoints } from 'lucide-vue-next'
import { useMutation, useQuery } from '@tanstack/vue-query'

import { HIGHLIGHT_OPTIONS } from '@/features/note/highlightOptions'
import { retryBookParse } from '@/features/book/book-api'
import { activePlanQuery } from '@/features/plan/planApi'
import { daysAway } from '@/features/reader/readingBrief'
import { reflectionScope } from '@/features/reflection/reflectionApi'
import AppShell from '@/shared/components/AppShell.vue'
import { formatMinutes, getHome, todayLine, type ContinueBook } from './homeApi'
import HomeImport from './HomeImport.vue'
import deskImage from './reading-desk.jpg'

const router = useRouter()
const homeQuery = useQuery({
  queryKey: ['home'], queryFn: getHome, refetchOnMount: 'always',
  refetchInterval: query => query.state.data?.continueReading.some(indexing) ? 8000 : false,
})
const planQuery = useQuery({ ...activePlanQuery(), retry: false })
const home = homeQuery.data
const retryParse = useMutation({
  mutationFn: retryBookParse,
  onSuccess: () => homeQuery.refetch(),
})
const lead = computed(() => home.value?.continueReading[0])
const others = computed(() => home.value?.continueReading.slice(1) ?? [])
const empty = computed(() => home.value?.counts.books === 0)
const dailyTarget = computed(() => planQuery.data.value?.status === 'ACTIVE' ? planQuery.data.value.dailyMinutes : null)
const recapDays = computed(() => lead.value?.parseStatus === 'READY' ? daysAway(lead.value) : null)
const subtitle = computed(() => {
  const streak = home.value?.rhythm.streakDays ?? 0
  return streak > 1 ? todayLine() + ' · 已连续阅读 ' + streak + ' 天' : todayLine()
})

function indexing(book: ContinueBook) {
  return ['PENDING', 'PARSING', 'INDEXING'].includes(book.parseStatus ?? '')
}

function percent(book: ContinueBook) {
  return Math.min(100, Math.max(0, Math.round(book.progressPercent ?? 0)))
}

function when(value: string) {
  const date = new Date(value)
  if (!Number.isFinite(date.getTime())) return ''
  return date.toLocaleString('zh-CN', { month: 'long', day: 'numeric', hour: '2-digit', minute: '2-digit', hour12: false })
}

function swatch(color: string) {
  return HIGHLIGHT_OPTIONS.find(option => option.value === color)?.swatch ?? '#E5E2DC'
}

function recap(bookId: number) {
  void router.push({ name: 'reader', params: { bookId }, state: { readinRecap: bookId } })
}
</script>

<template>
  <AppShell active="home">
    <div class="mx-auto max-w-[1180px]">
      <header class="flex items-center justify-between gap-6 border-b border-[#DFE0D9] pb-5">
        <div class="flex flex-wrap items-baseline gap-x-5 gap-y-2">
          <h1 class="font-serif text-[28px] leading-10">阅读首页</h1>
          <p class="text-xs text-[#676862]">{{ subtitle }}</p>
        </div>
        <HomeImport v-if="home && !empty" />
      </header>

      <div v-if="homeQuery.isPending.value" class="grid min-h-[420px] place-items-center text-sm text-[#676862]" role="status">
        <span class="flex items-center gap-2"><LoaderCircle :size="16" class="animate-spin" />正在整理书桌</span>
      </div>
      <div v-else-if="!home" class="grid min-h-[420px] place-items-center text-center" role="alert">
        <div>
          <p class="font-serif text-xl">阅读首页暂时打不开</p>
          <button type="button" class="focus-ring mt-4 text-sm underline" @click="homeQuery.refetch()">重新加载</button>
        </div>
      </div>
      <template v-else>
        <p v-if="homeQuery.isError.value" role="alert" class="pt-3 text-sm text-[#924438]">
          暂时无法更新，显示上次的阅读记录。<button class="underline" @click="homeQuery.refetch()">重试</button>
        </p>

        <section class="grid grid-cols-[minmax(0,1fr)_38%] items-center gap-8 border-b border-[#DFE0D9]"
          :class="empty ? 'min-h-[440px] py-14' : 'py-8'" aria-label="阅读书桌">
          <div v-if="empty" data-testid="home-welcome">
            <p class="accent"><BookMarked :size="16" />示例书 · 短篇</p>
            <h2 class="mt-4 font-serif text-[40px] leading-tight">夜的图书馆</h2>
            <p class="mt-5 max-w-md font-serif text-base leading-8 text-[#494A42]">夜班管理员林舟总在九点差五分打开东侧的门。他把一本蓝布封面的登记簿摊在桌上，扉页上写着：“只记问题，不记答案。”</p>
            <HomeImport sample class="mt-7" />
            <p class="mt-3 text-xs text-[#6B6D63]">打开后，《夜的图书馆》将加入你的书架。</p>
          </div>
          <div v-else-if="lead" class="min-w-0">
            <p class="accent">
              <BookMarked :size="16" />{{ lead.progressPercent === null ? '待开始' : '上次读到' }}
              <time v-if="lead.lastReadAt" class="font-normal text-[#696961]" :datetime="lead.lastReadAt">{{ when(lead.lastReadAt) }}</time>
            </p>
            <h2 class="mt-3 font-serif text-[36px] leading-tight">
              <RouterLink class="focus-ring line-clamp-2 break-words hover:underline" :title="lead.title"
                :to="{ name: 'book', params: { bookId: lead.bookId } }">{{ lead.title }}</RouterLink>
            </h2>
            <p v-if="lead.author" class="mt-2 truncate text-sm text-[#66685F]">{{ lead.author }}</p>
            <div v-if="lead.progressPercent !== null" class="mt-6 max-w-md">
              <div class="flex items-baseline justify-between gap-3 text-sm">
                <span class="truncate">{{ lead.chapterTitle || '阅读进度' }}</span>
                <span class="text-xs tabular-nums text-[#426355]">{{ percent(lead) }}%</span>
              </div>
              <div role="progressbar" :aria-label="lead.title + ' 阅读进度'" :aria-valuenow="percent(lead)" aria-valuemin="0" aria-valuemax="100" class="mt-2 h-1 bg-[#E2E6DF]">
                <div class="h-full bg-[#49715F]" :style="{ width: percent(lead) + '%' }" />
              </div>
            </div>
            <div class="mt-6 flex flex-wrap items-center gap-4">
              <RouterLink data-testid="home-continue-link" :to="{ name: 'reader', params: { bookId: lead.bookId } }" class="primary">
                <BookOpen :size="16" />{{ lead.progressPercent === null ? '开始阅读' : '继续阅读' }}
              </RouterLink>
              <button v-if="recapDays" type="button" class="focus-ring inline-flex h-11 items-center gap-2 rounded border border-[#C4CFC6] px-4 text-sm text-[#304F41] hover:bg-[#EDF2EC]" @click="recap(lead.bookId)">
                <History :size="16" />回顾前文
              </button>
              <span v-else-if="indexing(lead)" class="inline-flex items-center gap-2 text-xs text-[#676862]"><LoaderCircle :size="14" class="animate-spin" />伴读索引中，可先阅读</span>
              <span v-else-if="lead.parseStatus === 'FAILED'" class="text-xs text-[#924438]">
                {{ retryParse.isError.value ? '重试失败，可先阅读' : '伴读解析失败' }}
                <button type="button" class="focus-ring ml-1 underline" :disabled="retryParse.isPending.value" @click="retryParse.mutate(lead.bookId)">
                  {{ retryParse.isPending.value ? '正在重试…' : '重新解析' }}
                </button>
              </span>
            </div>
          </div>
          <div v-else>
            <p class="accent"><BookMarked :size="16" />全部读完</p>
            <h2 class="mt-4 font-serif text-[32px] leading-tight">书架上的书都读完了</h2>
            <div class="mt-7 flex flex-wrap items-center gap-5">
              <RouterLink to="/books" class="primary">挑一本新书<ArrowRight :size="16" /></RouterLink>
              <RouterLink v-if="home.lastFinished" class="focus-ring inline-flex min-w-0 items-center gap-2 text-sm text-[#355E50] hover:underline"
                :to="{ name: 'book', params: { bookId: home.lastFinished.bookId }, query: { tab: 'reflections' } }">
                <Feather class="shrink-0" :size="15" /><span class="truncate">为《{{ home.lastFinished.title }}》写札记</span>
              </RouterLink>
            </div>
          </div>
          <img :src="deskImage" alt="" width="1536" height="1024" class="w-full justify-self-center object-contain mix-blend-multiply" :class="empty ? 'max-h-[320px]' : 'max-h-[230px]'" />
        </section>

        <div v-if="!empty">
          <div v-if="others.length" class="grid grid-cols-2 divide-x divide-[#DFE0D9] border-b border-[#DFE0D9] py-5" aria-label="书架上的其他书">
            <RouterLink v-for="book in others" :key="book.bookId" class="focus-ring group flex min-w-0 items-center gap-3 first:pr-6 last:pl-6 only:pl-0"
              :to="{ name: 'reader', params: { bookId: book.bookId } }">
              <BookOpen :size="17" class="shrink-0 text-[#537567]" />
              <span class="truncate font-serif group-hover:underline">{{ book.title }}</span>
              <span class="ml-auto shrink-0 text-xs text-[#696A63]">{{ book.progressPercent === null ? '未开始' : percent(book) + '%' }}</span>
              <ArrowRight :size="14" class="shrink-0 text-[#6F776D]" />
            </RouterLink>
          </div>

          <div class="grid grid-cols-2 divide-x divide-[#DFE0D9] border-b border-[#DFE0D9] py-7">
            <section class="min-w-0 pr-7">
              <h2 class="section-title"><Highlighter :size="17" />最近划线</h2>
              <ul v-if="home.recentNotes.length" class="mt-1 divide-y divide-[#E9E8E3]">
                <li v-for="note in home.recentNotes" :key="note.id" class="pt-4 pb-3 last:pb-0">
                  <RouterLink :to="{ name: 'reader', params: { bookId: note.bookId }, query: { cfi: note.cfiRange } }" class="focus-ring group block border-l-2 pl-4" :style="{ borderColor: swatch(note.color) }">
                    <span class="line-clamp-2 break-words font-serif text-[15px] leading-6 group-hover:underline">{{ note.quoteText }}</span>
                    <span v-if="note.noteContent" class="mt-1 block truncate text-sm text-[#54574F]">{{ note.noteContent }}</span>
                    <span class="mt-2 block truncate text-xs text-[#707169]">{{ note.bookTitle }}<template v-if="note.chapterTitle"> · {{ note.chapterTitle }}</template></span>
                  </RouterLink>
                </li>
              </ul>
              <p v-else class="mt-4 text-sm text-[#6B6D63]">还没有划线。</p>
            </section>
            <div class="min-w-0 space-y-6 pl-7">
              <section>
                <h2 class="section-title"><Feather :size="17" />最新札记</h2>
                <RouterLink v-if="home.latestReflection" class="focus-ring group mt-4 block"
                  :to="{ name: 'book', params: { bookId: home.latestReflection.bookId }, query: { tab: 'reflections' } }">
                  <span class="line-clamp-3 whitespace-pre-line break-words font-serif text-[15px] leading-7 group-hover:underline">{{ home.latestReflection.content }}</span>
                  <span class="mt-2 block truncate text-xs text-[#707169]">{{ home.latestReflection.bookTitle }} · {{ reflectionScope(home.latestReflection) }}</span>
                </RouterLink>
                <RouterLink v-else-if="lead" class="focus-ring mt-4 block truncate text-sm text-[#355E50] hover:underline" :to="{ name: 'book', params: { bookId: lead.bookId }, query: { tab: 'reflections' } }">为《{{ lead.title }}》写札记</RouterLink>
                <p v-else class="mt-4 text-sm text-[#6B6D63]">还没有札记。</p>
              </section>
              <section class="border-t border-[#DFE0D9] pt-5" data-testid="home-graph">
                <h2 class="section-title"><Waypoints :size="17" />互文图谱</h2>
                <p v-if="home.latestPair" class="mt-3 line-clamp-2 break-words font-serif text-sm leading-6">《{{ home.latestPair.sourceTitle }}》与《{{ home.latestPair.targetTitle }}》</p>
                <p v-else-if="home.topConcepts.length" class="mt-3 truncate text-sm">{{ home.topConcepts.slice(0, 3).map(c => c.name).join(' · ') }}</p>
                <div class="mt-3 flex flex-wrap items-center justify-between gap-2 text-xs text-[#676862]">
                  <span>{{ home.linksThisWeek ? '近 7 天新增 ' + home.linksThisWeek + ' 处关联' : '近 7 天没有新增关联' }}</span>
                  <RouterLink class="focus-ring inline-flex items-center gap-1 text-[#355E50] hover:underline" :to="{ name: 'progress', query: { tab: 'graph' } }">打开互文图谱<ArrowRight :size="14" /></RouterLink>
                </div>
              </section>
            </div>
          </div>
          <section data-testid="home-rhythm" aria-label="阅读节奏" class="flex flex-wrap items-center gap-x-7 gap-y-3 py-6 text-xs text-[#686A62]">
            <span>今日阅读 <strong>{{ formatMinutes(home.rhythm.todaySeconds) }}</strong></span>
            <span>近 7 天 <strong>{{ formatMinutes(home.rhythm.weekSeconds) }}</strong></span>
            <span>阅读天数 <strong>{{ home.rhythm.activeDaysThisWeek }} / 7</strong></span>
            <RouterLink to="/progress" class="focus-ring hover:underline">{{ dailyTarget ? '计划每日 ' + dailyTarget + ' 分' : '定一个阅读计划' }}</RouterLink>
            <RouterLink :to="{ name: 'progress', query: { tab: 'stats' } }" class="focus-ring ml-auto inline-flex items-center gap-1 text-[#355E50] hover:underline">阅读统计<ArrowRight :size="14" /></RouterLink>
          </section>
        </div>
      </template>
    </div>
  </AppShell>
</template>

<style scoped>
@reference "../../styles/main.css";
.primary {
  @apply inline-flex h-11 shrink-0 items-center gap-2 rounded bg-[#284f42] px-5 text-sm text-white hover:bg-[#1d4034] focus-visible:outline-2 focus-visible:outline-offset-4;
}
.accent {
  @apply inline-flex items-center gap-2 text-[13px] font-medium text-[#476958];
}
.section-title {
  @apply flex items-center gap-2.5 font-serif text-lg;
}
.section-title :deep(svg) { color: #527462; }
strong { @apply ml-1 font-medium text-[#242E28] tabular-nums; }
</style>
