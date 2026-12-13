<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { RefreshCw } from 'lucide-vue-next'
import {
  type AiBreakdownRow,
  type AiBudgetStatus,
  type AiGatewayStatus,
  type AiUsageSummary,
  getAiBudgetStatus,
  getAiGatewayStatus,
  getAiUsageSummary,
} from './aiGatewayApi'

const WINDOW_OPTIONS = [7, 30, 90] as const
type BreakdownTab = 'phase' | 'model' | 'task'

const PHASE_LABELS: Record<string, string> = {
  DECISION: '决策规划',
  ASSESS: '证据评估',
  REWRITE: '检索改写',
  ANSWER: '回答生成',
  TITLE: '自动标题',
  MEMORY: '记忆整理',
  DIGEST: '章节摘要',
  EMBEDDING: '向量检索',
  GRAPH: '知识图谱',
  PLAN: '阅读计划',
  PROFILE: '画像推理',
  ECHO: '跨书回声',
  OTHER: '其他',
}

const TASK_LABELS: Record<string, string> = {
  EXPLAIN_SELECTION: '选句解释',
  ENTITY_RECALL: '人物回查',
  CROSS_BOOK_COMPARE: '两书比较',
  LEGACY: '通用对话',
  READING_AGENT: '伴读助手',
  CHAPTER_DIGEST: '章节摘要',
  PLAN_RANKING: '计划排序',
  PLAN_REPLAN: '计划重排',
  GRAPH_CONCEPT: '概念抽取',
  GRAPH_COMMUNITY: '主题社区',
  PROFILE_INFERENCE: '偏好推理',
  ECHO_JUDGE: '跨书回声',
  GENERAL: '常规调用',
}

const windowDays = ref<(typeof WINDOW_OPTIONS)[number]>(30)
const activeTab = ref<BreakdownTab>('phase')
const summary = ref<AiUsageSummary | null>(null)
const budget = ref<AiBudgetStatus | null>(null)
const status = ref<AiGatewayStatus | null>(null)
const loading = ref(false)
const error = ref('')

const activeRows = computed<AiBreakdownRow[]>(() => {
  if (!summary.value) return []
  if (activeTab.value === 'phase') return summary.value.byPhase ?? []
  if (activeTab.value === 'model') return summary.value.byModel ?? []
  return summary.value.byTaskKind ?? []
})

const openCircuitEntries = computed(() => {
  const breakers = status.value?.circuitBreakers ?? {}
  return Object.entries(breakers).filter(([, state]) => state !== 'CLOSED')
})

function formatNumber(value: number | null | undefined): string {
  return new Intl.NumberFormat('zh-CN').format(Math.round(Number(value ?? 0)))
}

function formatUsd(value: number | null | undefined): string {
  const num = Number(value ?? 0)
  if (!Number.isFinite(num) || num <= 0) return '$0.00'
  if (num < 0.01) return `$${num.toFixed(4)}`
  return `$${num.toFixed(2)}`
}

function formatMs(value: number | null | undefined): string {
  if (value === null || value === undefined || !Number.isFinite(Number(value))) return '—'
  const ms = Math.round(Number(value))
  return ms >= 1000 ? `${(ms / 1000).toFixed(1)}s` : `${ms}ms`
}

function usageRatio(used: number, limit: number): number {
  if (!limit || limit <= 0) return 0
  return Math.min(100, Math.max(0, Math.round((used / limit) * 100)))
}

function labelForRow(key: string): string {
  if (activeTab.value === 'phase') return PHASE_LABELS[key] ?? key
  if (activeTab.value === 'task') return TASK_LABELS[key] ?? key
  return key
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    const [nextSummary, nextBudget, nextStatus] = await Promise.all([
      getAiUsageSummary(windowDays.value),
      getAiBudgetStatus(),
      getAiGatewayStatus(),
    ])
    summary.value = nextSummary
    budget.value = nextBudget
    status.value = nextStatus
  } catch {
    error.value = '暂时无法读取 AI 用量与预算信息'
  } finally {
    loading.value = false
  }
}

function selectWindow(days: (typeof WINDOW_OPTIONS)[number]) {
  if (windowDays.value === days) return
  windowDays.value = days
  load()
}

defineExpose({ refresh: load })

onMounted(load)
</script>

<template>
  <section id="ai-usage" class="scroll-mt-6 border-b border-[#E5E2DC] py-7" aria-labelledby="ai-usage-heading">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <h2 id="ai-usage-heading" class="font-serif text-2xl">AI 用量与预算</h2>
        <p class="mt-1 text-xs text-[#7A7770]">
          按调用阶段、模型与任务记录真实或估算 Token 消耗，以及当前预算与熔断状态。
        </p>
      </div>
      <div class="flex items-center gap-2">
        <div class="inline-flex rounded border border-[#E5E2DC]" role="group" aria-label="统计时间范围">
          <button
            v-for="days in WINDOW_OPTIONS"
            :key="days"
            type="button"
            class="focus-ring h-8 px-2.5 text-xs transition-colors"
            :class="windowDays === days ? 'bg-[#1A1918] text-[#FCFBF9]' : 'text-[#7A7770] hover:text-[#1A1918]'"
            :aria-pressed="windowDays === days"
            @click="selectWindow(days)"
          >
            {{ days }} 天
          </button>
        </div>
        <button
          type="button"
          class="focus-ring inline-flex h-8 items-center gap-1.5 rounded border border-[#E5E2DC] px-2.5 text-xs text-[#5F5C56] hover:border-[#1A1918] hover:text-[#1A1918] disabled:opacity-50"
          :disabled="loading"
          aria-label="刷新 AI 用量"
          @click="load"
        >
          <RefreshCw :size="13" :class="{ 'animate-spin': loading }" aria-hidden="true" />
          刷新
        </button>
      </div>
    </div>

    <p v-if="error" role="alert" class="mt-4 text-sm text-[#8B4940]">{{ error }}</p>
    <button v-if="!summary && error" type="button" class="focus-ring mt-2 text-sm underline" @click="load">
      重新加载
    </button>
    <p v-else-if="!summary && loading" role="status" class="mt-4 text-sm text-[#7A7770]">正在读取用量账本…</p>

    <template v-if="summary">
      <div class="mt-5 grid grid-cols-2 gap-3 sm:grid-cols-4">
        <div class="rounded border border-[#E5E2DC] bg-[#FCFBF9] p-3.5">
          <p class="text-xs text-[#7A7770]">近 {{ summary.windowDays }} 天调用</p>
          <p class="mt-1.5 text-xl font-medium tabular-nums">{{ formatNumber(summary.totalCalls) }}</p>
          <p class="mt-1 text-[11px] text-[#8C8881] tabular-nums">
            成功 {{ formatNumber(summary.successCalls) }}
            <template v-if="summary.fallbackCalls > 0"> · 降级 {{ formatNumber(summary.fallbackCalls) }}</template>
            <template v-if="summary.budgetBlockedCalls > 0"> · 拦截 {{ formatNumber(summary.budgetBlockedCalls) }}</template>
          </p>
        </div>

        <div class="rounded border border-[#E5E2DC] bg-[#FCFBF9] p-3.5">
          <p class="text-xs text-[#7A7770]">累计 Token</p>
          <p class="mt-1.5 text-xl font-medium tabular-nums">{{ formatNumber(summary.totalTokens) }}</p>
          <p class="mt-1 text-[11px] text-[#8C8881] tabular-nums">
            输入 {{ formatNumber(summary.promptTokens) }} / 输出 {{ formatNumber(summary.completionTokens) }}
          </p>
        </div>

        <div class="rounded border border-[#E5E2DC] bg-[#FCFBF9] p-3.5">
          <p class="text-xs text-[#7A7770]">估算费用</p>
          <p class="mt-1.5 text-xl font-medium tabular-nums">{{ formatUsd(summary.totalCostUsd) }}</p>
          <p class="mt-1 text-[11px] text-[#8C8881] tabular-nums">
            真实 {{ formatNumber(summary.actualUsageCalls) }} · 估算 {{ formatNumber(summary.estimatedUsageCalls) }}
          </p>
        </div>

        <div class="rounded border border-[#E5E2DC] bg-[#FCFBF9] p-3.5">
          <p class="text-xs text-[#7A7770]">平均响应</p>
          <p class="mt-1.5 text-xl font-medium tabular-nums">{{ formatMs(summary.avgLatencyMs) }}</p>
          <p class="mt-1 text-[11px] text-[#8C8881] tabular-nums">
            首字 {{ formatMs(summary.avgFirstTokenMs) }}
          </p>
        </div>
      </div>

      <div v-if="budget" class="mt-4 rounded border border-[#E5E2DC] p-4">
        <div class="flex flex-wrap items-center justify-between gap-2 text-xs">
          <span class="font-medium text-[#1A1918]">预算与网关状态</span>
          <div class="flex flex-wrap items-center gap-2 text-[11px] text-[#7A7770]">
            <span>任务路由：{{ status?.routingEnabled ? '已开启' : '默认模型' }}</span>
            <span>·</span>
            <span v-if="openCircuitEntries.length === 0">熔断器：正常</span>
            <span v-else class="text-[#8B4940]">
              熔断异常：{{ openCircuitEntries.map(([name, state]) => `${name}(${state})`).join('、') }}
            </span>
          </div>
        </div>

        <p v-if="budget.userUsingByok && budget.byokExempt" class="mt-2.5 text-xs text-[#5F5C56]">
          当前使用个人 DeepSeek 密钥（BYOK），不受平台预算硬上限限制；请求失败时也不会跨供应商静默降级。
        </p>

        <template v-else-if="budget.enabled">
          <p v-if="budget.softDegraded" role="status" class="mt-2.5 text-xs text-[#8B4940]">
            今日用量已接近上限，系统已自动跳过非核心后台任务（自动标题、记忆整理、章节摘要），前台问答不受影响。
          </p>
          <div class="mt-3 grid gap-3 sm:grid-cols-3">
            <div>
              <div class="flex items-center justify-between text-xs tabular-nums">
                <span class="text-[#7A7770]">今日 Token</span>
                <span>{{ formatNumber(budget.dailyTokensUsed) }} / {{ formatNumber(budget.dailyTokenLimit) }}</span>
              </div>
              <div class="mt-1.5 h-1.5 overflow-hidden rounded-full bg-[#ECE8E1]">
                <div
                  class="h-full rounded-full bg-[#1A1918] transition-all"
                  :style="{ width: `${usageRatio(budget.dailyTokensUsed, budget.dailyTokenLimit)}%` }"
                />
              </div>
            </div>
            <div>
              <div class="flex items-center justify-between text-xs tabular-nums">
                <span class="text-[#7A7770]">今日费用</span>
                <span>{{ formatUsd(budget.dailyCostUsdUsed) }} / {{ formatUsd(budget.dailyCostUsdLimit) }}</span>
              </div>
              <div class="mt-1.5 h-1.5 overflow-hidden rounded-full bg-[#ECE8E1]">
                <div
                  class="h-full rounded-full bg-[#1A1918] transition-all"
                  :style="{ width: `${usageRatio(budget.dailyCostUsdUsed, budget.dailyCostUsdLimit)}%` }"
                />
              </div>
            </div>
            <div>
              <div class="flex items-center justify-between text-xs tabular-nums">
                <span class="text-[#7A7770]">本月费用</span>
                <span>{{ formatUsd(budget.monthlyCostUsdUsed) }} / {{ formatUsd(budget.monthlyCostUsdLimit) }}</span>
              </div>
              <div class="mt-1.5 h-1.5 overflow-hidden rounded-full bg-[#ECE8E1]">
                <div
                  class="h-full rounded-full bg-[#1A1918] transition-all"
                  :style="{ width: `${usageRatio(budget.monthlyCostUsdUsed, budget.monthlyCostUsdLimit)}%` }"
                />
              </div>
            </div>
          </div>
        </template>

        <p v-else class="mt-2.5 text-xs text-[#7A7770] tabular-nums">
          今日已用 {{ formatNumber(budget.dailyTokensUsed) }} tokens（{{ formatUsd(budget.dailyCostUsdUsed) }}），本月累计
          {{ formatUsd(budget.monthlyCostUsdUsed) }}；预算硬拦截未开启。
        </p>
      </div>

      <div class="mt-5">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex gap-2" role="tablist" aria-label="用量分类维度">
            <button
              type="button"
              role="tab"
              :aria-selected="activeTab === 'phase'"
              class="focus-ring rounded border px-2.5 py-1 text-xs"
              :class="activeTab === 'phase' ? 'border-[#1A1918] text-[#1A1918]' : 'border-[#E5E2DC] text-[#7A7770]'"
              @click="activeTab = 'phase'"
            >
              按阶段
            </button>
            <button
              type="button"
              role="tab"
              :aria-selected="activeTab === 'model'"
              class="focus-ring rounded border px-2.5 py-1 text-xs"
              :class="activeTab === 'model' ? 'border-[#1A1918] text-[#1A1918]' : 'border-[#E5E2DC] text-[#7A7770]'"
              @click="activeTab = 'model'"
            >
              按模型
            </button>
            <button
              type="button"
              role="tab"
              :aria-selected="activeTab === 'task'"
              class="focus-ring rounded border px-2.5 py-1 text-xs"
              :class="activeTab === 'task' ? 'border-[#1A1918] text-[#1A1918]' : 'border-[#E5E2DC] text-[#7A7770]'"
              @click="activeTab = 'task'"
            >
              按任务
            </button>
          </div>
        </div>

        <p v-if="activeRows.length === 0" class="mt-4 text-xs text-[#8C8881]">
          近 {{ summary.windowDays }} 天暂无 AI 调用记录。
        </p>
        <div v-else class="mt-3 divide-y divide-[#ECE8E1] rounded border border-[#E5E2DC]">
          <div
            v-for="row in activeRows"
            :key="row.key"
            class="flex flex-wrap items-center justify-between gap-x-4 gap-y-1 px-3.5 py-2.5 text-xs"
          >
            <span class="min-w-0 truncate font-medium text-[#1A1918]">{{ labelForRow(row.key) }}</span>
            <div class="flex flex-wrap items-center gap-x-4 gap-y-1 text-[#5F5C56] tabular-nums">
              <span>{{ formatNumber(row.calls) }} 次</span>
              <span>{{ formatNumber(row.totalTokens) }} tok</span>
              <span>{{ formatUsd(row.totalCostUsd) }}</span>
              <span class="text-[#8C8881]">{{ formatMs(row.avgLatencyMs) }}</span>
            </div>
          </div>
        </div>
      </div>
    </template>
  </section>
</template>
