<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import {
  AlertTriangle,
  Check,
  Clock3,
  History,
  LoaderCircle,
  RefreshCw,
  X,
} from 'lucide-vue-next'

import type { PlanProposal, ReadingPlan, ReplanInput } from './planApi'
import PlanSchedule from './PlanSchedule.vue'
import ReplanDiff from './ReplanDiff.vue'
import {
  entriesFromDraft,
  entriesFromPlan,
  formatPlanRange,
  INTENSITY_LABELS,
  PROPOSAL_STATUS_LABELS,
} from './planView'

const props = withDefaults(defineProps<{
  proposal: PlanProposal
  bookTitles?: Record<number, string>
  basePlan?: ReadingPlan | null
  basePlanLoading?: boolean
  basePlanError?: string
  busyAction?: string | null
  error?: string
}>(), {
  bookTitles: () => ({}),
  basePlan: null,
  basePlanLoading: false,
  basePlanError: '',
  busyAction: null,
  error: '',
})
const emit = defineEmits<{
  confirm: []
  reject: []
  refresh: []
  dismiss: []
  loadBasePlan: []
}>()

const now = ref(Date.now())
const busy = computed(() => Boolean(props.busyAction))
const entries = computed(() => entriesFromDraft(props.proposal.draft))
const baseEntries = computed(() => props.basePlan ? entriesFromPlan(props.basePlan) : [])
const replan = computed<ReplanInput | null>(() => (
  props.proposal.kind === 'REPLAN' ? props.proposal.input as ReplanInput : null
))
const diff = computed(() => props.proposal.draft.diff)
const expiresAtMs = computed(() => new Date(props.proposal.expiresAt).getTime())
const remainingSeconds = computed(() => Math.max(0, Math.ceil((expiresAtMs.value - now.value) / 1000)))
const locallyExpired = computed(() => (
  props.proposal.status === 'PENDING'
  && Number.isFinite(expiresAtMs.value)
  && remainingSeconds.value === 0
))
const terminal = computed(() => props.proposal.status !== 'PENDING')
const remainingLabel = computed(() => {
  if (locallyExpired.value) return '已过期'
  const minutes = Math.floor(remainingSeconds.value / 60)
  const seconds = String(remainingSeconds.value % 60).padStart(2, '0')
  return `${minutes}:${seconds} 后过期`
})
const rankedBooks = computed(() => props.proposal.draft.rankedBookIds.map((bookId, index) => ({
  bookId,
  rank: index + 1,
  title: props.bookTitles[bookId] || `书籍 #${bookId}`,
})))
let timer: number | undefined

onMounted(() => {
  timer = window.setInterval(() => {
    now.value = Date.now()
  }, 1000)
})
onBeforeUnmount(() => window.clearInterval(timer))
</script>

<template>
  <section class="mt-7" aria-labelledby="plan-proposal-heading">
    <div class="flex flex-wrap items-start justify-between gap-4 border-b border-[#E5E2DC] pb-5">
      <div>
        <p class="text-[10px] tracking-[0.16em] text-[#8C8881]">{{ proposal.kind === 'REPLAN' ? 'PLAN ADJUSTMENT' : 'PLAN PROPOSAL' }}</p>
        <h2 id="plan-proposal-heading" class="mt-2 font-serif text-3xl">
          {{ proposal.kind === 'REPLAN' ? '计划调整提案' : '初始计划提案' }}
        </h2>
        <p class="mt-2 text-xs text-[#7A7770]">{{ formatPlanRange(proposal.draft.startDate, proposal.draft.endDate) }}</p>
      </div>
      <div class="text-right">
        <span class="inline-flex border border-[#D8D4CC] px-2 py-1 text-[10px] text-[#6F6A62]">
          {{ PROPOSAL_STATUS_LABELS[proposal.status] }}
        </span>
        <p v-if="proposal.status === 'PENDING'" class="mt-2 inline-flex items-center gap-1 text-[10px] tabular-nums text-[#8C8881]">
          <Clock3 :size="12" aria-hidden="true" />
          {{ remainingLabel }}
        </p>
      </div>
    </div>

    <div class="mt-5 grid grid-cols-2 gap-px bg-[#E5E2DC] sm:grid-cols-4">
      <div class="bg-[#FCFBF9] py-3 pr-4">
        <p class="text-[10px] text-[#8C8881]">每日阅读</p>
        <p class="mt-2 font-serif text-lg">{{ proposal.draft.dailyMinutes }} 分钟</p>
      </div>
      <div class="bg-[#FCFBF9] py-3 px-4">
        <p class="text-[10px] text-[#8C8881]">强度</p>
        <p class="mt-2 font-serif text-lg">{{ INTENSITY_LABELS[proposal.draft.intensity] }}</p>
      </div>
      <div class="bg-[#FCFBF9] py-3 px-4">
        <p class="text-[10px] text-[#8C8881]">候选书目</p>
        <p class="mt-2 font-serif text-lg">{{ proposal.draft.rankedBookIds.length }}</p>
      </div>
      <div class="bg-[#FCFBF9] py-3 pl-4">
        <p class="text-[10px] text-[#8C8881]">计划项</p>
        <p class="mt-2 font-serif text-lg">{{ proposal.draft.items.length }}</p>
      </div>
    </div>

    <div v-if="proposal.draft.overCapacity" class="mt-4 flex items-start gap-2 border-l-2 border-[#A56A3F] pl-3 text-xs leading-5 text-[#7B573D]">
      <AlertTriangle class="mt-0.5 shrink-0" :size="14" aria-hidden="true" />
      当前周期未覆盖全部候选内容。
    </div>

    <template v-if="replan">
      <p v-if="proposal.explanation" class="mt-5 border-l-2 border-[#777168] pl-4 font-serif text-base leading-7 text-[#3D3934]">
        {{ proposal.explanation }}
      </p>

      <section class="mt-6" aria-labelledby="replan-evidence-heading">
        <div class="flex flex-wrap items-baseline justify-between gap-2">
          <h3 id="replan-evidence-heading" class="font-serif text-xl">评估依据</h3>
          <p class="text-[10px] text-[#8C8881]">{{ replan.evaluationDate }} · 从 {{ replan.rescheduleFromDate }} 起调整</p>
        </div>
        <div class="mt-3 grid grid-cols-3 divide-x divide-[#E5E2DC] border-y border-[#E5E2DC] py-3 text-center">
          <div>
            <p class="text-[10px] text-[#8C8881]">执行率</p>
            <p class="mt-1 font-serif text-lg">{{ Math.round(replan.adherenceRatio * 100) }}%</p>
          </div>
          <div>
            <p class="text-[10px] text-[#8C8881]">错过计划日</p>
            <p class="mt-1 font-serif text-lg">{{ replan.missedPlanDays }}</p>
          </div>
          <div>
            <p class="text-[10px] text-[#8C8881]">保留历史项</p>
            <p class="mt-1 font-serif text-lg">{{ replan.preservedItemCount }}</p>
          </div>
        </div>
        <div v-if="replan.adjustments.length" class="mt-3">
          <p v-for="adjustment in replan.adjustments" :key="adjustment.bookId" class="border-b border-[#E5E2DC] py-2 text-xs leading-5 text-[#7A7770]">
            {{ adjustment.bookTitle }} · 计划 {{ Math.round(adjustment.plannedMinutes) }} 分钟 / 实际 {{ Math.round(adjustment.actualMinutes) }} 分钟 · 未来每日上限 {{ adjustment.futureDailyMinuteCap }} 分钟
          </p>
        </div>
      </section>

      <section v-if="diff" class="mt-6" aria-labelledby="replan-diff-heading">
        <h3 id="replan-diff-heading" class="font-serif text-xl">计划差异</h3>
        <div class="mt-3">
          <ReplanDiff :diff="diff" />
        </div>
      </section>

      <section class="mt-6 border-t border-[#E5E2DC] pt-4" aria-labelledby="base-plan-heading">
        <div class="flex flex-wrap items-center justify-between gap-3">
          <h3 id="base-plan-heading" class="inline-flex items-center gap-2 font-serif text-xl">
            <History :size="16" aria-hidden="true" />
            原计划版本
          </h3>
          <button
            v-if="!basePlan"
            type="button"
            class="focus-ring inline-flex h-8 items-center gap-2 border border-[#D8D4CC] px-3 text-xs disabled:opacity-60"
            :disabled="basePlanLoading"
            @click="emit('loadBasePlan')"
          >
            <LoaderCircle v-if="basePlanLoading" class="animate-spin" :size="12" aria-hidden="true" />
            查看 v{{ proposal.basePlanVersion }}
          </button>
        </div>
        <p v-if="basePlanError" class="mt-3 text-xs text-[#8B4940]" role="alert">{{ basePlanError }}</p>
        <details v-if="basePlan" class="mt-3 border-y border-[#E5E2DC]">
          <summary class="cursor-pointer py-3 text-xs text-[#7A7770]">原计划 v{{ basePlan.version }} · 只读</summary>
          <div class="pb-3">
            <PlanSchedule :entries="baseEntries" />
          </div>
        </details>
      </section>
    </template>

    <section v-if="rankedBooks.length" class="mt-6" aria-labelledby="ranked-books-heading">
      <h3 id="ranked-books-heading" class="font-serif text-xl">候选顺序</h3>
      <ol class="mt-3 border-t border-[#E5E2DC]">
        <li v-for="book in rankedBooks" :key="book.bookId" class="flex items-center gap-3 border-b border-[#E5E2DC] py-3">
          <span class="w-5 text-center text-[10px] tabular-nums text-[#9A968F]">{{ book.rank }}</span>
          <span class="min-w-0 flex-1 truncate text-sm" :title="book.title">{{ book.title }}</span>
        </li>
      </ol>
    </section>

    <PlanSchedule :entries="entries" />

    <p v-if="error" class="mt-5 border-l-2 border-[#8B4940] pl-3 text-xs leading-5 text-[#8B4940]" role="alert">{{ error }}</p>

    <div class="mt-6 flex flex-wrap items-center justify-end gap-3 border-t border-[#E5E2DC] pt-5">
      <template v-if="locallyExpired">
        <button type="button" class="focus-ring inline-flex h-9 items-center gap-2 rounded border border-[#D8D4CC] px-4 text-xs disabled:opacity-60" :disabled="busy" @click="emit('refresh')">
          <LoaderCircle v-if="busyAction === 'refresh'" class="animate-spin" :size="13" aria-hidden="true" />
          <RefreshCw v-else :size="13" aria-hidden="true" />
          检查状态
        </button>
      </template>
      <template v-else-if="proposal.status === 'PENDING'">
        <button type="button" class="focus-ring inline-flex h-9 items-center gap-2 px-2 text-xs text-[#7A7770] disabled:opacity-60" :disabled="busy" @click="emit('reject')">
          <LoaderCircle v-if="busyAction === 'reject'" class="animate-spin" :size="13" aria-hidden="true" />
          <X v-else :size="13" aria-hidden="true" />
          拒绝提案
        </button>
        <button type="button" class="focus-ring inline-flex h-9 items-center gap-2 rounded bg-[#1A1918] px-4 text-xs text-white disabled:opacity-60" :disabled="busy" @click="emit('confirm')">
          <LoaderCircle v-if="busyAction === 'confirm'" class="animate-spin" :size="13" aria-hidden="true" />
          <Check v-else :size="13" aria-hidden="true" />
          确认并启用
        </button>
      </template>
      <button v-else type="button" class="focus-ring h-9 rounded border border-[#D8D4CC] px-4 text-xs" @click="emit('dismiss')">
        返回计划
      </button>
    </div>

    <p v-if="terminal && proposal.status === 'CONFIRMED'" class="mt-4 text-xs text-[#7A7770]">计划已启用。</p>
    <p v-else-if="terminal && proposal.status === 'REJECTED'" class="mt-4 text-xs text-[#7A7770]">这条提案已拒绝，可重新生成。</p>
    <p v-else-if="terminal && proposal.status === 'EXPIRED'" class="mt-4 text-xs text-[#7A7770]">这条提案已过期，可重新生成。</p>
  </section>
</template>
