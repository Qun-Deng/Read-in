<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  ArrowRight,
  CalendarDays,
  ChartColumn,
  Clock3,
  LoaderCircle,
} from 'lucide-vue-next'
import { useQuery, useQueryClient } from '@tanstack/vue-query'

import {
  activePlanQuery,
  updatePlanItem,
  type PlanItem,
  type PlanItemStatus,
  type ReadingPlan,
} from './planApi'
import PlanSchedule from './PlanSchedule.vue'
import {
  entriesFromPlan,
  formatPlanRange,
  planErrorMessage,
  replacePlanItem,
} from './planView'

const queryClient = useQueryClient()
const {
  data: activePlan,
  error,
  isError,
  isPending,
  refetch,
} = useQuery(activePlanQuery())
const busyItemId = ref<number | null>(null)
const updateError = ref('')
const notice = ref('')
const entries = computed(() => activePlan.value ? entriesFromPlan(activePlan.value) : [])
const completedCount = computed(() => activePlan.value?.items.filter(item => item.status === 'COMPLETED').length ?? 0)
const skippedCount = computed(() => activePlan.value?.items.filter(item => item.status === 'SKIPPED').length ?? 0)
const errorMessage = computed(() => planErrorMessage(error.value))

async function changeStatus(payload: { itemId: number; status: PlanItemStatus }): Promise<void> {
  if (busyItemId.value !== null) return
  busyItemId.value = payload.itemId
  updateError.value = ''
  notice.value = ''
  try {
    const updated = await updatePlanItem(payload.itemId, payload.status)
    queryClient.setQueryData<ReadingPlan | null>(
      ['active-reading-plan'],
      current => current ? replacePlanItem(current, updated as PlanItem) : current,
    )
    notice.value = '计划项状态已更新'
  } catch (cause) {
    updateError.value = planErrorMessage(cause)
  } finally {
    busyItemId.value = null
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

  <section v-else-if="activePlan" class="mt-7" aria-labelledby="active-plan-heading">
    <div class="flex flex-wrap items-end justify-between gap-4 border-b border-[#E5E2DC] pb-6">
      <div>
        <p class="text-[10px] tracking-[0.16em] text-[#8C8881]">CURRENT PLAN · V{{ activePlan.version }}</p>
        <h2 id="active-plan-heading" class="mt-3 font-serif text-3xl">当前阅读计划</h2>
        <p class="mt-2 text-xs text-[#7A7770]">{{ formatPlanRange(activePlan.startDate, activePlan.endDate) }}</p>
      </div>
      <RouterLink to="/stats" class="focus-ring inline-flex items-center gap-1.5 text-xs text-[#7A7770] hover:text-[#1A1918]">
        <ChartColumn :size="14" aria-hidden="true" />
        阅读统计
      </RouterLink>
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
  </section>

  <section v-else class="mt-7 grid min-h-[440px] place-items-center border-y border-[#E5E2DC] text-center" aria-labelledby="empty-plan-heading">
    <div>
      <CalendarDays class="mx-auto text-[#9A968F]" :size="32" :stroke-width="1.2" aria-hidden="true" />
      <h2 id="empty-plan-heading" class="mt-5 font-serif text-2xl">还没有进行中的阅读计划</h2>
      <p class="mt-3 text-sm text-[#7A7770]">先在书架中准备至少一本已解析的书籍。</p>
      <RouterLink to="/" class="focus-ring mt-6 inline-flex items-center gap-2 rounded bg-[#1A1918] px-5 py-2.5 text-sm text-white">
        前往书架
        <ArrowRight :size="15" aria-hidden="true" />
      </RouterLink>
    </div>
  </section>
</template>
