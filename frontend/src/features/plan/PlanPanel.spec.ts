import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import { ApiError } from '@/shared/api/api-error'
import type { PlanItem, PlanProposal, ReadingPlan } from './planApi'
import PlanPanel from './PlanPanel.vue'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))

const item: PlanItem = {
  id: 17,
  bookId: 7,
  bookTitle: '窗边的时间',
  scheduledDate: '2026-12-07',
  startSpineIndex: 13,
  startChunkIndex: 4,
  endSpineIndex: 13,
  endChunkIndex: 9,
  plannedMinutes: 20,
  position: 1,
  status: 'PLANNED',
  startChapterTitle: '第五章',
  endChapterTitle: '第五章',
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

const proposal: PlanProposal = {
  id: 11,
  requestId: 'request-id',
  kind: 'INITIAL',
  status: 'PENDING',
  basePlanId: null,
  basePlanVersion: null,
  input: {
    startDate: '2026-12-07',
    days: 7,
    dailyMinutes: 20,
    selectedBookIds: [8],
  },
  draft: {
    startDate: '2026-12-07',
    endDate: '2026-12-13',
    dailyMinutes: 20,
    estimatedCharsPerMinute: 500,
    estimated: true,
    overCapacity: true,
    intensity: 'BALANCED',
    rankedBookIds: [7, 8],
    items: [{
      bookId: 7,
      bookTitle: '窗边的时间',
      scheduledDate: '2026-12-07',
      startSpineIndex: 2,
      startChunkIndex: 4,
      endSpineIndex: 2,
      endChunkIndex: 9,
      plannedMinutes: 20,
      position: 1,
    }],
    diff: null,
  },
  explanation: null,
  expiresAt: '2099-12-07T08:30:00Z',
  confirmedAt: null,
  createdAt: '2026-12-07T08:00:00Z',
}

const replanProposal: PlanProposal = {
  ...proposal,
  id: 12,
  requestId: 'replan-request',
  kind: 'REPLAN',
  basePlanId: 5,
  basePlanVersion: 1,
  input: {
    basePlanId: 5,
    basePlanVersion: 1,
    evaluationDate: '2026-12-08',
    rescheduleFromDate: '2026-12-09',
    trigger: 'MANUAL',
    preservedItemCount: 2,
    adherenceRatio: 0.55,
    missedPlanDays: 2,
    adjustments: [{
      bookId: 7,
      bookTitle: '窗边的时间',
      plannedMinutes: 60,
      actualMinutes: 25,
      adherenceRatio: 0.42,
      futureDailyMinuteCap: 14,
    }],
    dedupKey: 'dedup-key',
  },
  draft: {
    ...proposal.draft,
    diff: {
      basePlanId: 5,
      basePlanVersion: 1,
      preservedPastItemCount: 2,
      addedItemCount: 1,
      removedItemCount: 0,
      modifiedItemCount: 0,
      preservedPastItems: [],
      changes: [{
        action: 'ADDED',
        before: null,
        after: {
          bookId: 7,
          bookTitle: '窗边的时间',
          scheduledDate: '2026-12-09',
          startSpineIndex: 2,
          startChunkIndex: 10,
          endSpineIndex: 2,
          endChunkIndex: 14,
          plannedMinutes: 14,
          position: 1,
        },
      }],
    },
  },
  explanation: '近期执行率偏低，因此未来每日目标已下调。',
  expiresAt: '2099-12-08T08:30:00Z',
  createdAt: '2026-12-08T08:00:00Z',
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
    expect(wrapper.text()).toContain('第五章 · 片段 5-10')
    expect(wrapper.text()).not.toContain('第 13 章')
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

  it('creates and confirms an initial proposal without leaking user identity', async () => {
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.method === 'GET' && config.url === '/plans/active') return null
      if (config.url === '/plans/book-limit') return 10
      if (config.method === 'GET' && config.url === '/books') {
        return {
          records: [
            {
              id: 7,
              title: '窗边的时间',
              fileName: 'time.epub',
              fileSize: 1000,
              status: 'READING',
              createdAt: '2026-12-07T08:00:00Z',
            },
            {
              id: 8,
              title: '雨声的方法',
              fileName: 'rain.epub',
              fileSize: 1000,
              status: 'UNREAD',
              createdAt: '2026-12-07T08:00:00Z',
            },
          ],
          page: 1,
          size: 100,
          total: 2,
          pages: 1,
        }
      }
      if (config.method === 'POST' && config.url === '/plans/proposals') return proposal
      if (config.method === 'POST' && config.url === '/plans/proposals/11/confirm') return plan
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    })

    const wrapper = mountPanel()
    await flushPromises()
    await wrapper.findAll('button').find(button => button.text() === '生成计划')!.trigger('click')
    await flushPromises()
    await wrapper.get('input[type="checkbox"]').setValue(true)
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(apiRequest).toHaveBeenCalledWith(expect.objectContaining({
      method: 'POST',
      url: '/plans/proposals',
      data: expect.objectContaining({
        requestId: expect.any(String),
        days: 7,
        dailyMinutes: 20,
        selectedBookIds: [8],
      }),
    }))
    expect(wrapper.text()).toContain('初始计划提案')
    expect(wrapper.text()).toContain('当前周期未覆盖全部候选内容')

    await wrapper.findAll('button').find(button => button.text().includes('确认并启用'))!.trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('当前阅读计划')
    expect(wrapper.text()).toContain('阅读计划已启用')
  })

  it('reuses the same proposal request id after a network failure', async () => {
    const requestIds: string[] = []
    let attempts = 0
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.method === 'GET' && config.url === '/plans/active') return null
      if (config.url === '/plans/book-limit') return 10
      if (config.method === 'GET' && config.url === '/books') {
        return {
          records: [{
            id: 7,
            title: '窗边的时间',
            fileName: 'time.epub',
            fileSize: 1000,
            status: 'READING',
            createdAt: '2026-12-07T08:00:00Z',
          }],
          page: 1,
          size: 100,
          total: 1,
          pages: 1,
        }
      }
      if (config.method === 'POST' && config.url === '/plans/proposals') {
        attempts += 1
        requestIds.push(config.data.requestId)
        if (attempts === 1) throw new ApiError('offline', 0)
        return proposal
      }
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    })

    const wrapper = mountPanel()
    await flushPromises()
    await wrapper.findAll('button').find(button => button.text() === '生成计划')!.trigger('click')
    await flushPromises()
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(wrapper.text()).toContain('网络连接中断')
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(requestIds).toHaveLength(2)
    expect(requestIds[1]).toBe(requestIds[0])
    expect(wrapper.text()).toContain('初始计划提案')
  })

  it('rejects a pending proposal and returns to a new proposal', async () => {
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.method === 'GET' && config.url === '/plans/active') return null
      if (config.url === '/plans/book-limit') return 10
      if (config.method === 'GET' && config.url === '/books') {
        return {
          records: [{
            id: 7,
            title: '窗边的时间',
            fileName: 'time.epub',
            fileSize: 1000,
            status: 'READING',
            createdAt: '2026-12-07T08:00:00Z',
          }],
          page: 1,
          size: 100,
          total: 1,
          pages: 1,
        }
      }
      if (config.method === 'POST' && config.url === '/plans/proposals') return proposal
      if (config.method === 'POST' && config.url === '/plans/proposals/11/reject') {
        return { ...proposal, status: 'REJECTED' as const }
      }
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    })

    const wrapper = mountPanel()
    await flushPromises()
    await wrapper.findAll('button').find(button => button.text() === '生成计划')!.trigger('click')
    await flushPromises()
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    await wrapper.findAll('button').find(button => button.text().includes('拒绝提案'))!.trigger('click')
    await flushPromises()

    expect(apiRequest).toHaveBeenCalledWith({
      method: 'POST',
      url: '/plans/proposals/11/reject',
    })
    expect(wrapper.text()).toContain('已拒绝')
    await wrapper.findAll('button').find(button => button.text() === '返回计划')!.trigger('click')
    expect(wrapper.text()).toContain('创建阅读计划')
  })

  it('evaluates a replan, shows its diff and keeps the previous version read-only', async () => {
    const nextPlan: ReadingPlan = {
      ...plan,
      id: 6,
      version: 2,
      sourceProposalId: 12,
      items: [{ ...item, id: 18, startChunkIndex: 10, endChunkIndex: 14, plannedMinutes: 14 }],
    }
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.method === 'GET' && config.url === '/plans/active') return plan
      if (config.method === 'POST' && config.url === '/plans/replan-proposals') return replanProposal
      if (config.method === 'GET' && config.url === '/plans/5') return plan
      if (config.method === 'POST' && config.url === '/plans/proposals/12/confirm') return nextPlan
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    })

    const wrapper = mountPanel()
    await flushPromises()
    await wrapper.findAll('button').find(button => button.text().includes('立即评估'))!.trigger('click')
    await flushPromises()

    expect(apiRequest).toHaveBeenCalledWith({
      method: 'POST',
      url: '/plans/replan-proposals',
      data: { requestId: expect.any(String) },
      timeout: 75_000,
    })
    expect(wrapper.text()).toContain('计划调整提案')
    expect(wrapper.text()).toContain('计划差异')
    expect(wrapper.text()).toContain('近期执行率偏低')
    expect(wrapper.text()).toContain('原计划 v1 · 只读')

    await wrapper.findAll('button').find(button => button.text().includes('确认并启用'))!.trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('计划已升级至版本 2')
    expect(wrapper.text()).toContain('查看上一版本 v1 · 只读')
  })

  it('keeps the replan request id stable after a network interruption', async () => {
    const requestIds: string[] = []
    let attempts = 0
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.method === 'GET' && config.url === '/plans/active') return plan
      if (config.method === 'POST' && config.url === '/plans/replan-proposals') {
        attempts += 1
        requestIds.push(config.data.requestId)
        if (attempts === 1) throw new ApiError('offline', 0)
        return replanProposal
      }
      if (config.method === 'GET' && config.url === '/plans/5') return plan
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    })

    const wrapper = mountPanel()
    await flushPromises()
    const evaluate = () => wrapper.findAll('button').find(button => button.text().includes('立即评估'))!.trigger('click')
    await evaluate()
    await flushPromises()
    expect(wrapper.text()).toContain('网络连接中断')
    await evaluate()
    await flushPromises()

    expect(requestIds).toHaveLength(2)
    expect(requestIds[1]).toBe(requestIds[0])
    expect(wrapper.text()).toContain('计划调整提案')
  })

  it('surfaces a base-version conflict when a replan confirmation becomes stale', async () => {
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.method === 'GET' && config.url === '/plans/active') return plan
      if (config.method === 'POST' && config.url === '/plans/replan-proposals') return replanProposal
      if (config.method === 'GET' && config.url === '/plans/5') return plan
      if (config.method === 'POST' && config.url === '/plans/proposals/12/confirm') {
        throw new ApiError('Base plan version is no longer active', 409, 409)
      }
      if (config.method === 'GET' && config.url === '/plans/proposals/12') return replanProposal
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    })

    const wrapper = mountPanel()
    await flushPromises()
    await wrapper.findAll('button').find(button => button.text().includes('立即评估'))!.trigger('click')
    await flushPromises()
    await wrapper.findAll('button').find(button => button.text().includes('确认并启用'))!.trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('基础计划版本已变化，请重新评估')
    expect(wrapper.text()).toContain('当前阅读计划')
    expect(wrapper.text()).not.toContain('确认并启用')
  })

  it('loads the active plan when plan generation discovers a concurrent plan', async () => {
    let activeReads = 0
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.method === 'GET' && config.url === '/plans/active') {
        activeReads += 1
        return activeReads === 1 ? null : plan
      }
      if (config.url === '/plans/book-limit') return 10
      if (config.method === 'GET' && config.url === '/books') {
        return {
          records: [{
            id: 7,
            title: '窗边的时间',
            fileName: 'time.epub',
            fileSize: 1000,
            status: 'READING',
            createdAt: '2026-12-07T08:00:00Z',
          }],
          page: 1,
          size: 100,
          total: 1,
          pages: 1,
        }
      }
      if (config.method === 'POST' && config.url === '/plans/proposals') {
        throw new ApiError('An active plan already exists', 409, 409)
      }
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    })

    const wrapper = mountPanel()
    await flushPromises()
    await wrapper.findAll('button').find(button => button.text() === '生成计划')!.trigger('click')
    await flushPromises()
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(activeReads).toBe(2)
    expect(wrapper.text()).toContain('已加载当前阅读计划')
    expect(wrapper.text()).toContain('当前阅读计划')
  })
})
