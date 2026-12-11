import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import ProgressPage from './ProgressPage.vue'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))

async function mountPage(path = '/progress') {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/progress', name: 'progress', component: { template: '<div />' } }],
  })
  await router.push(path)
  await router.isReady()
  return mount(ProgressPage, {
    global: {
      plugins: [[VueQueryPlugin, { queryClient }], router],
      stubs: {
        AppSidebar: true, MobileNav: true,
        RouterLink: { props: ['to'], template: '<a><slot /></a>' },
        StatsPanel: { template: '<p>stats-panel</p>' },
      },
    },
  })
}

describe('ProgressPage', () => {
  beforeEach(() => vi.resetAllMocks())

  it('shows the plan empty state without loading the reader profile', async () => {
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.url === '/plans/active') return null
      throw new Error(`Unexpected request: ${config.method} ${config.url}`)
    })

    const wrapper = await mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('还没有进行中的阅读计划')
    expect(apiRequest).toHaveBeenCalledWith(expect.objectContaining({ url: '/plans/active' }))
    expect(apiRequest).not.toHaveBeenCalledWith(expect.objectContaining({ url: '/profile' }))
  })

  it('opens statistics from the tab query', async () => {
    vi.mocked(apiRequest).mockResolvedValue(null)
    const wrapper = await mountPage('/progress?tab=stats')
    await flushPromises()

    expect(wrapper.text()).toContain('stats-panel')
    expect(wrapper.get('[role="tab"][aria-selected="true"]').text()).toContain('统计与回顾')
    expect(apiRequest).not.toHaveBeenCalledWith(expect.objectContaining({ url: '/plans/active' }))
  })

  it('switches cleanly between 阅读计划 and 统计与回顾 inside KeepAlive', async () => {
    vi.mocked(apiRequest).mockImplementation(async (config) => {
      if (config.url === '/plans/active') return null
      return null
    })

    const wrapper = await mountPage('/progress')
    await flushPromises()
    expect(wrapper.text()).toContain('还没有进行中的阅读计划')
    expect(wrapper.text()).not.toContain('stats-panel')

    await wrapper.findAll('[role="tab"]').find((tab) => tab.text().includes('统计与回顾'))!.trigger('click')
    await flushPromises()
    expect(wrapper.vm.$route.fullPath).toBe('/progress?tab=stats')
    expect(wrapper.text()).toContain('stats-panel')
    expect(wrapper.text()).not.toContain('还没有进行中的阅读计划')

    await wrapper.findAll('[role="tab"]').find((tab) => tab.text().includes('阅读计划'))!.trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('还没有进行中的阅读计划')
    expect(wrapper.text()).not.toContain('stats-panel')
  })

  it('requests the library graph only after opening its tab', async () => {
    vi.mocked(apiRequest).mockImplementation(async (config) =>
      config.url === '/graph' ? { nodes: [], edges: [], pendingSources: 0, truncated: false } : null)
    const wrapper = await mountPage()
    await flushPromises()
    expect(apiRequest).not.toHaveBeenCalledWith(expect.objectContaining({ url: '/graph' }))
    await wrapper.findAll('[role="tab"]').find((tab) => tab.text() === '互文图谱')!.trigger('click')
    await flushPromises()
    expect(wrapper.vm.$route.fullPath).toBe('/progress?tab=graph')
    expect(wrapper.get('[role="tab"][aria-selected="true"]').text()).toBe('互文图谱')
    expect(apiRequest).toHaveBeenCalledWith({ method: 'GET', url: '/graph', params: { bookId: undefined, concepts: 40 } })
    expect(wrapper.find('[data-testid="graph-empty"]').exists()).toBe(true)
  })
})
