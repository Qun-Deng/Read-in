<script setup lang="ts">
import { computed } from 'vue'
import { CalendarDays, ChartColumn, Waypoints } from 'lucide-vue-next'
import { useRoute, useRouter } from 'vue-router'

import PlanPanel from '@/features/plan/PlanPanel.vue'
import GraphView from '@/features/graph/GraphView.vue'
import StatsPanel from '@/features/stats/StatsPanel.vue'
import AppShell from '@/shared/components/AppShell.vue'
import PageHeader from '@/shared/components/PageHeader.vue'

type ProgressTab = 'plan' | 'stats' | 'graph'

const tabs = [
  { value: 'plan', label: '阅读计划', icon: CalendarDays },
  { value: 'stats', label: '统计与回顾', icon: ChartColumn },
  { value: 'graph', label: '互文图谱', icon: Waypoints },
] as const

const route = useRoute()
const router = useRouter()
const activeTab = computed<ProgressTab>(() =>
  route.query.tab === 'stats' || route.query.tab === 'graph' ? route.query.tab : 'plan')

function selectTab(tab: ProgressTab): void {
  void router.replace({ query: { ...route.query, tab: tab === 'plan' ? undefined : tab } })
}
</script>

<template>
  <AppShell active="progress">
    <PageHeader eyebrow="READING PROGRESS" title="阅读进程">今天读什么 · 读了多少 · 读得怎样</PageHeader>

    <nav class="mt-5 flex flex-wrap items-center gap-x-3 gap-y-2 border-b border-[#E5E2DC] sm:gap-x-7" role="tablist" aria-label="阅读进程">
      <button
        v-for="tab in tabs"
        :key="tab.value"
        type="button"
        role="tab"
        class="focus-ring relative flex items-center gap-2 pb-3 text-sm"
        :class="activeTab === tab.value ? 'text-[#1A1918]' : 'text-[#8C8881] hover:text-[#1A1918]'"
        :aria-selected="activeTab === tab.value"
        @click="selectTab(tab.value)"
      >
        <component :is="tab.icon" :size="15" aria-hidden="true" />
        {{ tab.label }}
        <span v-if="activeTab === tab.value" class="absolute inset-x-0 -bottom-px h-px bg-[#1A1918]" aria-hidden="true" />
      </button>
    </nav>

    <KeepAlive>
      <component :is="activeTab === 'plan' ? PlanPanel : StatsPanel" v-if="activeTab !== 'graph'" />
    </KeepAlive>
    <GraphView v-if="activeTab === 'graph'" class="mt-6" aria-label="全书架互文图谱" />
  </AppShell>
</template>
