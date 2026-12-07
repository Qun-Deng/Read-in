import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { listBooks } from '@/features/book/book-api'
import { createReflection, deleteReflection, listReflections, updateReflection, type Reflection } from './reflectionApi'
import ReflectionsPage from './ReflectionsPage.vue'

vi.mock('@/features/book/book-api', () => ({ listBooks: vi.fn() }))
vi.mock('./reflectionApi', async (importOriginal) => ({
  ...(await importOriginal<typeof import('./reflectionApi')>()),
  listReflections: vi.fn(),
  createReflection: vi.fn(),
  updateReflection: vi.fn(),
  deleteReflection: vi.fn(),
}))

const reflection = (id: number, bookId: number, bookTitle: string, spineIndex: number | null, content: string): Reflection => ({
  id, bookId, bookTitle, spineIndex, chapterTitle: spineIndex ? `第${spineIndex}章` : null, content,
  createdAt: '2026-12-06T08:00:00Z', updatedAt: '2026-12-06T08:00:00Z',
})

async function mountPage() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/reflections', component: { template: '<div />' } },
      { path: '/books/:bookId', name: 'book', component: { template: '<div />' } },
    ],
  })
  await router.push('/reflections')
  return mount(ReflectionsPage, {
    attachTo: document.body,
    global: {
      plugins: [[VueQueryPlugin, { queryClient: new QueryClient({ defaultOptions: { queries: { retry: false } } }) }], router],
      stubs: { AppSidebar: true, MobileNav: true, Teleport: true },
    },
  })
}

const buttonByText = (wrapper: Awaited<ReturnType<typeof mountPage>>, text: string) =>
  wrapper.findAll('button').find((b) => b.text().trim() === text)!

describe('ReflectionsPage', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(listBooks).mockResolvedValue({
      records: [{ id: 4, title: '夜的图书馆', author: null, fileName: 'n.epub', fileSize: 1, status: 'READING', createdAt: '' }],
      page: 1, size: 100, total: 1, pages: 1,
    })
    vi.mocked(listReflections).mockResolvedValue({
      records: [
        reflection(3, 4, '夜的图书馆', 2, '第二章让我想起旧书店。'),
        reflection(2, 5, '三体', null, '读完三体，宇宙很冷。'),
        reflection(1, 4, '夜的图书馆', null, '全书读后。'),
      ],
      page: 1, size: 20, total: 3, pages: 1,
    })
  })

  it('lists reflections newest first with their book and scope, and groups by book on demand', async () => {
    const wrapper = await mountPage()
    await flushPromises()

    const cards = wrapper.findAll('article')
    expect(cards).toHaveLength(3)
    expect(cards[0]!.text()).toContain('《夜的图书馆》')
    expect(cards[0]!.text()).toContain('第2章')
    expect(cards[1]!.text()).toContain('全书')
    expect(listReflections).toHaveBeenCalledWith({ bookId: undefined, page: 1, size: 20 })

    await buttonByText(wrapper, '按书').trigger('click')
    expect(wrapper.findAll('section[aria-label]').map((s) => s.attributes('aria-label'))).toContain('三体')
    expect(wrapper.findAll('h3').map((h) => h.text().replace(/\s+/g, ''))).toEqual(['《夜的图书馆》2', '《三体》1'])
    wrapper.unmount()
  })

  it('writes a whole-book reflection for the selected book', async () => {
    vi.mocked(createReflection).mockResolvedValue(reflection(9, 4, '夜的图书馆', null, '新的札记'))
    const wrapper = await mountPage()
    await flushPromises()

    await buttonByText(wrapper, '写全书札记').trigger('click')
    await wrapper.get('textarea').setValue('新的札记')
    await buttonByText(wrapper, '保存').trigger('click')
    await flushPromises()

    expect(createReflection).toHaveBeenCalledWith(4, { spineIndex: null, chapterTitle: null, content: '新的札记' })
    expect(wrapper.find('textarea').exists()).toBe(false)
    expect(listReflections).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('edits and deletes a reflection', async () => {
    vi.mocked(updateReflection).mockResolvedValue(reflection(3, 4, '夜的图书馆', 2, '改写'))
    vi.mocked(deleteReflection).mockResolvedValue(undefined)
    const wrapper = await mountPage()
    await flushPromises()

    await wrapper.get('[aria-label="修改札记 3"]').trigger('click')
    expect((wrapper.get('textarea').element as HTMLTextAreaElement).value).toBe('第二章让我想起旧书店。')
    await wrapper.get('textarea').setValue('改写')
    await buttonByText(wrapper, '保存').trigger('click')
    await flushPromises()
    expect(updateReflection).toHaveBeenCalledWith(3, '改写')

    await wrapper.get('[aria-label="删除札记 2"]').trigger('click')
    await buttonByText(wrapper, '删除').trigger('click')
    await flushPromises()
    expect(deleteReflection).toHaveBeenCalledWith(2)
    wrapper.unmount()
  })

  it('does not save a blank reflection', async () => {
    const wrapper = await mountPage()
    await flushPromises()
    await buttonByText(wrapper, '写全书札记').trigger('click')
    await wrapper.get('textarea').setValue('   ')
    expect(buttonByText(wrapper, '保存').attributes('disabled')).toBeDefined()
    wrapper.unmount()
  })
})
