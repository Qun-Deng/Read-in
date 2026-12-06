<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import {
  ArrowUpRight,
  Check,
  EyeOff,
  Link2,
  LoaderCircle,
  Waves,
  X,
} from 'lucide-vue-next'
import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/vue-query'

import { listBooks } from '@/features/book/book-api'
import { ApiError } from '@/shared/api/api-error'
import AppSidebar from '@/shared/components/AppSidebar.vue'

import {
  ignoreEcho,
  listEchoes,
  readerLocation,
  saveEcho,
  type CrossBookEcho,
  type EchoStatus,
  type EchoRelationType,
} from './echoApi'

type EchoView = Extract<EchoStatus, 'PENDING' | 'SAVED'>
type EchoAction = 'save' | 'ignore'
type Notice = { tone: 'success' | 'error'; message: string }

const queryClient = useQueryClient()
const view = ref<EchoView>('PENDING')
const selectedBookId = ref<number | ''>('')
const busy = ref<{ echoId: number; action: EchoAction } | null>(null)
const notice = ref<Notice | null>(null)

const tabs: { value: EchoView; label: string }[] = [
  { value: 'PENDING', label: '待审阅' },
  { value: 'SAVED', label: '已保存' },
]

const booksQuery = useQuery({
  queryKey: ['echo-book-filter'],
  queryFn: () => listBooks({ page: 1, size: 100 }),
})

const echoesQuery = useQuery({
  queryKey: computed(() => ['echoes', view.value, selectedBookId.value]),
  queryFn: () => listEchoes({
    status: view.value,
    bookId: selectedBookId.value || undefined,
  }),
  placeholderData: keepPreviousData,
})

const echoes = computed(() => echoesQuery.data.value ?? [])
const books = computed(() => booksQuery.data.value?.records ?? [])
const errorMessage = computed(() => {
  const error = echoesQuery.error.value
  return error instanceof ApiError ? error.message : '跨书回声暂时无法加载'
})

watch([view, selectedBookId], () => {
  notice.value = null
})

function relationLabel(relation: EchoRelationType): string {
  return {
    COMPLEMENT: '互为补充',
    CONTRAST: '形成对照',
    EXTENDS: '继续延伸',
  }[relation]
}

function candidateLabel(echo: CrossBookEcho): string {
  return echo.candidateType === 'NOTE' ? '另一本书中的批注' : '另一本书中的原文'
}

function isBusy(echoId: number, action: EchoAction): boolean {
  return busy.value?.echoId === echoId && busy.value.action === action
}

function formatDate(value: string): string {
  const date = new Date(value)
  return Number.isNaN(date.getTime())
    ? ''
    : new Intl.DateTimeFormat('zh-CN', {
        year: 'numeric',
        month: '2-digit',
        day: '2-digit',
      }).format(date)
}

function apiMessage(error: unknown, fallback: string): string {
  return error instanceof ApiError ? error.message : fallback
}

async function runAction(echo: CrossBookEcho, action: EchoAction): Promise<void> {
  if (busy.value) return
  busy.value = { echoId: echo.id, action }
  notice.value = null
  try {
    if (action === 'save') {
      await saveEcho(echo.id)
      notice.value = { tone: 'success', message: '已保存为跨书关联' }
    } else {
      const ignored = await ignoreEcho(echo.id)
      const until = ignored.ignoredUntil ? formatDate(ignored.ignoredUntil) : ''
      notice.value = {
        tone: 'success',
        message: until ? `已忽略，冷却至 ${until}` : '已忽略这条回声',
      }
    }
    await queryClient.invalidateQueries({ queryKey: ['echoes'] })
  } catch (error) {
    notice.value = {
      tone: 'error',
      message: apiMessage(error, action === 'save' ? '保存失败，请稍后重试' : '忽略失败，请稍后重试'),
    }
  } finally {
    busy.value = null
  }
}
</script>

<template>
  <main class="flex h-[100dvh] w-screen overflow-hidden bg-[#FCFBF9] text-[#1A1918]">
    <div class="hidden h-full shrink-0 md:block">
      <AppSidebar class="h-full" active="echoes" stats-available />
    </div>

    <section class="min-w-0 flex-1 overflow-y-auto">
      <header class="flex items-center justify-between gap-4 border-b border-[#E5E2DC] px-5 py-4 md:hidden">
        <RouterLink to="/" class="focus-ring font-serif text-[27px] leading-none">Read/In</RouterLink>
        <nav class="flex items-center gap-3 text-[11px] text-[#7A7770]" aria-label="移动端主导航">
          <RouterLink to="/" class="focus-ring hover:text-[#1A1918]">书架</RouterLink>
          <RouterLink to="/notes" class="focus-ring hover:text-[#1A1918]">笔记</RouterLink>
          <span class="border-b border-[#1A1918] pb-0.5 text-[#1A1918]" aria-current="page">回声</span>
          <RouterLink to="/stats" class="focus-ring hover:text-[#1A1918]">统计</RouterLink>
        </nav>
      </header>

      <div class="mx-auto max-w-[1120px] px-5 py-8 md:px-8 md:py-11 lg:px-12">
        <header class="flex items-end justify-between gap-6 border-b border-[#E5E2DC] pb-7">
          <div>
            <p class="text-[10px] tracking-[0.2em] text-[#8C8881]">CROSS-BOOK ECHOES</p>
            <h1 class="mt-3 font-serif text-[42px] leading-none">跨书回声</h1>
          </div>
          <p class="pb-1 text-sm text-[#7A7770]">共 {{ echoes.length }} 条</p>
        </header>

        <section class="mt-7 flex flex-wrap items-center gap-5 border-b border-[#E5E2DC] pb-4" aria-label="回声筛选">
          <div class="flex items-center gap-6" role="tablist" aria-label="回声状态">
            <button
              v-for="tab in tabs"
              :key="tab.value"
              type="button"
              role="tab"
              class="focus-ring relative pb-1 text-sm transition-colors"
              :class="view === tab.value ? 'text-[#1A1918]' : 'text-[#8C8881] hover:text-[#1A1918]'"
              :aria-selected="view === tab.value"
              @click="view = tab.value"
            >
              {{ tab.label }}
              <span
                v-if="view === tab.value"
                class="absolute inset-x-0 -bottom-[17px] h-px bg-[#1A1918]"
                aria-hidden="true"
              />
            </button>
          </div>

          <select
            v-model="selectedBookId"
            class="focus-ring h-9 w-full border border-[#E5E2DC] bg-transparent px-2.5 text-xs text-[#5F5C56] sm:ml-auto sm:w-auto sm:max-w-[220px]"
            aria-label="按来源书筛选"
          >
            <option value="">全部来源书</option>
            <option v-for="book in books" :key="book.id" :value="book.id">{{ book.title }}</option>
          </select>
        </section>

        <div
          v-if="notice"
          class="mt-4 flex items-center justify-between border-l-2 py-1 pl-3 text-xs"
          :class="notice.tone === 'error' ? 'border-[#8B4940] text-[#8B4940]' : 'border-[#1A1918] text-[#7A7770]'"
          role="status"
        >
          {{ notice.message }}
          <button type="button" class="focus-ring grid size-7 place-items-center" aria-label="关闭提示" @click="notice = null">
            <X :size="14" aria-hidden="true" />
          </button>
        </div>

        <div v-if="echoesQuery.isPending.value" class="grid min-h-[500px] place-items-center" role="status">
          <LoaderCircle class="animate-spin text-[#7A7770]" :size="24" aria-hidden="true" />
        </div>

        <div v-else-if="echoesQuery.isError.value" class="grid min-h-[500px] place-items-center text-center" role="alert">
          <div>
            <p class="font-serif text-2xl">跨书回声暂时无法加载</p>
            <p class="mt-3 text-sm text-[#7A7770]">{{ errorMessage }}</p>
            <button type="button" class="focus-ring mt-6 rounded bg-[#1A1918] px-5 py-2.5 text-sm text-white" @click="echoesQuery.refetch()">重新加载</button>
          </div>
        </div>

        <div v-else-if="echoes.length === 0" class="grid min-h-[500px] place-items-center text-center" role="status">
          <div>
            <Waves class="mx-auto text-[#9A968F]" :size="30" :stroke-width="1.2" aria-hidden="true" />
            <p class="mt-5 font-serif text-2xl">
              {{ view === 'PENDING' ? '还没有待审阅的跨书回声' : '还没有保存的跨书关联' }}
            </p>
            <p class="mt-3 text-sm text-[#7A7770]">
              {{ view === 'PENDING' ? '新的跨书想法会在批注保存后出现。' : '保存一条建议后，会在这里形成长期关联。' }}
            </p>
          </div>
        </div>

        <div v-else class="mt-2" :class="{ 'opacity-70': echoesQuery.isFetching.value }" :aria-busy="echoesQuery.isFetching.value">
          <article
            v-for="echo in echoes"
            :key="echo.id"
            class="border-b border-[#E5E2DC] py-7"
          >
            <header class="flex flex-wrap items-center justify-between gap-3">
              <div class="flex min-w-0 flex-wrap items-center gap-3">
                <span class="border border-[#D8D4CC] px-2 py-1 text-[10px] tracking-[0.08em] text-[#5F5C56]">
                  {{ relationLabel(echo.relationType) }}
                </span>
                <p class="min-w-0 truncate text-[11px] text-[#8C8881]">
                  《{{ echo.source.bookTitle }}》与《{{ echo.candidate.bookTitle }}》
                </p>
              </div>
              <time class="text-[10px] text-[#9A968F]" :datetime="echo.createdAt">{{ formatDate(echo.createdAt) }}</time>
            </header>

            <div class="mt-5 grid min-w-0 lg:grid-cols-[minmax(0,1fr)_88px_minmax(0,1fr)]">
              <section class="min-w-0 py-2 lg:pr-7" aria-label="来源笔记">
                <p class="text-[10px] tracking-[0.12em] text-[#8C8881]">来源笔记</p>
                <h2 class="mt-3 break-words font-serif text-[23px] leading-tight">{{ echo.source.bookTitle }}</h2>
                <p class="mt-1 text-[11px] text-[#8C8881]">{{ echo.source.chapterTitle || '未知章节' }}</p>
                <blockquote class="mt-5 line-clamp-6 font-serif text-[18px] leading-7 text-[#2C2A28]">
                  {{ echo.source.quoteText }}
                </blockquote>
                <p v-if="echo.source.content" class="mt-4 line-clamp-4 border-l border-[#D8D4CC] pl-3 text-xs leading-6 text-[#7A7770]">
                  {{ echo.source.content }}
                </p>
                <RouterLink :to="readerLocation(echo.source)" class="focus-ring mt-4 inline-flex items-center gap-1 text-xs text-[#5F5C56] underline underline-offset-4 hover:text-[#1A1918]">
                  打开原文
                  <ArrowUpRight :size="13" aria-hidden="true" />
                </RouterLink>
              </section>

              <div class="my-4 flex items-center gap-3 border-y border-[#E5E2DC] py-3 lg:my-0 lg:flex-col lg:border-x lg:border-y-0 lg:px-4 lg:py-0">
                <span class="h-px flex-1 bg-[#D8D4CC] lg:h-12 lg:w-px lg:flex-none" aria-hidden="true" />
                <span class="flex items-center gap-1.5 whitespace-nowrap text-[10px] tracking-[0.08em] text-[#7A7770]">
                  <Link2 :size="13" aria-hidden="true" />
                  {{ relationLabel(echo.relationType) }}
                </span>
                <span class="h-px flex-1 bg-[#D8D4CC] lg:h-12 lg:w-px lg:flex-none" aria-hidden="true" />
              </div>

              <section class="min-w-0 py-2 lg:pl-7" aria-label="关联证据">
                <p class="text-[10px] tracking-[0.12em] text-[#8C8881]">{{ candidateLabel(echo) }}</p>
                <h2 class="mt-3 break-words font-serif text-[23px] leading-tight">{{ echo.candidate.bookTitle }}</h2>
                <p class="mt-1 text-[11px] text-[#8C8881]">{{ echo.candidate.chapterTitle || '未知章节' }}</p>
                <blockquote class="mt-5 line-clamp-6 font-serif text-[18px] leading-7 text-[#2C2A28]">
                  {{ echo.candidate.quoteText }}
                </blockquote>
                <p v-if="echo.candidateType === 'NOTE' && echo.candidate.content" class="mt-4 line-clamp-4 border-l border-[#D8D4CC] pl-3 text-xs leading-6 text-[#7A7770]">
                  {{ echo.candidate.content }}
                </p>
                <RouterLink :to="readerLocation(echo.candidate)" class="focus-ring mt-4 inline-flex items-center gap-1 text-xs text-[#5F5C56] underline underline-offset-4 hover:text-[#1A1918]">
                  打开关联位置
                  <ArrowUpRight :size="13" aria-hidden="true" />
                </RouterLink>
              </section>
            </div>

            <div class="mt-5 grid gap-4 border-l-2 border-[#D8D4CC] pl-4 lg:grid-cols-[minmax(0,1fr)_auto] lg:items-end">
              <p class="max-w-[760px] text-sm leading-6 text-[#5F5C56]">{{ echo.explanation }}</p>
              <div v-if="view === 'PENDING'" class="flex flex-wrap items-center gap-4">
                <button
                  type="button"
                  class="focus-ring inline-flex h-9 items-center gap-2 rounded bg-[#1A1918] px-4 text-xs text-white disabled:opacity-60"
                  :disabled="busy !== null"
                  @click="runAction(echo, 'save')"
                >
                  <LoaderCircle v-if="isBusy(echo.id, 'save')" :size="13" class="animate-spin" aria-hidden="true" />
                  <Check v-else :size="13" aria-hidden="true" />
                  保存关联
                </button>
                <button
                  type="button"
                  class="focus-ring inline-flex h-9 items-center gap-1.5 text-xs text-[#7A7770] hover:text-[#1A1918] disabled:opacity-60"
                  :disabled="busy !== null"
                  @click="runAction(echo, 'ignore')"
                >
                  <LoaderCircle v-if="isBusy(echo.id, 'ignore')" :size="13" class="animate-spin" aria-hidden="true" />
                  <EyeOff v-else :size="13" aria-hidden="true" />
                  忽略 30 天
                </button>
              </div>
              <span v-else class="inline-flex items-center gap-1.5 text-xs text-[#7A7770]">
                <Check :size="14" aria-hidden="true" />
                已保存关联
              </span>
            </div>
          </article>
        </div>
      </div>
    </section>
  </main>
</template>
