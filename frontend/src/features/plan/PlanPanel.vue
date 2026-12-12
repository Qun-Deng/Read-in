<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  ArrowRight,
  CalendarDays,
  ChartColumn,
  Clock3,
  LoaderCircle,
  RefreshCw,
  Sparkles,
} from 'lucide-vue-next'
import { useQuery, useQueryClient } from '@tanstack/vue-query'

import { listBooks } from '@/features/book/book-api'
import { ApiError } from '@/shared/api/api-error'
import {
  activePlanQuery,
  confirmPlanProposal,
  createInitialPlanProposal,
  createReplanProposal,
  getPlan,
  getPlanProposal,
  rejectPlanProposal,
  updatePlanItem,
  type PlanItemStatus,
  type PlanProposal,
  type ReadingPlan,
} from './planApi'
import InitialPlanForm from './InitialPlanForm.vue'
import PlanSchedule from './PlanSchedule.vue'
import PlanProposalReview from './PlanProposalReview.vue'
import {
  entriesFromPlan,
  formatPlanRange,
  planErrorMessage,
  replacePlanItem,
  type InitialPlanFormValue,
} from './planView'

const queryClient = useQueryClient()
const {
  data: activePlan,
  error,
  isError,
  isPending,
  refetch,
} = useQuery(activePlanQuery())
const booksQuery = useQuery({
  queryKey: ['plan-candidate-books'],
  queryFn: () => listBooks({ page: 1, size: 100 }),
  enabled: computed(() => !isPending.value && !isError.value && activePlan.value === null),
  staleTime: 30_000,
})
const busyItemId = ref<number | null>(null)
const updateError = ref('')
const notice = ref('')
const showInitialForm = ref(false)
const proposal = ref<PlanProposal | null>(null)
const planAction = ref<'generate' | 'replan' | 'confirm' | 'reject' | 'refresh' | null>(null)
const planError = ref('')
const basePlan = ref<ReadingPlan | null>(null)
const basePlanLoading = ref(false)
const basePlanError = ref('')
const previousPlan = ref<ReadingPlan | null>(null)
const books = computed(() => booksQuery.data.value?.records ?? [])
const entries = computed(() => activePlan.value ? entriesFromPlan(activePlan.value) : [])
const previousEntries = computed(() => previousPlan.value ? entriesFromPlan(previousPlan.value) : [])
const completedCount = computed(() => activePlan.value?.items.filter(item => item.status === 'COMPLETED').length ?? 0)
const skippedCount = computed(() => activePlan.value?.items.filter(item => item.status === 'SKIPPED').length ?? 0)
const errorMessage = computed(() => planErrorMessage(error.value))
const booksError = computed(() => (
  booksQuery.error.value instanceof ApiError
    ? booksQuery.error.value.message
    : booksQuery.isError.value ? '书架暂时无法加载' : ''
))
const bookTitles = computed(() => {
  const titles: Record<number, string> = {}
  books.value.forEach((book) => {
    titles[book.id] = book.title
  })
  activePlan.value?.items.forEach((item) => {
    if (item.bookId && item.bookTitle) titles[item.bookId] = item.bookTitle
  })
  previousPlan.value?.items.forEach((item) => {
    if (item.bookId && item.bookTitle) titles[item.bookId] = item.bookTitle
  })
  return titles
})
const proposalBusy = computed(() => planAction.value !== null)
let initialRequest: { signature: string; requestId: string } | null = null
let replanRequestId: string | null = null

async function changeStatus(payload: { itemId: number; status: PlanItemStatus }): Promise<void> {
  if (busyItemId.value !== null) return
  busyItemId.value = payload.itemId
  updateError.value = ''
  notice.value = ''
  try {
    const updated = await updatePlanItem(payload.itemId, payload.status)
    queryClient.setQueryData<ReadingPlan | null>(
      ['active-reading-plan'],
      current => current ? replacePlanItem(current, updated) : current,
    )
    notice.value = '计划项状态已更新'
  } catch (cause) {
    updateError.value = planErrorMessage(cause)
    if (cause instanceof ApiError && cause.code === 409) await refetch()
  } finally {
    busyItemId.value = null
  }
}

function openInitialForm(): void {
  planError.value = ''
  updateError.value = ''
  showInitialForm.value = true
}

function closeInitialForm(): void {
  if (planAction.value) return
  planError.value = ''
  showInitialForm.value = false
}

async function generateInitialPlan(value: InitialPlanFormValue): Promise<void> {
  if (planAction.value) return
  const signature = JSON.stringify(value)
  if (!initialRequest || initialRequest.signature !== signature) {
    initialRequest = {
      signature,
      requestId: crypto.randomUUID(),
    }
  }
  planAction.value = 'generate'
  planError.value = ''
  try {
    proposal.value = await createInitialPlanProposal({
      requestId: initialRequest.requestId,
      ...value,
    })
    showInitialForm.value = false
  } catch (cause) {
    const failedTitles = books.value
      .filter(book => book.status !== 'FINISHED'
        && (value.selectedBookIds.length === 0 || value.selectedBookIds.includes(book.id)))
      .map(book => book.title)
    planError.value = planErrorMessage(cause, failedTitles)
    if (cause instanceof ApiError
        && cause.code === 409
        && /active plan already exists/i.test(cause.message)) {
      const current = await refetch()
      if (current.data) {
        showInitialForm.value = false
        planError.value = ''
        notice.value = '已加载当前阅读计划'
      }
    }
  } finally {
    planAction.value = null
  }
}

async function confirmProposal(): Promise<void> {
  if (!proposal.value || planAction.value) return
  const currentProposal = proposal.value
  planAction.value = 'confirm'
  planError.value = ''
  try {
    const confirmed = await confirmPlanProposal(currentProposal.id)
    queryClient.setQueryData<ReadingPlan | null>(['active-reading-plan'], confirmed)
    if (currentProposal.kind === 'REPLAN') {
      previousPlan.value = basePlan.value
      replanRequestId = null
      notice.value = `计划已升级至版本 ${confirmed.version}`
    } else {
      notice.value = '阅读计划已启用'
    }
    proposal.value = null
    initialRequest = null
    basePlan.value = null
    basePlanError.value = ''
  } catch (cause) {
    planError.value = planErrorMessage(cause)
    if (cause instanceof ApiError
        && cause.code === 409
        && /base plan version is no longer active/i.test(cause.message)) {
      proposal.value = null
      basePlan.value = null
      basePlanError.value = ''
      replanRequestId = null
      await refetch()
    } else if (cause instanceof ApiError && cause.code === 409) {
      await reconcileProposal()
    }
  } finally {
    planAction.value = null
  }
}

async function rejectProposal(): Promise<void> {
  if (!proposal.value || planAction.value) return
  planAction.value = 'reject'
  planError.value = ''
  try {
    proposal.value = await rejectPlanProposal(proposal.value.id)
    initialRequest = null
    if (proposal.value.kind === 'REPLAN') replanRequestId = null
  } catch (cause) {
    planError.value = planErrorMessage(cause)
  } finally {
    planAction.value = null
  }
}

async function refreshProposal(): Promise<void> {
  if (!proposal.value || planAction.value) return
  planAction.value = 'refresh'
  planError.value = ''
  try {
    await reconcileProposal()
  } finally {
    planAction.value = null
  }
}

async function reconcileProposal(): Promise<void> {
  if (!proposal.value) return
  const currentProposal = proposal.value
  try {
    const current = await getPlanProposal(currentProposal.id)
    proposal.value = current
    if (current.status !== 'PENDING' && current.kind === 'REPLAN') replanRequestId = null
    if (current.status === 'CONFIRMED') {
      await refetch()
      if (current.kind === 'REPLAN') previousPlan.value = basePlan.value
      proposal.value = null
      basePlan.value = null
      planError.value = ''
      notice.value = current.kind === 'REPLAN' ? '计划调整已启用' : '阅读计划已启用'
    }
  } catch (cause) {
    planError.value = planErrorMessage(cause)
  }
}

function dismissProposal(): void {
  if (proposal.value?.kind === 'REPLAN') replanRequestId = null
  planError.value = ''
  proposal.value = null
  initialRequest = null
  basePlan.value = null
  basePlanError.value = ''
  showInitialForm.value = !activePlan.value
}

async function evaluatePlan(): Promise<void> {
  if (!activePlan.value || planAction.value) return
  planAction.value = 'replan'
  planError.value = ''
  basePlan.value = null
  basePlanError.value = ''
  replanRequestId ??= crypto.randomUUID()
  try {
    const next = await createReplanProposal(replanRequestId)
    proposal.value = next
    void loadBasePlan()
  } catch (cause) {
    planError.value = planErrorMessage(cause)
  } finally {
    planAction.value = null
  }
}

async function loadBasePlan(): Promise<void> {
  if (!proposal.value?.basePlanId || basePlanLoading.value) return
  basePlanLoading.value = true
  basePlanError.value = ''
  try {
    basePlan.value = await getPlan(proposal.value.basePlanId)
  } catch (cause) {
    basePlanError.value = planErrorMessage(cause)
  } finally {
    basePlanLoading.value = false
  }
}
</script>

<template>
  <div v-if="isPending" class="grid min-h-[520px] place-items-center" role="status">
    <div class="text-center">
      <LoaderCircle class="mx-auto animate-spin text-[#7A7770]" :size="24" aria-hidden="true" />
      <p class="mt-3 text-xs tracking-[0.08em] text-[#7A7770]">正在读取阅读计划</p>
    </div>
  </div>

  <div v-else-if="isError" class="grid min-h-[520px] place-items-center text-center" role="alert">
    <div>
      <p class="font-serif text-2xl">阅读计划暂时无法加载</p>
      <p class="mt-3 text-sm text-[#7A7770]">{{ errorMessage }}</p>
      <button type="button" class="focus-ring mt-6 rounded bg-[#1A1918] px-5 py-2.5 text-sm text-white" @click="refetch()">
        重新加载
      </button>
    </div>
  </div>

  <PlanProposalReview
    v-else-if="proposal"
    :proposal="proposal"
    :book-titles="bookTitles"
    :base-plan="basePlan"
    :base-plan-loading="basePlanLoading"
    :base-plan-error="basePlanError"
    :busy-action="planAction"
    :error="planError"
    @confirm="confirmProposal"
    @reject="rejectProposal"
    @refresh="refreshProposal"
    @dismiss="dismissProposal"
    @load-base-plan="loadBasePlan"
  />

  <InitialPlanForm
    v-else-if="showInitialForm && !activePlan"
    :books="books"
    :books-loading="booksQuery.isPending.value"
    :books-error="booksError"
    :busy="proposalBusy"
    :server-error="planError"
    @generate="generateInitialPlan"
    @cancel="closeInitialForm"
  />

  <section v-else-if="activePlan" class="mt-7" aria-labelledby="active-plan-heading">
    <div class="flex flex-wrap items-end justify-between gap-4 border-b border-[#E5E2DC] pb-6">
      <div>
        <p class="text-[10px] tracking-[0.16em] text-[#8C8881]">CURRENT PLAN · V{{ activePlan.version }}</p>
        <h2 id="active-plan-heading" class="mt-3 font-serif text-3xl">当前阅读计划</h2>
        <p class="mt-2 text-xs text-[#7A7770]">{{ formatPlanRange(activePlan.startDate, activePlan.endDate) }}</p>
      </div>
      <div class="flex flex-wrap items-center gap-3">
        <button
          type="button"
          class="focus-ring inline-flex h-9 items-center gap-2 rounded border border-[#D8D4CC] px-3 text-xs disabled:opacity-60"
          :disabled="planAction !== null"
          @click="evaluatePlan"
        >
          <LoaderCircle v-if="planAction === 'replan'" class="animate-spin" :size="13" aria-hidden="true" />
          <RefreshCw v-else :size="13" aria-hidden="true" />
          立即评估
        </button>
        <RouterLink to="/progress?tab=stats" class="focus-ring inline-flex items-center gap-1.5 text-xs text-[#7A7770] hover:text-[#1A1918]">
          <ChartColumn :size="14" aria-hidden="true" />
          阅读统计
        </RouterLink>
      </div>
    </div>

    <div class="mt-5 grid grid-cols-3 divide-x divide-[#E5E2DC] border-y border-[#E5E2DC] py-4 text-center">
      <div>
        <p class="text-[10px] text-[#8C8881]">每日目标</p>
        <p class="mt-2 font-serif text-xl">{{ activePlan.dailyMinutes }} 分钟</p>
      </div>
      <div>
        <p class="text-[10px] text-[#8C8881]">已完成</p>
        <p class="mt-2 font-serif text-xl">{{ completedCount }} / {{ activePlan.items.length }}</p>
      </div>
      <div>
        <p class="text-[10px] text-[#8C8881]">已跳过</p>
        <p class="mt-2 font-serif text-xl">{{ skippedCount }}</p>
      </div>
    </div>

    <p v-if="notice" class="mt-4 border-l-2 border-[#1A1918] pl-3 text-xs text-[#7A7770]" role="status">{{ notice }}</p>
    <p v-if="updateError" class="mt-4 border-l-2 border-[#8B4940] pl-3 text-xs text-[#8B4940]" role="alert">{{ updateError }}</p>
    <p v-if="planError" class="mt-4 border-l-2 border-[#8B4940] pl-3 text-xs text-[#8B4940]" role="alert">{{ planError }}</p>

    <PlanSchedule
      :entries="entries"
      editable
      :busy-item-id="busyItemId"
      @update-status="changeStatus"
    />

    <footer class="mt-6 flex flex-wrap items-center justify-between gap-3 text-[11px] text-[#8C8881]">
      <span class="inline-flex items-center gap-1.5"><CalendarDays :size="13" aria-hidden="true" /> 按本地日期安排</span>
      <span class="inline-flex items-center gap-1.5"><Clock3 :size="13" aria-hidden="true" /> 时长为估算值</span>
    </footer>

    <details v-if="previousPlan" class="mt-6 border-y border-[#E5E2DC]">
      <summary class="cursor-pointer py-3 text-xs text-[#7A7770]">查看上一版本 v{{ previousPlan.version }} · 只读</summary>
      <div class="pb-3">
        <PlanSchedule :entries="previousEntries" />
      </div>
    </details>
  </section>

  <section v-else class="mt-7 grid min-h-[440px] place-items-center border-y border-[#E5E2DC] text-center" aria-labelledby="empty-plan-heading">
    <div>
      <CalendarDays class="mx-auto text-[#9A968F]" :size="32" :stroke-width="1.2" aria-hidden="true" />
      <h2 id="empty-plan-heading" class="mt-5 font-serif text-2xl">还没有进行中的阅读计划</h2>
      <p class="mt-3 text-sm text-[#7A7770]">先在书架中准备至少一本已解析的书籍。</p>
      <div class="mt-6 flex flex-wrap items-center justify-center gap-4">
        <button type="button" class="focus-ring inline-flex items-center gap-2 rounded bg-[#1A1918] px-5 py-2.5 text-sm text-white" @click="openInitialForm">
          <Sparkles :size="15" aria-hidden="true" />
          生成计划
        </button>
        <RouterLink to="/books" class="focus-ring inline-flex items-center gap-1 text-sm text-[#7A7770] underline underline-offset-4">
          前往书架
          <ArrowRight :size="14" aria-hidden="true" />
        </RouterLink>
      </div>
    </div>
  </section>
</template>
