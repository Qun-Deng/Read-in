<script setup lang="ts">
import { ArrowRight, Minus, Pencil, Plus } from 'lucide-vue-next'

import type { PlanDraftDiff, PlanDraftItem, DiffAction } from './planApi'
import { formatPlanDate, formatReadingRange } from './planView'

defineProps<{
  diff: PlanDraftDiff
}>()

const actionLabels: Record<DiffAction, string> = {
  ADDED: '新增',
  REMOVED: '移除',
  MODIFIED: '调整',
}

function actionIcon(action: DiffAction) {
  if (action === 'ADDED') return Plus
  if (action === 'REMOVED') return Minus
  return Pencil
}

function itemLabel(item: PlanDraftItem): string {
  return `${formatPlanDate(item.scheduledDate)} · ${item.bookTitle} · ${formatReadingRange(item)} · ${item.plannedMinutes} 分钟`
}
</script>

<template>
  <div>
    <div class="grid grid-cols-4 divide-x divide-[#E5E2DC] border-y border-[#E5E2DC] py-3 text-center">
      <div>
        <p class="text-[10px] text-[#8C8881]">保留</p>
        <p class="mt-1 font-serif text-lg">{{ diff.preservedPastItemCount }}</p>
      </div>
      <div>
        <p class="text-[10px] text-[#8C8881]">新增</p>
        <p class="mt-1 font-serif text-lg">{{ diff.addedItemCount }}</p>
      </div>
      <div>
        <p class="text-[10px] text-[#8C8881]">移除</p>
        <p class="mt-1 font-serif text-lg">{{ diff.removedItemCount }}</p>
      </div>
      <div>
        <p class="text-[10px] text-[#8C8881]">调整</p>
        <p class="mt-1 font-serif text-lg">{{ diff.modifiedItemCount }}</p>
      </div>
    </div>

    <ol v-if="diff.changes.length" class="border-t border-[#E5E2DC]">
      <li v-for="(change, index) in diff.changes" :key="`${change.action}-${index}`" class="border-b border-[#E5E2DC] py-4">
        <div class="flex items-center gap-2 text-[10px] text-[#7A7770]">
          <component :is="actionIcon(change.action)" :size="13" aria-hidden="true" />
          {{ actionLabels[change.action] }}
        </div>
        <div class="mt-3 grid gap-2 text-xs leading-5 sm:grid-cols-[minmax(0,1fr)_18px_minmax(0,1fr)] sm:items-center">
          <p v-if="change.before" class="min-w-0 border-l border-[#D8D4CC] pl-3 text-[#7A7770] [overflow-wrap:anywhere]">
            {{ itemLabel(change.before) }}
          </p>
          <span v-else class="pl-3 text-[#9A968F]">未安排</span>
          <ArrowRight class="hidden text-[#9A968F] sm:block" :size="14" aria-hidden="true" />
          <p v-if="change.after" class="min-w-0 border-l border-[#777168] pl-3 text-[#1A1918] [overflow-wrap:anywhere]">
            {{ itemLabel(change.after) }}
          </p>
          <span v-else class="pl-3 text-[#9A968F]">不再安排</span>
        </div>
      </li>
    </ol>
    <p v-else class="border-t border-[#E5E2DC] py-6 text-center text-sm text-[#7A7770]">没有未来计划项变化</p>
  </div>
</template>
