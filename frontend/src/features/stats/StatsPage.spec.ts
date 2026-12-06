import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { buildHeatmap, formatReadingDuration } from './heatmap'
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
    const cells = buildHeatmap([
      { date: '2026-12-05', totalSeconds: 900 },
      { date: '2026-12-06', totalSeconds: 3_600 },
    ], 90, new Date(2026, 11, 6))

    expect(cells).toHaveLength(90)
    expect(cells.filter((cell) => cell.totalSeconds === 0)).toHaveLength(88)
    expect(cells.find((cell) => cell.date === '2026-12-05')?.level).toBe(2)
    expect(cells.find((cell) => cell.date === '2026-12-06')?.level).toBe(4)
  })

  it('switches the rendered heatmap to a 90-day grid', async () => {
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.get('button[aria-pressed="false"]').trigger('click')
    await flushPromises()

    expect(getReadingHeatmap).toHaveBeenCalledWith(90)
    expect(wrapper.findAll('[role="gridcell"]')).toHaveLength(90)
    expect(wrapper.text()).toContain('1 小时 1 分钟')
    expect(wrapper.text()).toContain('4 次')
  })
})
