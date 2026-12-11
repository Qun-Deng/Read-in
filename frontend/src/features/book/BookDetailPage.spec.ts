import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { ApiError } from '@/shared/api/api-error'
import { deleteNote, exportBookNotes, listNotes } from '@/features/note/noteApi'
import { getProgress } from '@/features/reader/readerApi'
import { getBook } from './book-api'
import BookDetailPage from './BookDetailPage.vue'
import { createReflection, deleteReflection, listReflections, updateReflection } from '@/features/reflection/reflectionApi'

vi.mock('./book-api', () => ({ getBook: vi.fn() }))
vi.mock('@/features/reader/readerApi', () => ({ getProgress: vi.fn() }))
vi.mock('@/features/note/noteApi', () => ({ listNotes: vi.fn(), deleteNote: vi.fn(), exportBookNotes: vi.fn() }))
vi.mock('@/features/reflection/reflectionApi', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/features/reflection/reflectionApi')>()),
  listReflections: vi.fn(),
  createReflection: vi.fn(),
  updateReflection: vi.fn(),
  deleteReflection: vi.fn(),
}))

const book = { id: 4, title: '夜的图书馆', author: 'Read/In Demo', fileName: 'night.epub', fileSize: 1, status: 'READING' as const, createdAt: '2026-12-06T08:00:00Z' }
const note = (id: number, cfiRange: string, chapterTitle: string) => ({
  id, bookId: 4, cfiRange, chapterTitle, quoteText: `摘录 ${id}`, noteContent: id === 1 ? '批注一' : null,
  color: 'YELLOW' as const, createdAt: '2026-12-06T08:00:00Z', updatedAt: '2026-12-06T08:00:00Z',
})

async function mountPage(path = '/books/4') {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', component: { template: '<div />' } },
      { path: '/books/:bookId', name: 'book', component: { template: '<div />' } },
      { path: '/read/:bookId', name: 'reader', component: { template: '<div />' } },
      { path: '/progress', name: 'progress', component: { template: '<div />' } },
    ],
  })
  await router.push(path)
  return mount(BookDetailPage, {
    global: {
      plugins: [[VueQueryPlugin, { queryClient: new QueryClient({ defaultOptions: { queries: { retry: false } } }) }], router],
      stubs: { AppSidebar: true, MobileNav: true, Teleport: true },
    },
  })
}

describe('BookDetailPage', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(getBook).mockResolvedValue(book)
    vi.mocked(getProgress).mockResolvedValue({ cfi: 'x', progressPercent: 42.4, clientUpdatedAt: '2026-12-06T08:00:00Z' })
    vi.mocked(listNotes).mockResolvedValue({
      records: [
        note(3, 'epubcfi(/6/8!/4/2,/1:0,/1:5)', '第二章'),
        note(1, 'epubcfi(/6/4!/4/2,/1:0,/1:5)', '第一章'),
        note(2, 'epubcfi(/6/4!/4/8,/1:0,/1:5)', '第一章'),
      ],
      page: 1, size: 100, total: 3, pages: 1,
    })
  })

  it('shows the book, its progress and notes grouped by chapter in reading order', async () => {
    const wrapper = await mountPage()
    await flushPromises()

    expect(wrapper.get('h1').text()).toBe('夜的图书馆')
    expect(wrapper.text()).toContain('Read/In Demo')
    expect(wrapper.get('[role="progressbar"]').attributes('aria-valuenow')).toBe('42')
    expect(wrapper.text()).toContain('继续阅读')
    expect(wrapper.get('[role="tab"][aria-selected="true"]').text().replace(/\s+/g, '')).toBe('划线批注3')
    const chapters = wrapper.get('section[aria-label="划线批注"]').findAll('section[aria-label]')
    expect(chapters.map((c) => c.attributes('aria-label'))).toEqual(['第一章', '第二章'])
    expect(chapters[0]!.findAll('blockquote').map((q) => q.text())).toEqual(['摘录 1', '摘录 2'])
    expect(listNotes).toHaveBeenCalledWith(4, 1, 100)
  })

  it('offers to start reading a book without progress and shows the empty note state', async () => {
    vi.mocked(getProgress).mockResolvedValue(null)
    vi.mocked(listNotes).mockResolvedValue({ records: [], page: 1, size: 100, total: 0, pages: 0 })
    const wrapper = await mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('开始阅读')
    expect(wrapper.text()).toContain('还没有在这本书里留下划线')
    expect(wrapper.findAll('button').find((b) => b.text().includes('导出笔记'))!.attributes('disabled')).toBeDefined()
  })

  it('deletes a note after confirmation and exports the book notes', async () => {
    vi.mocked(deleteNote).mockResolvedValue(undefined)
    vi.mocked(exportBookNotes).mockResolvedValue(undefined)
    const wrapper = await mountPage()
    await flushPromises()

    await wrapper.findAll('button').find((b) => b.text().includes('导出笔记'))!.trigger('click')
    expect(exportBookNotes).toHaveBeenCalledWith(4)

    await wrapper.get('[aria-label="删除笔记 1"]').trigger('click')
    await wrapper.findAll('button').filter((b) => b.text() === '删除').at(-1)!.trigger('click')
    await flushPromises()
    expect(deleteNote).toHaveBeenCalledWith(1)
    expect(wrapper.text()).toContain('笔记已删除')
  })

  it('explains a missing book', async () => {
    vi.mocked(getBook).mockRejectedValue(new ApiError('not found', 404, 404))
    const wrapper = await mountPage()
    await flushPromises()
    expect(wrapper.text()).toContain('这本书不存在，或已被删除。')
  })

  it('shows the book reflections on the 读后札记 tab', async () => {
    vi.mocked(listReflections).mockResolvedValue({
      records: [{ id: 7, bookId: 4, bookTitle: '夜的图书馆', spineIndex: 2, chapterTitle: '第二章', content: '读完第二章。', createdAt: '2026-12-06T08:00:00Z', updatedAt: '2026-12-06T08:00:00Z' }],
      page: 1, size: 20, total: 1, pages: 1,
    })
    const wrapper = await mountPage('/books/4?tab=reflections')
    await flushPromises()

    expect(listReflections).toHaveBeenCalledWith({ bookId: 4, page: 1, size: 20 })
    expect(wrapper.text()).toContain('读完第二章。')
    expect(wrapper.text()).toContain('写全书札记')
    expect(wrapper.find('section[aria-label="划线批注"]').exists()).toBe(false)

    const button = (label: string) => wrapper.findAll('button').find((b) => b.text() === label)!
    await button('写全书札记').trigger('click')
    await wrapper.get('textarea').setValue('   ')
    expect(button('保存').attributes('disabled')).toBeDefined()
    await wrapper.get('textarea').setValue('全书读后。')
    await button('保存').trigger('click')
    await flushPromises()
    expect(createReflection).toHaveBeenCalledWith(4, { spineIndex: null, chapterTitle: null, content: '全书读后。' })
    expect(wrapper.find('textarea').exists()).toBe(false)

    await wrapper.get('[aria-label="修改札记 7"]').trigger('click')
    expect((wrapper.get('textarea').element as HTMLTextAreaElement).value).toBe('读完第二章。')
    await wrapper.get('textarea').setValue('再读第二章。')
    await button('保存').trigger('click')
    await flushPromises()
    expect(updateReflection).toHaveBeenCalledWith(7, '再读第二章。')

    await wrapper.get('[aria-label="删除札记 7"]').trigger('click')
    await button('删除').trigger('click')
    await flushPromises()
    expect(deleteReflection).toHaveBeenCalledWith(7)
  })
})
