import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { buildHeatmap, formatReadingDuration, WEEKDAY_LABELS } from './heatmap'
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
      stubs: { AppSidebar: true },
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

  it('defaults to 365 days and switches to a complete 90-day grid', async () => {
    const wrapper = mountPage()
    await flushPromises()
    expect(getReadingHeatmap).toHaveBeenCalledWith(365)
    expect(wrapper.findAll('[role="gridcell"]')).toHaveLength(365)
    expect(wrapper.text()).toContain('一')
    expect(wrapper.text()).toContain('三')
    expect(wrapper.text()).toContain('五')

    await wrapper.get('button[aria-pressed="false"]').trigger('click')
    await flushPromises()

    expect(getReadingHeatmap).toHaveBeenCalledWith(90)
    expect(wrapper.findAll('[role="gridcell"]')).toHaveLength(90)
    expect(wrapper.text()).toContain('1 小时 1 分钟')
    expect(wrapper.text()).toContain('4 次')
  })
})
