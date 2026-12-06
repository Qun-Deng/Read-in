import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { listBooks } from './book-api'
import BookshelfPage from './BookshelfPage.vue'

vi.mock('./book-api', () => ({ listBooks: vi.fn() }))
vi.mock('@/features/auth/useAuthSession', () => ({
  useAuthSession: () => ({
    session: { user: { userId: 1, username: 'reader', nickname: 'Reader' } },
    logout: vi.fn(),
  }),
}))

const pageResult = {
  records: [
    {
      id: 1,
      title: '夜航西飞',
      author: '柏瑞尔·马卡姆',
      fileName: '夜航西飞.epub',
      fileSize: 2_400_000,
      status: 'READING' as const,
      createdAt: '2026-12-06T08:00:00Z',
    },
  ],
  page: 1,
  size: 10,
  total: 12,
  pages: 2,
}

function mountPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  return mount(BookshelfPage, {
    global: {
      plugins: [[VueQueryPlugin, { queryClient }]],
      stubs: {
        RouterLink: {
          props: ['to'],
          template: '<a><slot /></a>',
        },
      },
    },
  })
}

describe('BookshelfPage', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(listBooks).mockResolvedValue(pageResult)
  })

  it('renders the signed-in shelf and formats the book metadata', async () => {
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.get('h1').text()).toBe('我的书架')
    expect(wrapper.get('h2').text()).toBe('夜航西飞')
    expect(wrapper.text()).toContain('柏瑞尔·马卡姆')
    expect(wrapper.text()).toContain('2.3 MB')
    expect(wrapper.text()).toContain('在读')
    expect(wrapper.text()).toContain('共 12 本')
    expect(wrapper.text()).toContain('全部笔记')
    expect(wrapper.text()).toContain('阅读统计')
    expect(wrapper.text()).toContain('画像与计划')
    expect(wrapper.find('[data-testid="book-link"]').exists()).toBe(true)
  })

  it('resets the page when the status filter changes', async () => {
    const wrapper = mountPage()
    await flushPromises()
    vi.mocked(listBooks).mockClear()

    await wrapper.get('button[aria-label="下一页"]').trigger('click')
    await flushPromises()
    expect(vi.mocked(listBooks).mock.calls.at(-1)?.[0]).toMatchObject({ page: 2 })

    await wrapper.get('button[aria-pressed="true"]').trigger('click')
    await wrapper.findAll('[aria-label="阅读状态筛选"] button')[2].trigger('click')
    await flushPromises()
    expect(vi.mocked(listBooks).mock.calls.at(-1)?.[0]).toMatchObject({ page: 1, status: 'READING' })
  })

  it('debounces search and clears it with one control', async () => {
    vi.useFakeTimers()
    const wrapper = mountPage()
    await flushPromises()
    vi.mocked(listBooks).mockClear()

    await wrapper.get('input[type="search"]').setValue('三体')
    await vi.advanceTimersByTimeAsync(299)
    expect(listBooks).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(1)
    await flushPromises()
    expect(vi.mocked(listBooks).mock.calls.at(-1)?.[0]).toMatchObject({ page: 1, keyword: '三体' })

    await wrapper.get('button[aria-label="清除搜索"]').trigger('click')
    await vi.advanceTimersByTimeAsync(300)
    await flushPromises()
    expect((wrapper.get('input[type="search"]').element as HTMLInputElement).value).toBe('')
    vi.useRealTimers()
  })
})
