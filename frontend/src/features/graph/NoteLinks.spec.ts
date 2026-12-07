import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { createMemoryHistory, createRouter } from 'vue-router'
import { describe, expect, it, vi } from 'vitest'

import { listNoteLinks, type GraphNode } from './graphApi'
import NoteLinks from './NoteLinks.vue'

vi.mock('./graphApi', async (importOriginal) => ({
  ...(await importOriginal<typeof import('./graphApi')>()),
  listNoteLinks: vi.fn(),
}))

const other = (id: number, bookId: number, bookTitle: string): GraphNode => ({
  id: `note:${id}`, type: 'NOTE', refId: id, label: `笔记 ${id}`, bookId, bookTitle,
  chapterTitle: null, cfi: `epubcfi(/6/${id})`, spineIndex: null, weight: 1,
})

describe('NoteLinks', () => {
  it('jumps in place within the book and links out to other books', async () => {
    vi.mocked(listNoteLinks).mockResolvedValue([
      { linkId: 1, relationType: 'COMPLEMENT', explanation: '同一主题', other: other(4, 3, '本书') },
      { linkId: 2, relationType: 'CONTRAST', explanation: '观点相反', other: other(8, 9, '另一本书') },
    ])
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/reader/:bookId', name: 'reader', component: { template: '<div />' } }],
    })
    const wrapper = mount(NoteLinks, {
      props: { noteId: 5, bookId: 3 },
      global: { plugins: [[VueQueryPlugin, { queryClient: new QueryClient() }], router] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('与这段呼应的 2 处')
    await wrapper.get('button').trigger('click')
    expect(wrapper.emitted('jump')).toEqual([['epubcfi(/6/4)']])
    const link = wrapper.get('a')
    expect(link.text()).toContain('彼此对照 · 另一本书')
    expect(link.attributes('href')).toBe('/reader/9?cfi=epubcfi(/6/8)')
  })

  it('renders nothing without relations', async () => {
    vi.mocked(listNoteLinks).mockResolvedValue([])
    const wrapper = mount(NoteLinks, {
      props: { noteId: 5, bookId: 3 },
      global: { plugins: [[VueQueryPlugin, { queryClient: new QueryClient() }]] },
    })
    await flushPromises()
    expect(wrapper.find('[data-testid="note-links"]').exists()).toBe(false)
  })
})
