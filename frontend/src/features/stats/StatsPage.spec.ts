import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import {
  buildHeatmap,
  calculateReadingMetrics,
  formatHeatmapRange,
  formatReadingDuration,
  WEEKDAY_LABELS,
} from './heatmap'
import { getReadingHeatmap, getReadingSummary } from './statsApi'
import StatsPage from './StatsPage.vue'

vi.mock('./statsApi', () => ({
  getReadingSummary: vi.fn(),
  getReadingHeatmap: vi.fn(),
}))

function mountPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  return mount(StatsPage, {
    global: {
      plugins: [[VueQueryPlugin, { queryClient }]],
      stubs: { AppSidebar: true, MobileNav: true, RouterLink: true, ReadingPatterns: true },
    },
  })
}

describe('StatsPage', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(getReadingSummary).mockResolvedValue({
      totalSeconds: 3665,
      todaySeconds: 125,
      totalSessions: 4,
    })
    vi.mocked(getReadingHeatmap).mockResolvedValue([
      { date: '2026-12-05', totalSeconds: 900 },
      { date: '2026-12-06', totalSeconds: 3_600 },
    ])
  })

  it('formats duration values for zero, minutes, and hours', () => {
    expect(formatReadingDuration(0)).toBe('0 分钟')
    expect(formatReadingDuration(125)).toBe('2 分钟')
    expect(formatReadingDuration(3_665)).toBe('1 小时 1 分钟')
  })

  it('fills a sparse 90-day heatmap and maps reading intensity levels', () => {
    const model = buildHeatmap([
      { date: '2026-12-05', totalSeconds: 900 },
      { date: '2026-12-06', totalSeconds: 3_600 },
    ], 90, new Date(2026, 11, 6))

    expect(model.cells).toHaveLength(90)
    expect(model.cells.filter((cell) => cell.totalSeconds === 0)).toHaveLength(88)
    expect(model.cells.find((cell) => cell.date === '2026-12-05')?.level).toBe(2)
    expect(model.cells.find((cell) => cell.date === '2026-12-06')?.level).toBe(4)
    expect(model.weeks[0]?.days[0]).toBeNull()
    expect(model.weeks.at(-1)?.days[6]?.date).toBe('2026-12-06')
    expect(model.monthLabels.map((item) => item.label)).toEqual(['9月', '10月', '11月', '12月'])
    expect(WEEKDAY_LABELS).toEqual(['一', '', '三', '', '五', '', ''])
  })

  it('does not render future cells after the end date', () => {
    const model = buildHeatmap([], 90, new Date(2026, 11, 9))
    const lastWeek = model.weeks.at(-1)!
    expect(lastWeek.days[3]).toBeNull()
    expect(lastWeek.days[4]).toBeNull()
    expect(lastWeek.days[5]).toBeNull()
    expect(lastWeek.days[6]).toBeNull()
  })

  it('hides a too-narrow leading month label instead of overlapping the next month', () => {
    const model = buildHeatmap([], 20, new Date(2026, 0, 10))
    expect(model.monthLabels.map((item) => item.label)).toEqual(['1月'])
  })

  it('calculates active-day metrics and reading streaks', () => {
    const model = buildHeatmap([
      { date: '2026-12-01', totalSeconds: 60 },
      { date: '2026-12-04', totalSeconds: 60 },
      { date: '2026-12-05', totalSeconds: 60 },
      { date: '2026-12-06', totalSeconds: 60 },
    ], 365, new Date(2026, 11, 6))
    expect(calculateReadingMetrics(model.cells)).toMatchObject({
      activeDays: 4,
      yearTotalSeconds: 240,
      averageSeconds: 60,
      currentStreak: 3,
      longestStreak: 3,
    })
    expect(formatHeatmapRange(model.cells)).toBe('2025.12 — 2026.12')
  })

  it('renders four summary cards and a fixed 365-day grid without range controls', async () => {
    const wrapper = mountPage()
    await flushPromises()
    expect(getReadingHeatmap).toHaveBeenCalledWith(365)
    expect(wrapper.findAll('[role="gridcell"]')).toHaveLength(365)
    expect(wrapper.find('section[aria-label="阅读统计概览"]').findAll('article')).toHaveLength(4)
    expect(wrapper.text()).toContain('累计阅读')
    expect(wrapper.text()).toContain('今日阅读')
    expect(wrapper.text()).toContain('日均阅读')
    expect(wrapper.text()).toContain('连续阅读')
    expect(wrapper.find('[role="group"]').exists()).toBe(false)
    expect(wrapper.text()).toContain('1 小时 1 分钟')
    expect(wrapper.text()).not.toContain('近一年共阅读')
    expect(wrapper.text()).not.toContain('累计阅读 4 次')
    expect(wrapper.text()).not.toContain('仅统计活跃阅读日')
    expect(wrapper.text()).not.toContain('近一年最长连续')
  })
})
