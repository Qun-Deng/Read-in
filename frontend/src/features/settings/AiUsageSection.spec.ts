import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import AiUsageSection from './AiUsageSection.vue'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))

function mockGatewayResponses(overrides?: {
  summary?: Record<string, unknown>
  budget?: Record<string, unknown>
  status?: Record<string, unknown>
}) {
  const summary = {
    windowDays: 30,
    totalCalls: 12,
    successCalls: 11,
    failedCalls: 1,
    budgetBlockedCalls: 0,
    fallbackCalls: 2,
    promptTokens: 4200,
    completionTokens: 1300,
    totalTokens: 5500,
    totalCostUsd: 0.0042,
    actualUsageCalls: 10,
    estimatedUsageCalls: 2,
    unknownUsageCalls: 0,
    avgLatencyMs: 640,
    avgFirstTokenMs: 185,
    byPhase: [
      { key: 'ANSWER', calls: 5, totalTokens: 3200, totalCostUsd: 0.0028, avgLatencyMs: 910 },
      { key: 'ASSESS', calls: 4, totalTokens: 1600, totalCostUsd: 0.001, avgLatencyMs: 420 },
    ],
    byModel: [
      { key: 'gpt-4o-mini', calls: 12, totalTokens: 5500, totalCostUsd: 0.0042, avgLatencyMs: 640 },
    ],
    byTaskKind: [
      { key: 'CROSS_BOOK_COMPARE', calls: 7, totalTokens: 4100, totalCostUsd: 0.0031, avgLatencyMs: 710 },
    ],
    ...overrides?.summary,
  }
  const budget = {
    enabled: true,
    byokExempt: true,
    userUsingByok: false,
    softDegraded: true,
    dailyTokensUsed: 8500,
    dailyTokenLimit: 10000,
    dailyCostUsdUsed: 0.42,
    dailyCostUsdLimit: 1.0,
    monthlyCostUsdUsed: 2.15,
    monthlyCostUsdLimit: 20.0,
    perRunTokenLimit: 3000,
    perRunCostUsdLimit: 0.25,
    ...overrides?.budget,
  }
  const status = {
    routingEnabled: true,
    budgetEnabled: true,
    streamUsageEnabled: true,
    userUsingByok: false,
    providers: ['system', 'deepseek'],
    routes: {},
    circuitBreakers: { llm: 'CLOSED', 'llm:deepseek': 'OPEN' },
    ...overrides?.status,
  }

  vi.mocked(apiRequest).mockImplementation(async (config: { url?: string; params?: { days?: number } }) => {
    if (config.url === '/ai/usage/summary') {
      return { ...summary, windowDays: config.params?.days ?? summary.windowDays }
    }
    if (config.url === '/ai/budget') return budget
    if (config.url === '/ai/gateway/status') return status
    throw new Error(`Unexpected URL: ${config.url}`)
  })
}

describe('AiUsageSection', () => {
  beforeEach(() => {
    vi.resetAllMocks()
  })

  it('renders KPI cards, budget soft-degrade notice, open circuit breaker, and breakdown tabs', async () => {
    mockGatewayResponses()

    const wrapper = mount(AiUsageSection)
    await flushPromises()

    expect(wrapper.text()).toContain('AI 用量与预算')
    expect(wrapper.text()).toContain('5,500')
    expect(wrapper.text()).toContain('$0.0042')
    expect(wrapper.text()).toContain('首字 185ms')
    expect(wrapper.text()).toContain('降级 2')
    expect(wrapper.text()).toContain('任务路由：已开启')
    expect(wrapper.text()).toContain('熔断异常：llm:deepseek(OPEN)')
    expect(wrapper.text()).toContain('今日用量已接近上限')
    expect(wrapper.text()).toContain('回答生成')
    expect(wrapper.text()).toContain('证据评估')

    // Switch breakdown tab to model
    const modelTab = wrapper.findAll('button[role="tab"]').find((b) => b.text() === '按模型')!
    await modelTab.trigger('click')
    expect(wrapper.text()).toContain('gpt-4o-mini')

    // Switch breakdown tab to task
    const taskTab = wrapper.findAll('button[role="tab"]').find((b) => b.text() === '按任务')!
    await taskTab.trigger('click')
    expect(wrapper.text()).toContain('两书比较')

    // Switch window to 7 days
    const sevenDays = wrapper.findAll('button[aria-pressed]').find((b) => b.text() === '7 天')!
    await sevenDays.trigger('click')
    await flushPromises()
    expect(apiRequest).toHaveBeenCalledWith({
      method: 'GET',
      url: '/ai/usage/summary',
      params: { days: 7 },
    })
  })

  it('shows BYOK exemption message when personal DeepSeek key is active', async () => {
    mockGatewayResponses({
      budget: { userUsingByok: true, byokExempt: true, softDegraded: false },
      status: { userUsingByok: true, circuitBreakers: { llm: 'CLOSED' } },
    })

    const wrapper = mount(AiUsageSection)
    await flushPromises()

    expect(wrapper.text()).toContain('当前使用个人 DeepSeek 密钥（BYOK）')
    expect(wrapper.text()).toContain('熔断器：正常')
  })

  it('shows retry button on load error and recovers when clicked', async () => {
    vi.mocked(apiRequest).mockRejectedValueOnce(new Error('network'))
    vi.mocked(apiRequest).mockRejectedValueOnce(new Error('network'))
    vi.mocked(apiRequest).mockRejectedValueOnce(new Error('network'))

    const wrapper = mount(AiUsageSection)
    await flushPromises()

    expect(wrapper.text()).toContain('暂时无法读取 AI 用量与预算信息')
    mockGatewayResponses({ summary: { totalCalls: 0, byPhase: [], byModel: [], byTaskKind: [] } })

    const retry = wrapper.findAll('button').find((b) => b.text() === '重新加载')!
    await retry.trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('近 30 天暂无 AI 调用记录')
  })
})
