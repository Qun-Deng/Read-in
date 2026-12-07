<script setup lang="ts">
import { computed } from 'vue'
import { ArrowUpRight, BookOpen, LoaderCircle } from 'lucide-vue-next'

import type { PlanItemStatus } from './planApi'
import {
  formatReadingRange,
  groupScheduleEntries,
  PLAN_STATUS_LABELS,
  type ScheduleEntry,
} from './planView'

const props = withDefaults(defineProps<{
  entries: ScheduleEntry[]
  editable?: boolean
  busyItemId?: number | null
}>(), {
  editable: false,
  busyItemId: null,
})
const emit = defineEmits<{
  updateStatus: [payload: { itemId: number; status: PlanItemStatus }]
}>()

const days = computed(() => groupScheduleEntries(props.entries))

function updateStatus(entry: ScheduleEntry, event: Event): void {
  if (!entry.id) return
  emit('updateStatus', {
    itemId: entry.id,
    status: (event.target as HTMLSelectElement).value as PlanItemStatus,
  })
}

function statusClass(status: PlanItemStatus): string {
  if (status === 'COMPLETED') return 'border-[#9BAD9A] text-[#3E5141]'
  if (status === 'SKIPPED') return 'border-[#CFC5BE] text-[#8C7368]'
  return 'border-[#D8D4CC] text-[#6F6A62]'
}
</script>

<template>
  <div v-if="days.length" class="mt-6 border-t border-[#E5E2DC]">
    <section v-for="day in days" :key="day.date" class="border-b border-[#E5E2DC] py-5" :aria-labelledby="`day-${day.date}`">
      <header class="flex flex-wrap items-baseline justify-between gap-2">
        <h3 :id="`day-${day.date}`" class="font-serif text-xl">{{ day.label }}</h3>
        <p class="text-[11px] tabular-nums text-[#8C8881]">{{ day.totalMinutes }} 分钟</p>
      </header>

      <div class="mt-2">
        <article
          v-for="entry in day.entries"
          :key="entry.id ?? `${entry.scheduledDate}-${entry.position}`"
          class="grid gap-3 py-3 md:grid-cols-[minmax(0,1fr)_auto] md:items-center"
        >
          <div class="min-w-0">
            <div class="flex min-w-0 items-center gap-2">
              <BookOpen class="shrink-0 text-[#8C8881]" :size="14" aria-hidden="true" />
              <p class="min-w-0 truncate text-sm" :title="entry.bookTitle">{{ entry.bookTitle }}</p>
            </div>
            <p class="mt-1 pl-6 text-[11px] text-[#8C8881]">
              {{ formatReadingRange(entry) }} · {{ entry.plannedMinutes }} 分钟
            </p>
          </div>

          <div class="flex flex-wrap items-center gap-3 pl-6 md:justify-end md:pl-0">
            <label v-if="editable && entry.id" class="relative">
              <span class="sr-only">计划项状态</span>
              <select
                class="focus-ring h-8 border border-[#E5E2DC] bg-transparent px-2 text-xs text-[#5F5C56] disabled:opacity-50"
                :value="entry.status ?? 'PLANNED'"
                :disabled="busyItemId === entry.id"
                @change="updateStatus(entry, $event)"
              >
                <option v-for="(label, status) in PLAN_STATUS_LABELS" :key="status" :value="status">{{ label }}</option>
              </select>
              <LoaderCircle
                v-if="busyItemId === entry.id"
                class="pointer-events-none absolute -right-5 top-1/2 -translate-y-1/2 animate-spin text-[#7A7770]"
                :size="13"
                aria-hidden="true"
              />
            </label>
            <span
              v-else-if="entry.status"
              class="border px-2 py-1 text-[10px]"
              :class="statusClass(entry.status)"
            >
              {{ PLAN_STATUS_LABELS[entry.status] }}
            </span>

            <RouterLink
              v-if="entry.bookId"
              :to="{ name: 'reader', params: { bookId: entry.bookId }, query: { spine: String(entry.startSpineIndex) } }"
              class="focus-ring inline-flex items-center gap-1 text-xs text-[#6F6A62] underline underline-offset-4 hover:text-[#1A1918]"
            >
              打开原文
              <ArrowUpRight :size="12" aria-hidden="true" />
            </RouterLink>
          </div>
        </article>
      </div>
    </section>
  </div>
</template>
