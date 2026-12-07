import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import AgentProfilePage from './AgentProfilePage.vue'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))

async function mountPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/profile', name: 'profile', component: { template: '<div />' } }],
  })
  await router.push('/profile')
  await router.isReady()
  return mount(AgentProfilePage, {
    global: {
      plugins: [[VueQueryPlugin, { queryClient }], router],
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

    const wrapper = await mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('社会议题')
    expect(wrapper.text()).toContain('你最近更常在晚间集中阅读。')
    expect(wrapper.text()).toContain('置信度 82%')
    expect(wrapper.text()).toContain('12 月 6 日晚间阅读')
  })

  it('loads the plan tab from the route query', async () => {
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.url === '/profile') {
        return {
          version: 0,
          explicitPreferences: [],
          inferredFacets: [],
          updatedAt: null,
        }
      }
      if (config.url === '/plans/active') return null
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    })

    const wrapper = await mountPage()
    await flushPromises()
    await wrapper.findAll('[role="tab"]').find(tab => tab.text().includes('阅读计划'))!.trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('还没有进行中的阅读计划')
    expect(apiRequest).toHaveBeenCalledWith(expect.objectContaining({ url: '/plans/active' }))
  })
})
