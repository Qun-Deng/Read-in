<script setup lang="ts">
import { computed, ref } from 'vue'
import { BookOpen, CalendarDays, LoaderCircle, Sparkles, X } from 'lucide-vue-next'

import type { Book } from '@/features/book/types'
import {
  formatPlanDate,
  localIsoDate,
  parsePlanDate,
  type InitialPlanFormValue,
} from './planView'

const props = withDefaults(defineProps<{
  books: Book[]
  limit: number
  booksLoading?: boolean
  booksError?: string
  busy?: boolean
  serverError?: string
}>(), {
  booksLoading: false,
  booksError: '',
  busy: false,
  serverError: '',
})
const emit = defineEmits<{
  generate: [value: InitialPlanFormValue]
  cancel: []
}>()

const today = localIsoDate(new Date())
const startDate = ref(today)
const days = ref(7)
const dailyMinutes = ref(20)
const selectedBookIds = ref<number[]>([])
const localError = ref('')
const candidates = computed(() => props.books.filter(book => book.status !== 'FINISHED'))
const readingBooks = computed(() => candidates.value.filter(book => book.status === 'READING'))
const unreadBooks = computed(() => candidates.value.filter(book => book.status === 'UNREAD'))
const count = computed(() => readingBooks.value.length + selectedBookIds.value.length)
const blockingBooks = computed(() => candidates.value.filter(
  book => (book.status === 'READING' || selectedBookIds.value.includes(book.id)) && !isParsed(book),
))

function parseLabel(status?: string | null): string {
  switch (status) {
    case 'READY': return '已解析'
    case 'FAILED': return '解析失败'
    case 'PENDING':
    case 'PARSING':
    case 'INDEXING': return '解析中'
    default: return '未解析'
  }
}

function isParsed(book: Book): boolean {
  // Older API payloads omit parseStatus; do not block selection for unknown state.
  return book.parseStatus == null || book.parseStatus === 'READY'
}
const endDate = computed(() => {
  if (!startDate.value) return ''
  const end = parsePlanDate(startDate.value)
  end.setDate(end.getDate() + Math.max(0, days.value - 1))
  return localIsoDate(end)
})
const error = computed(() => localError.value || props.serverError || '')

function submit(): void {
  if (props.busy || props.booksLoading || props.booksError || count.value > props.limit) return
  if (!count.value) {
    localError.value = '请至少选择一本书'
    return
  }
  if (blockingBooks.value.length > 0) {
    localError.value = `《${blockingBooks.value.slice(0, 3).map(book => book.title).join('》《')}》尚未解析完成，暂时不能生成计划`
    return
  }
  if (!startDate.value || startDate.value < today) {
    localError.value = '开始日期不能早于今天'
    return
  }
  if (!Number.isInteger(days.value) || days.value < 7 || days.value > 30) {
    localError.value = '计划天数需要在 7 至 30 天之间'
    return
  }
  if (!Number.isInteger(dailyMinutes.value) || dailyMinutes.value < 10 || dailyMinutes.value > 120) {
    localError.value = '每日阅读时长需要在 10 至 120 分钟之间'
    return
  }
  localError.value = ''
  emit('generate', {
    startDate: startDate.value,
    days: days.value,
    dailyMinutes: dailyMinutes.value,
    selectedBookIds: [...selectedBookIds.value],
  })
}
</script>

<template>
  <section class="mt-7" aria-labelledby="initial-plan-form-heading">
    <div class="flex items-start justify-between gap-4 border-b border-[#E5E2DC] pb-5">
      <div>
        <p class="text-[10px] tracking-[0.16em] text-[#8C8881]">NEW PLAN</p>
        <h2 id="initial-plan-form-heading" class="mt-2 font-serif text-2xl">创建阅读计划</h2>
      </div>
      <button type="button" class="focus-ring grid size-9 place-items-center text-[#7A7770]" aria-label="取消创建计划" :disabled="busy" @click="emit('cancel')">
        <X :size="17" aria-hidden="true" />
      </button>
    </div>

    <form class="mt-5" @submit.prevent="submit">
      <div class="grid gap-5 border-b border-[#E5E2DC] pb-6 grid-cols-3">
        <label class="block">
          <span class="text-[11px] text-[#7A7770]">开始日期</span>
          <input
            v-model="startDate"
            type="date"
            :min="today"
            class="focus-ring mt-2 h-10 w-full border border-[#E5E2DC] bg-transparent px-3 text-sm"
            :disabled="busy"
          />
        </label>
        <label class="block">
          <span class="text-[11px] text-[#7A7770]">计划天数</span>
          <input
            v-model.number="days"
            type="number"
            min="7"
            max="30"
            step="1"
            class="focus-ring mt-2 h-10 w-full border border-[#E5E2DC] bg-transparent px-3 text-sm tabular-nums"
            :disabled="busy"
          />
        </label>
        <label class="block">
          <span class="text-[11px] text-[#7A7770]">每日阅读分钟</span>
          <input
            v-model.number="dailyMinutes"
            type="number"
            min="10"
            max="120"
            step="5"
            class="focus-ring mt-2 h-10 w-full border border-[#E5E2DC] bg-transparent px-3 text-sm tabular-nums"
            :disabled="busy"
          />
        </label>
      </div>

      <div class="mt-5 flex flex-wrap items-center justify-between gap-3">
        <h3 class="font-serif text-xl">候选书目</h3>
        <p class="text-[11px] text-[#8C8881]">{{ formatPlanDate(startDate) || '未选择' }} 至 {{ endDate ? formatPlanDate(endDate) : '未确定' }}</p>
      </div>
      <p class="mt-2 text-xs text-[#706D67]">候选书需解析完成后才能生成计划。<span v-if="limit">在读与手选合计 {{ count }} / {{ limit }} 本</span></p>

      <div v-if="booksLoading" class="mt-4 flex items-center gap-2 border-y border-[#E5E2DC] py-8 text-sm text-[#7A7770]" role="status">
        <LoaderCircle class="animate-spin" :size="16" aria-hidden="true" />
        正在读取书架
      </div>
      <p v-else-if="booksError" class="mt-4 border-l-2 border-[#8B4940] pl-3 text-xs text-[#8B4940]" role="alert">{{ booksError }}</p>
      <div v-else-if="!candidates.length" class="mt-4 border-y border-[#E5E2DC] py-8 text-center">
        <BookOpen class="mx-auto text-[#9A968F]" :size="26" :stroke-width="1.2" aria-hidden="true" />
        <p class="mt-3 text-sm text-[#7A7770]">书架上还没有在读或未读书籍</p>
        <RouterLink to="/books" class="focus-ring mt-3 inline-block text-xs underline underline-offset-4">前往书架</RouterLink>
      </div>
      <div v-else class="mt-4 border-t border-[#E5E2DC]">
        <div v-if="readingBooks.length" class="border-b border-[#E5E2DC] py-4">
          <p class="text-[10px] tracking-[0.1em] text-[#8C8881]">在读书目</p>
          <div class="mt-3 grid max-h-[260px] gap-2 overflow-y-auto pr-1 grid-cols-2">
            <div v-for="book in readingBooks" :key="book.id" class="flex min-w-0 items-center gap-2 text-sm">
              <BookOpen class="shrink-0 text-[#8C8881]" :size="14" aria-hidden="true" />
              <span class="min-w-0 flex-1 truncate" :title="book.title">{{ book.title }}</span>
              <span
                class="shrink-0 text-[10px]"
                :class="isParsed(book) ? 'text-[#5F7F6A]' : 'text-[#8B4940]'"
              >{{ parseLabel(book.parseStatus) }}</span>
              <span class="shrink-0 text-[10px] text-[#9A968F]">自动纳入</span>
            </div>
          </div>
        </div>

        <fieldset v-if="unreadBooks.length" class="border-b border-[#E5E2DC] py-4" :disabled="busy">
          <legend class="text-[10px] tracking-[0.1em] text-[#8C8881]">从书架选择未读书目</legend>
          <div class="mt-3 grid max-h-[260px] gap-2 overflow-y-auto pr-1 grid-cols-2">
            <label v-for="book in unreadBooks" :key="book.id" class="flex min-w-0 cursor-pointer items-center gap-2 text-sm">
              <input v-model="selectedBookIds" type="checkbox" :value="book.id" :disabled="!isParsed(book) || (count >= limit && !selectedBookIds.includes(book.id))" class="size-4 accent-[#1A1918]" @change="localError = ''" />
              <span class="min-w-0 flex-1 truncate" :title="book.title">{{ book.title }}</span>
              <span
                class="shrink-0 text-[10px]"
                :class="isParsed(book) ? 'text-[#5F7F6A]' : 'text-[#8B4940]'"
              >{{ parseLabel(book.parseStatus) }}</span>
            </label>
          </div>
        </fieldset>
      </div>

      <div class="mt-5 flex flex-wrap items-center justify-between gap-3">
        <p v-if="count > limit" class="text-xs text-[#8B4940]" role="alert">最多纳入 {{ limit }} 本，请先减少在读或手选书目。</p>
        <p v-else-if="error" class="text-xs text-[#8B4940]" role="alert">{{ error }}</p>
        <p v-else-if="blockingBooks.length" class="text-xs text-[#8B4940]" role="alert">
          《{{ blockingBooks.slice(0, 3).map(book => book.title).join('》《') }}》尚未解析完成，暂时不能生成计划
        </p>
        <p v-else class="inline-flex items-center gap-1.5 text-[11px] text-[#8C8881]">
          <CalendarDays :size="13" aria-hidden="true" />
          已选择 {{ selectedBookIds.length }} 本未读书籍
        </p>
        <button type="submit" class="focus-ring inline-flex h-10 items-center gap-2 rounded bg-[#1A1918] px-5 text-sm text-white disabled:opacity-60" :disabled="busy || booksLoading || !!booksError || !count || count > limit || blockingBooks.length > 0">
          <LoaderCircle v-if="busy" class="animate-spin" :size="15" aria-hidden="true" />
          <Sparkles v-else :size="15" aria-hidden="true" />
          {{ busy ? '正在生成' : '生成计划提案' }}
        </button>
      </div>
    </form>
  </section>
</template>
