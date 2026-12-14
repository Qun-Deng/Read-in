import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import { ApiError } from '@/shared/api/api-error'
import PlanPanel from './PlanPanel.vue'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))

/**
 * Reader-experience audit for plan generation.
 *
 * The live backend currently answers POST /api/plans/proposals with
 * 409 "Plan draft contains an invalid item" for a normal READING book at 50%.
 * These tests encode what the plan page should tell the reader in that state.
 */

const readingBook = {
  id: 7,
  title: '局外人',
  author: '阿尔贝·加缪',
  fileName: 'alibi.epub',
  fileSize: 492437,
  status: 'READING' as const,
  createdAt: '2026-12-12T08:00:00Z',
}

function mountPanel() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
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

async function openForm(wrapper: ReturnType<typeof mountPanel>): Promise<void> {
  await flushPromises()
  await wrapper.findAll('button').find(button => button.text() === '生成计划')!.trigger('click')
  await flushPromises()
}

function mockPlanEndpoints(postImpl: () => Promise<unknown>): void {
  vi.mocked(apiRequest).mockImplementation(async (config) => {
    if (config.url === '/plans/book-limit') return 10
    if (config.method === 'GET' && config.url === '/plans/active') return null
    if (config.method === 'GET' && config.url === '/books') {
      return { records: [readingBook], page: 1, size: 100, total: 1, pages: 1 }
    }
    if (config.method === 'POST' && config.url === '/plans/proposals') return postImpl()
    throw new Error(`Unexpected request: ${config.method} ${config.url}`)
  })
}

describe('PlanPanel reader audit', () => {
  beforeEach(() => vi.resetAllMocks())

  it('includes later pages and counts auto-included books but ignores unselected pending ones', async () => {
    vi.mocked(apiRequest).mockImplementation(async config => {
      if (config.url === '/plans/active') return null
      if (config.url === '/plans/book-limit') return 2
      if (config.url === '/books') return {
        pages: 2, records: config.params.page === 1
          ? [readingBook, { id: 8, title: '解析中', status: 'UNREAD', parseStatus: 'PENDING' }]
          : [{ id: 9, title: '候选甲', status: 'UNREAD' }, { id: 10, title: '候选乙', status: 'UNREAD' }],
      }
      throw new Error('Unexpected request')
    })
    const wrapper = mountPanel()
    await openForm(wrapper)
    const choices = wrapper.findAll('input[type="checkbox"]')
    expect(choices).toHaveLength(3)
    expect(choices[0]!.attributes('disabled')).toBeDefined()
    await choices[1]!.setValue(true)
    expect(choices[2]!.attributes('disabled')).toBeDefined()
    expect(wrapper.get('button[type="submit"]').attributes('disabled')).toBeUndefined()
  })

  it('blocks generation while an auto-included reading book is still unparsed', async () => {
    (readingBook as { parseStatus?: string }).parseStatus = 'FAILED'
    try {
      mockPlanEndpoints(async () => ({ id: 1 }))
      const wrapper = mountPanel()
      await openForm(wrapper)

      const submit = wrapper.findAll('button').find(button => button.text() === '生成计划提案')!
      expect(submit.attributes('disabled')).toBeDefined()
      expect(wrapper.text()).toContain('尚未解析完成')
      expect(apiRequest).not.toHaveBeenCalledWith(expect.objectContaining({
        method: 'POST',
        url: '/plans/proposals',
      }))
    } finally {
      delete (readingBook as { parseStatus?: string }).parseStatus
    }
  })

  it(
    'explains the current backend failure in Chinese instead of showing a raw server message',
    async () => {
      mockPlanEndpoints(async () => {
        throw new ApiError('Plan draft contains an invalid item', 409, 409)
      })

      const wrapper = mountPanel()
      await openForm(wrapper)
      await wrapper.get('form').trigger('submit')
      await flushPromises()

      const text = wrapper.text()
      expect(text).not.toContain('Plan draft contains an invalid item')
      expect(text).toMatch(/计划生成失败|稍后重试|没有生成/)
    },
  )

  it(
    'tells the reader that candidates must be parsed before a plan can be generated',
    async () => {
      mockPlanEndpoints(async () => {
        throw new ApiError('No eligible READING or selected UNREAD books with parsed chapters', 409, 409)
      })

      const wrapper = mountPanel()
      await openForm(wrapper)

      expect(wrapper.text()).toContain('解析')
    },
  )

  it(
    'names the selected book when the backend rejects it as unavailable for planning',
    async () => {
      mockPlanEndpoints(async () => {
        throw new ApiError('Selected books are unavailable for planning', 409, 409)
      })

      const wrapper = mountPanel()
      await openForm(wrapper)
      await wrapper.get('form').trigger('submit')
      await flushPromises()

      // The candidate list always shows the title; the error itself must say which book failed.
      expect(wrapper.get('[role="alert"]').text()).toContain('局外人')
    },
  )

  it('creates a proposal when the backend accepts the constraints', async () => {
    const proposal = {
      id: 11,
      requestId: 'request-id',
      kind: 'INITIAL' as const,
      status: 'PENDING' as const,
      basePlanId: null,
      basePlanVersion: null,
      input: { startDate: '2026-12-12', days: 7, dailyMinutes: 20, selectedBookIds: [7] },
      draft: {
        startDate: '2026-12-12',
        endDate: '2026-12-18',
        dailyMinutes: 20,
        estimatedCharsPerMinute: 500,
        estimated: true,
        overCapacity: false,
        intensity: 'BALANCED' as const,
        rankedBookIds: [7],
        items: [{
          bookId: 7,
          bookTitle: '局外人',
          scheduledDate: '2026-12-12',
          startSpineIndex: 7,
          startChunkIndex: 32,
          endSpineIndex: 7,
          endChunkIndex: 50,
          plannedMinutes: 20,
          position: 1,
        }],
        diff: null,
      },
      explanation: 'Generated 1 reading interval.',
      expiresAt: '2099-12-12T08:30:00Z',
      confirmedAt: null,
      createdAt: '2026-12-12T08:00:00Z',
    }
    mockPlanEndpoints(async () => proposal)

    const wrapper = mountPanel()
    await openForm(wrapper)
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(apiRequest).toHaveBeenCalledWith(expect.objectContaining({
      method: 'POST',
      url: '/plans/proposals',
      data: expect.objectContaining({ selectedBookIds: [] }),
    }))
    expect(wrapper.text()).toContain('初始计划提案')
  })
})
