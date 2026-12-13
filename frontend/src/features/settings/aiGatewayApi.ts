import { apiRequest } from '@/shared/api/http'

export interface AiBreakdownRow {
  key: string
  calls: number
  totalTokens: number
  totalCostUsd: number
  avgLatencyMs: number
}

export interface AiUsageSummary {
  windowDays: number
  totalCalls: number
  successCalls: number
  failedCalls: number
  budgetBlockedCalls: number
  fallbackCalls: number
  promptTokens: number
  completionTokens: number
  totalTokens: number
  totalCostUsd: number
  actualUsageCalls: number
  estimatedUsageCalls: number
  unknownUsageCalls: number
  avgLatencyMs: number
  avgFirstTokenMs: number | null
  byPhase: AiBreakdownRow[]
  byModel: AiBreakdownRow[]
  byTaskKind: AiBreakdownRow[]
}

export interface AiBudgetStatus {
  enabled: boolean
  byokExempt: boolean
  userUsingByok: boolean
  softDegraded: boolean
  dailyTokensUsed: number
  dailyTokenLimit: number
  dailyCostUsdUsed: number
  dailyCostUsdLimit: number
  monthlyCostUsdUsed: number
  monthlyCostUsdLimit: number
  perRunTokenLimit: number
  perRunCostUsdLimit: number
}

export interface AiGatewayStatus {
  routingEnabled: boolean
  budgetEnabled: boolean
  streamUsageEnabled: boolean
  userUsingByok: boolean
  providers: string[]
  routes: Record<string, { primary?: string; fallbacks?: string[] }>
  circuitBreakers: Record<string, string>
}

export function getAiUsageSummary(days = 30): Promise<AiUsageSummary> {
  return apiRequest<AiUsageSummary>({
    method: 'GET',
    url: '/ai/usage/summary',
    params: { days },
  })
}

export function getAiBudgetStatus(): Promise<AiBudgetStatus> {
  return apiRequest<AiBudgetStatus>({
    method: 'GET',
    url: '/ai/budget',
  })
}

export function getAiGatewayStatus(): Promise<AiGatewayStatus> {
  return apiRequest<AiGatewayStatus>({
    method: 'GET',
    url: '/ai/gateway/status',
  })
}
