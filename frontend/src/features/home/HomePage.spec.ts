import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { getActivePlan } from '@/features/plan/planApi'
import { getHome, type HomeSummary } from './homeApi'
import HomePage from './HomePage.vue'

vi.mock('./homeApi', async (importOriginal) => ({ ...(await importOriginal<typeof import('./homeApi')>()), getHome: vi.fn() }))
vi.mock('@/features/plan/planApi', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/features/plan/planApi')>()),
  getActivePlan: vi.fn(),
}))

const summary = (overrides: Partial<HomeSummary> = {}): HomeSummary => ({
  continueReading: [],
  rhythm: { todaySeconds: 0, weekSeconds: 0, activeDaysThisWeek: 0, streakDays: 0 },
  counts: { books: 2, notes: 0, reflections: 0, concepts: 0, links: 0 },
  recentNotes: [],
  latestReflection: null,
  topConcepts: [],
  linksThisWeek: 0,
  ...overrides,
})

async function mountPage() {
  const stub = { template: '<div />' }
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', component: stub },
      { path: '/books', component: stub },
      { path: '/reflections', component: stub },
      { path: '/graph', component: stub },
      { path: '/progress', name: 'progress', component: stub },
      { path: '/books/:bookId', name: 'book', component: stub },
      { path: '/read/:bookId', name: 'reader', component: stub },
    ],
  })
  await router.push('/')
  const wrapper = mount(HomePage, {
    global: {
      plugins: [[VueQueryPlugin, { queryClient: new QueryClient({ defaultOptions: { queries: { retry: false } } }) }], router],
      stubs: { AppSidebar: true, MobileNav: true },
    },
  })
  await flushPromises()
  return wrapper
}

describe('HomePage', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(getActivePlan).mockResolvedValue(null)
  })

  it('invites a plan and new books when everything is read', async () => {
    vi.mocked(getHome).mockResolvedValue(summary())
    const wrapper = await mountPage()
    expect(wrapper.text()).toContain('书架上的书都读完了')
    expect(wrapper.text()).toContain('定一个阅读计划')
    expect(wrapper.text()).toContain('读到心动的句子时')
    expect(wrapper.text()).toContain('本周还没有新的呼应')
    expect(wrapper.find('[data-testid="home-welcome"]').exists()).toBe(false)
  })

  it('welcomes a reader with no books', async () => {
    vi.mocked(getHome).mockResolvedValue(summary({ counts: { books: 0, notes: 0, reflections: 0, concepts: 0, links: 0 } }))
    const wrapper = await mountPage()
    expect(wrapper.get('[data-testid="home-welcome"]').text()).toContain('书桌还空着')
  })

  it('offers a retry when the desk fails to load', async () => {
    vi.mocked(getHome).mockRejectedValueOnce(new Error('down')).mockResolvedValue(summary())
    const wrapper = await mountPage()
    expect(wrapper.text()).toContain('仪表盘暂时打不开')
    await wrapper.findAll('button').find((b) => b.text() === '重新加载')!.trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('继续阅读')
  })
})
