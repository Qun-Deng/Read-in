import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { deleteBook, listBooks, renameBook, updateBookStatus, uploadBook } from './book-api'
import BookshelfPage from './BookshelfPage.vue'

vi.mock('./book-api', () => ({
  listBooks: vi.fn(),
  uploadBook: vi.fn(),
  updateBookStatus: vi.fn(),
  renameBook: vi.fn(),
  deleteBook: vi.fn(),
}))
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
        Teleport: true,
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
    vi.mocked(uploadBook).mockResolvedValue({ ...pageResult.records[0], id: 2, title: '新书' })
    vi.mocked(updateBookStatus).mockResolvedValue({ ...pageResult.records[0], status: 'FINISHED' })
    vi.mocked(renameBook).mockResolvedValue({ ...pageResult.records[0], title: '夜航西飞（典藏版）' })
    vi.mocked(deleteBook).mockResolvedValue(undefined)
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
    expect(wrapper.text()).not.toContain('全部笔记')
    expect(wrapper.text()).toContain('阅读进程')
    expect(wrapper.text()).toContain('个人设置')
    expect(wrapper.find('[data-testid="book-link"]').exists()).toBe(true)
  })

  it('renders the empty shelf guidance when no books exist', async () => {
    vi.mocked(listBooks).mockResolvedValueOnce({
      records: [],
      page: 1,
      size: 10,
      total: 0,
      pages: 0,
    })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('书架还是空的')
    expect(wrapper.text()).toContain('共 0 本')
    expect(wrapper.findAll('button').some((button) => button.text() === '上传第一本书')).toBe(true)
    expect(wrapper.find('[data-testid="book-link"]').exists()).toBe(false)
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

  it('validates dropped files, uploads a valid EPUB and refreshes the shelf', async () => {
    const wrapper = mountPage()
    await flushPromises()

    await wrapper.get('main').trigger('drop', {
      dataTransfer: { files: [new File(['pdf'], 'book.pdf', { type: 'application/pdf' })], types: ['Files'] },
    })
    expect(uploadBook).not.toHaveBeenCalled()
    expect(wrapper.get('[role="status"]').text()).toContain('EPUB')

    const file = new File(['PK'], 'book.epub', { type: 'application/epub+zip' })
    await wrapper.get('main').trigger('drop', {
      dataTransfer: { files: [file], types: ['Files'] },
    })
    await flushPromises()
    expect(uploadBook).toHaveBeenCalledWith(file, expect.any(Function))
    expect(wrapper.text()).toContain('已上传《新书》')
  })

  it('changes reading status through the card menu', async () => {
    const wrapper = mountPage()
    await flushPromises()

    await wrapper.get('button[aria-label="更改《夜航西飞》的阅读状态"]').trigger('click')
    const finished = wrapper.findAll('[role="menuitemradio"]').find((item) => item.text().includes('已读'))
    await finished!.trigger('click')
    await flushPromises()

    expect(updateBookStatus).toHaveBeenCalledWith(1, 'FINISHED')
    expect(wrapper.text()).toContain('阅读状态已更新')
  })

  it('requires confirmation before deleting a book', async () => {
    const wrapper = mountPage()
    await flushPromises()

    await wrapper.get('button[aria-label="更改《夜航西飞》的阅读状态"]').trigger('click')
    const deleteAction = wrapper.findAll('[role="menuitem"]').find((item) => item.text().includes('删除'))
    await deleteAction!.trigger('click')
    expect(deleteBook).not.toHaveBeenCalled()
    expect(wrapper.get('[role="dialog"]').text()).toContain('夜航西飞')

    const confirm = wrapper.get('[role="dialog"]').findAll('button').at(-1)!
    await confirm.trigger('click')
    await flushPromises()

    expect(deleteBook).toHaveBeenCalledWith(1)
    expect(wrapper.text()).toContain('已删除《夜航西飞》')
  })

  it('renames a book through the card menu modal and updates the shelf', async () => {
    const wrapper = mountPage()
    await flushPromises()

    await wrapper.get('button[aria-label="更改《夜航西飞》的阅读状态"]').trigger('click')
    const renameAction = wrapper.findAll('[role="menuitem"]').find((item) => item.text().includes('重命名'))
    await renameAction!.trigger('click')

    const dialog = wrapper.get('[role="dialog"]')
    expect(dialog.text()).toContain('重命名书籍')
    const input = dialog.get('input[type="text"]')
    expect((input.element as HTMLInputElement).value).toBe('夜航西飞')

    await input.setValue('  夜航西飞（典藏版）  ')
    await dialog.get('form').trigger('submit')
    await flushPromises()

    expect(renameBook).toHaveBeenCalledWith(1, '夜航西飞（典藏版）')
    expect(wrapper.text()).toContain('已重命名为《夜航西飞（典藏版）》')
  })
})
