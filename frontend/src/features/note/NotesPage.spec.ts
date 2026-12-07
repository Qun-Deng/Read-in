import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { listBooks } from '@/features/book/book-api'
import {
  exportBookNotes,
  parseFilename,
  searchNotes,
  triggerBlobDownload,
  type CrossBookNote,
} from './noteApi'
import NotesPage from './NotesPage.vue'

vi.mock('@/features/book/book-api', () => ({ listBooks: vi.fn() }))
vi.mock('./noteApi', async (importOriginal) => ({
  ...await importOriginal<typeof import('./noteApi')>(),
  searchNotes: vi.fn(),
  exportBookNotes: vi.fn(),
  deleteNote: vi.fn(),
}))

const note: CrossBookNote = {
  id: 3,
  bookId: 7,
  bookTitle: 'The Reading Life',
  cfiRange: 'epubcfi(/6/4!/4/2/1:0,/6/4!/4/2/1:14)',
  chapterTitle: 'Chapter Two',
  quoteText: 'A sentence worth returning to.',
  noteContent: 'A private annotation.',
  color: 'BLUE',
  createdAt: '2026-12-06T08:00:00Z',
}

const notesPage = {
  records: [note],
  page: 1,
  size: 10,
  total: 1,
  pages: 1,
}

function mountPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  return mount(NotesPage, {
    global: {
      plugins: [[VueQueryPlugin, { queryClient }]],
      stubs: {
        AppSidebar: true, MobileNav: true,
        RouterLink: { props: ['to'], template: '<a><slot /></a>' },
      },
    },
  })
}

describe('NotesPage', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(searchNotes).mockResolvedValue(notesPage)
    vi.mocked(exportBookNotes).mockResolvedValue(undefined)
    vi.mocked(listBooks).mockResolvedValue({
      records: [{
        id: 7,
        title: 'The Reading Life',
        author: null,
        fileName: 'reading.epub',
        fileSize: 1000,
        status: 'READING',
        createdAt: '2026-12-06T08:00:00Z',
      }],
      page: 1,
      size: 100,
      total: 1,
      pages: 1,
    })
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('renders cross-book note content and metadata', async () => {
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain(note.bookTitle)
    expect(wrapper.text()).toContain(note.quoteText)
    expect(wrapper.text()).toContain(note.noteContent!)
    expect(wrapper.text()).toContain(note.chapterTitle!)
    expect(wrapper.get('h1').text()).toBe('全部笔记')
  })

  it('passes debounced keyword and semantic color filters to the API', async () => {
    const wrapper = mountPage()
    await flushPromises()
    vi.mocked(searchNotes).mockClear()

    await wrapper.get('input[type="search"]').setValue('memory')
    await new Promise((resolve) => setTimeout(resolve, 320))
    await flushPromises()
    expect(vi.mocked(searchNotes).mock.calls.at(-1)?.[0]).toMatchObject({
      page: 1,
      keyword: 'memory',
    })

    await wrapper.get('button[aria-label="核心观点"]').trigger('click')
    await flushPromises()
    expect(vi.mocked(searchNotes).mock.calls.at(-1)?.[0]).toMatchObject({
      page: 1,
      color: 'YELLOW',
    })
  })

  it('exports the selected book from the filter toolbar', async () => {
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.get('select[aria-label="按书籍筛选"]').setValue('7')
    await flushPromises()

    const exportButton = wrapper.findAll('button').find((button) =>
      button.text().includes('导出本书 Markdown'),
    )
    await exportButton!.trigger('click')
    await flushPromises()
    expect(exportBookNotes).toHaveBeenCalledWith(7)
  })

  it('creates and revokes an object URL for Markdown downloads', async () => {
    const createObjectURL = vi.fn(() => 'blob:markdown')
    const revokeObjectURL = vi.fn()
    vi.stubGlobal('URL', {
      ...URL,
      createObjectURL,
      revokeObjectURL,
    })
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined)
    const blob = new Blob(['# Notes'], { type: 'text/markdown' })

    triggerBlobDownload(blob, '笔记.md')

    expect(createObjectURL).toHaveBeenCalledWith(blob)
    expect(click).toHaveBeenCalledTimes(1)
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:markdown')
    expect(parseFilename("attachment; filename*=UTF-8''%E7%AC%94%E8%AE%B0.md", 'fallback.md'))
      .toBe('笔记.md')
  })
})
