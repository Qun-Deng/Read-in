<script setup lang="ts">
import { ref } from 'vue'
import { formatTurnUsage, getRunCosts, type ReadingAgentTurnUsage } from './agentApi'

const props = defineProps<{ usage: ReadingAgentTurnUsage }>()
const costs = ref<Awaited<ReturnType<typeof getRunCosts>>>()
const failed = ref(false)
const loading = ref(false)

async function toggle(event: Event) {
  if (!(event.target as HTMLDetailsElement).open || !props.usage.runId || loading.value) return
  failed.value = false
  loading.value = true
  try {
    costs.value = await getRunCosts(props.usage.runId)
  } catch {
    failed.value = true
  } finally {
    loading.value = false
  }
}

function cost(value: number | null) {
  if (value == null) return '费用未知'
  if (value === 0) return '$0'
  return value < 0.000001 ? '< $0.000001' : '$' + value.toFixed(6)
}
</script>

<template>
  <details
    v-if="usage.runId && usage.model !== 'direct-stats'"
    class="max-w-full tabular-nums [overflow-wrap:anywhere]"
    data-testid="turn-usage-meta"
    @toggle="toggle"
  >
    <summary class="cursor-pointer hover:text-[#3F3D39]" title="本轮前台用量与后台费用">
      {{ formatTurnUsage(usage) }}
    </summary>
    <p v-if="loading">正在查询费用…</p>
    <p v-else-if="failed">暂时无法查询费用</p>
    <p v-else-if="costs" class="mt-1">
      前台 {{ costs.foregroundCalls }} 次 · {{ cost(costs.foregroundCostUsd) }}
      / 后台 {{ costs.backgroundCalls }} 次 · {{ cost(costs.backgroundCostUsd) }}
    </p>
  </details>
  <span v-else class="tabular-nums" data-testid="turn-usage-meta">{{ formatTurnUsage(usage) }}</span>
</template>
