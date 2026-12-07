import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import AgentProfilePage from './AgentProfilePage.vue'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))

function mountPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  return mount(AgentProfilePage, {
    global: {
      plugins: [[VueQueryPlugin, { queryClient }]],
      stubs: {
        AppSidebar: true,
        RouterLink: { props: ['to'], template: '<a><slot /></a>' },
      },
    },
  })
}

describe('AgentProfilePage', () => {
  beforeEach(() => vi.resetAllMocks())

  it('renders explicit and inferred profile facets', async () => {
    vi.mocked(apiRequest).mockResolvedValue({
      version: 2,
      updatedAt: '2026-12-07T08:00:00Z',
      explicitPreferences: [{
        id: 1,
        type: 'TOPIC',
        value: '社会议题',
        stance: 'LIKE',
        origin: 'EXPLICIT',
        confidence: null,
        statement: null,
        status: 'ACTIVE',
        evidence: [],
        lastObservedAt: null,
        createdAt: '2026-12-01T08:00:00Z',
        updatedAt: '2026-12-01T08:00:00Z',
      }],
      inferredFacets: [{
        id: 2,
        type: 'READING_WINDOW',
        value: '21:00-23:00',
        stance: 'NEUTRAL',
        origin: 'INFERRED',
        confidence: 0.82,
        statement: '你最近更常在晚间集中阅读。',
        status: 'ACTIVE',
        evidence: [{
          type: 'READING_SESSION',
          sourceId: 9,
          bookId: 4,
          label: '12 月 6 日晚间阅读',
        }],
        lastObservedAt: '2026-12-06T13:15:00Z',
        createdAt: '2026-12-06T13:15:00Z',
        updatedAt: '2026-12-06T13:15:00Z',
      }],
    })

    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('社会议题')
    expect(wrapper.text()).toContain('你最近更常在晚间集中阅读。')
    expect(wrapper.text()).toContain('置信度 82%')
    expect(wrapper.text()).toContain('12 月 6 日晚间阅读')
  })
})
