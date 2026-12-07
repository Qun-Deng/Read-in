import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import type { PlanItem, ReadingPlan } from './planApi'
import PlanPanel from './PlanPanel.vue'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))

const item: PlanItem = {
  id: 17,
  bookId: 7,
  bookTitle: '窗边的时间',
  scheduledDate: '2026-12-07',
  startSpineIndex: 2,
  startChunkIndex: 4,
  endSpineIndex: 2,
  endChunkIndex: 9,
  plannedMinutes: 20,
  position: 1,
  status: 'PLANNED',
}

const plan: ReadingPlan = {
  id: 5,
  version: 1,
  status: 'ACTIVE',
  startDate: '2026-12-07',
  endDate: '2026-12-13',
  dailyMinutes: 20,
  sourceProposalId: 11,
  createdAt: '2026-12-07T08:00:00Z',
  updatedAt: '2026-12-07T08:00:00Z',
  items: [item],
}

function mountPanel() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  return mount(PlanPanel, {
    global: {
      plugins: [[VueQueryPlugin, { queryClient }]],
      stubs: {
        RouterLink: {
          props: ['to'],
          template: '<a :data-to="JSON.stringify(to)"><slot /></a>',
        },
      },
    },
  })
}

describe('PlanPanel active plan', () => {
  beforeEach(() => vi.resetAllMocks())

  it('renders the active schedule with chapter range and reader location', async () => {
    vi.mocked(apiRequest).mockResolvedValue(plan)

    const wrapper = mountPanel()
    await flushPromises()

    expect(wrapper.text()).toContain('当前阅读计划')
    expect(wrapper.text()).toContain('窗边的时间')
    expect(wrapper.text()).toContain('第 2 章 · 片段 5-10')
    expect(wrapper.findAll('a').some(link => link.attributes('data-to')?.includes('"bookId":7'))).toBe(true)
  })

  it('updates a plan item through the active-plan endpoint', async () => {
    const updated = { ...item, status: 'COMPLETED' as const }
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.method === 'GET' && config.url === '/plans/active') return plan
      if (config.method === 'PATCH' && config.url === '/plan-items/17') return updated
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    })

    const wrapper = mountPanel()
    await flushPromises()
    await wrapper.get('select').setValue('COMPLETED')
    await flushPromises()

    expect(apiRequest).toHaveBeenCalledWith({
      method: 'PATCH',
      url: '/plan-items/17',
      data: { status: 'COMPLETED' },
    })
    expect(wrapper.text()).toContain('计划项状态已更新')
    expect((wrapper.get('select').element as HTMLSelectElement).value).toBe('COMPLETED')
  })
})
