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
      { path: '/progress', name: 'progress', component: stub },
      { path: '/books/:bookId', name: 'book', component: stub },
      { path: '/read/:bookId', name: 'reader', component: stub },
    ],
  })
  await router.push('/')
  const wrapper = mount(HomePage, {
    global: {
      plugins: [[VueQueryPlugin, { queryClient: new QueryClient({ defaultOptions: { queries: { retry: false } } }) }], router],
      stubs: { AppSidebar: true },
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
    expect(wrapper.text()).toContain('还没有划线')
    expect(wrapper.text()).toContain('近 7 天没有新增关联')
    expect(wrapper.find('[data-testid="home-welcome"]').exists()).toBe(false)
  })

  it('welcomes a reader with no books', async () => {
    vi.mocked(getHome).mockResolvedValue(summary({ counts: { books: 0, notes: 0, reflections: 0, concepts: 0, links: 0 } }))
    const wrapper = await mountPage()
    expect(wrapper.get('[data-testid="home-welcome"]').text()).toContain('夜的图书馆')
    expect(wrapper.text()).toContain('打开示例书')
    expect(wrapper.text()).toContain('上传 EPUB')
    expect(wrapper.find('[data-testid="home-rhythm"]').exists()).toBe(false)
  })

  it('offers a retry when the desk fails to load', async () => {
    vi.mocked(getHome).mockRejectedValueOnce(new Error('down')).mockResolvedValue(summary())
    const wrapper = await mountPage()
    expect(wrapper.text()).toContain('阅读首页暂时打不开')
    await wrapper.findAll('button').find((b) => b.text() === '重新加载')!.trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('书架上的书都读完了')
  })

  it.each([
    ['READY', 48, true], ['READY', 47, false], ['INDEXING', 50, false], ['FAILED', 51, false],
  ] as const)('gates recap on parse state %s and %i hours of inactivity', async (parseStatus, hours, visible) => {
    vi.mocked(getHome).mockResolvedValue(summary({
      continueReading: [{ bookId: 7, title: '夜航', author: null, status: 'READING',
        lastReadAt: new Date(Date.now() - hours * 3600000).toISOString(), progressPercent: 32,
        spineIndex: 3, chapterTitle: '第三章', parseStatus }],
    }))
    const wrapper = await mountPage()
    expect(wrapper.text()).toContain('第三章')
    expect(wrapper.text().includes('回顾前文')).toBe(visible)
    expect(wrapper.get('[data-testid="home-continue-link"]').attributes('href')).toBe('/read/7')
    wrapper.unmount()
  })
})
