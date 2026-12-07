import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import PlanPage from './PlanPage.vue'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))

async function mountPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/plan', name: 'plan', component: { template: '<div />' } }],
  })
  await router.push('/plan')
  await router.isReady()
  return mount(PlanPage, {
    global: {
      plugins: [[VueQueryPlugin, { queryClient }], router],
      stubs: {
        AppSidebar: true, MobileNav: true,
        RouterLink: { props: ['to'], template: '<a><slot /></a>' },
      },
    },
  })
}

describe('PlanPage', () => {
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
})
