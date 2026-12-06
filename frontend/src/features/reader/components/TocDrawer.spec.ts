import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, ref } from 'vue'

import { deleteNote, type BookNote } from '@/features/note/noteApi'
import TocDrawer from './TocDrawer.vue'

vi.mock('@/features/note/noteApi', () => ({ deleteNote: vi.fn() }))

const note: BookNote = {
  id: 4,
  bookId: 7,
  cfiRange: 'epubcfi(/6/4!/4/2/1:0,/6/4!/4/2/1:16)',
  quoteText: 'A quoted line from the book.',
  chapterTitle: 'Chapter Two',
  noteContent: 'A thoughtful annotation.',
  color: 'GREEN',
  createdAt: '2026-12-06T08:00:00Z',
  updatedAt: '2026-12-06T08:00:00Z',
}

const Harness = defineComponent({
  components: { TocDrawer },
  setup() {
    const notes = ref<BookNote[]>([note])
    function onDeleted(noteId: number) {
      notes.value = notes.value.filter((item) => item.id !== noteId)
    }
    return { notes, onDeleted }
  },
  template: '<TocDrawer :open="true" :items="[]" :notes="notes" :book-id="7" @deleted="onDeleted" />',
})

function mountDrawer() {
  return mount(Harness, {
    global: {
      stubs: { Teleport: true },
    },
  })
}

describe('TocDrawer notes tab', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(deleteNote).mockResolvedValue(undefined)
  })

  it('renders note count, quote, annotation, and jumps with the correct CFI', async () => {
    const wrapper = mountDrawer()
    const tabs = wrapper.findAll('[role="tab"]')
    expect(tabs[1]?.text()).toContain('划线笔记 (1)')
    await tabs[1]!.trigger('click')

    expect(wrapper.text()).toContain(note.quoteText)
    expect(wrapper.text()).toContain(note.noteContent!)
    expect(wrapper.text()).toContain(note.chapterTitle!)

    const quoteButton = wrapper.findAll('button').find((button) => button.text().includes(note.quoteText))
    await quoteButton!.trigger('click')
    expect(wrapper.findComponent(TocDrawer).emitted('select-note')?.[0]?.[0]).toEqual(note)
  })

  it('deletes after confirmation and removes the note from the list', async () => {
    const wrapper = mountDrawer()
    await wrapper.findAll('[role="tab"]')[1]!.trigger('click')
    await wrapper.get('button[aria-label="删除划线 4"]').trigger('click')

    const dialog = wrapper.get('[role="dialog"]')
    await dialog.findAll('button').at(-1)!.trigger('click')
    await flushPromises()

    expect(deleteNote).toHaveBeenCalledWith(4)
    expect(wrapper.findComponent(TocDrawer).emitted('deleted')?.[0]).toEqual([4])
    expect(wrapper.text()).not.toContain(note.quoteText)
    expect(wrapper.text()).toContain('划线笔记 (0)')
  })
})
