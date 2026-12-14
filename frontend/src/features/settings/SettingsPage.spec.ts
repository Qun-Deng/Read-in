import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import SettingsPage from './SettingsPage.vue'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))
const logout = vi.fn()
vi.mock('@/features/auth/useAuthSession', () => ({
  useAuthSession: () => ({ session: { user: { userId: 7, username: 'reader', nickname: '夜读者' } }, logout }),
}))

async function mountPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/settings', name: 'settings', component: { template: '<div />' } }],
  })
  await router.push('/settings')
  await router.isReady()
  return mount(SettingsPage, {
    global: {
      plugins: [[VueQueryPlugin, { queryClient }], router],
      stubs: {
        AppSidebar: true,
        RouterLink: { props: ['to'], template: '<a><slot /></a>' },
      },
    },
  })
}

describe('SettingsPage', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    localStorage.clear()
  })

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

  it('shows the account and signs out from settings', async () => {
    vi.mocked(apiRequest).mockResolvedValue({ version: 0, explicitPreferences: [], inferredFacets: [], updatedAt: null })
    const wrapper = await mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('夜读者')
    expect(wrapper.text()).toContain('@reader')
    await wrapper.findAll('button').find((b) => b.text().includes('退出登录'))!.trigger('click')
    expect(logout).toHaveBeenCalledOnce()
  })

  it('edits reader defaults in the same storage the reader uses', async () => {
    localStorage.setItem('readin.reader.preferences', JSON.stringify({ lineHeight: 2, pageWidth: 760 }))
    vi.mocked(apiRequest).mockResolvedValue({ version: 0, explicitPreferences: [], inferredFacets: [], updatedAt: null })
    const wrapper = await mountPage()
    await flushPromises()

    await wrapper.get('[aria-label="放大默认字号"]').trigger('click')
    await wrapper.findAll('[role="radio"]').find((b) => b.text().includes('暗夜墨'))!.trigger('click')

    expect(JSON.parse(localStorage.getItem('readin.reader.preferences')!)).toEqual({
      theme: 'night', fontPx: 19, lineHeight: 2, pageWidth: 760,
    })
    expect(wrapper.get('[role="radio"][aria-checked="true"]').text()).toContain('暗夜墨')
  })

  it('turns reflection prompts off for the reader', async () => {
    vi.mocked(apiRequest).mockResolvedValue({ version: 0, explicitPreferences: [], inferredFacets: [], updatedAt: null })
    const wrapper = await mountPage()
    await flushPromises()

    const toggle = wrapper.get('input[role="switch"]')
    expect((toggle.element as HTMLInputElement).checked).toBe(true)
    await toggle.setValue(false)
    expect(localStorage.getItem('readin.reflection.prompts')).toBe('"off"')
  })
})
