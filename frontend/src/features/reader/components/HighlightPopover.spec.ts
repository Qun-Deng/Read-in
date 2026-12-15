import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { createNote, type BookNote } from '@/features/note/noteApi'
import type { SelectionEvent } from '../engine/EpubEngine'
import HighlightPopover from './HighlightPopover.vue'

vi.mock('@/features/note/noteApi', () => ({ createNote: vi.fn() }))

const selection: SelectionEvent = {
  cfiRange: 'epubcfi(/6/4!/4/2/1:0,/6/4!/4/2/1:12)',
  quoteText: 'A memorable sentence.',
  chapterTitle: 'Chapter One',
  x: 320,
  y: 260,
  width: 180,
  height: 24,
}

const created: BookNote = {
  id: 11,
  bookId: 7,
  cfiRange: selection.cfiRange,
  quoteText: selection.quoteText,
  chapterTitle: selection.chapterTitle,
  noteContent: null,
  color: 'YELLOW',
  createdAt: '2026-12-06T08:00:00Z',
  updatedAt: '2026-12-06T08:00:00Z',
}

function mountPopover() {
  return mount(HighlightPopover, {
    props: { bookId: 7, selection },
  })
}

describe('HighlightPopover', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(createNote).mockResolvedValue(created)
  })

  it.each([['佳句摘抄', 'PURPLE'], ['辅助理解', 'GRAY']])('saves %s without requiring a comment', async (label, color) => {
    const wrapper = mountPopover()
    await wrapper.get(`button[aria-label="${label}高亮"]`).trigger('click')
    await flushPromises()
    expect(createNote).toHaveBeenCalledWith(7, expect.objectContaining({ color, noteContent: undefined }))
    expect(wrapper.emitted('close')).toHaveLength(1)
  })

  it('creates a pure yellow highlight and closes', async () => {
    const wrapper = mountPopover()
    await wrapper.get('button[aria-label="核心观点高亮"]').trigger('click')
    await flushPromises()

    expect(createNote).toHaveBeenCalledWith(7, expect.objectContaining({
      cfiRange: selection.cfiRange,
      quoteText: selection.quoteText,
      chapterTitle: selection.chapterTitle,
      color: 'YELLOW',
      noteContent: undefined,
    }))
    expect(wrapper.emitted('created')?.[0]?.[0]).toEqual(created)
    expect(wrapper.emitted('close')).toHaveLength(1)
  })

  it('expands the editor and submits annotation content with the selected color', async () => {
    const wrapper = mountPopover()
    await wrapper.get('button[aria-expanded]').trigger('click')
    await wrapper.get('button[aria-label="概念定义高亮"]').trigger('click')
    await wrapper.get('textarea').setValue('A note about this passage.')
    await wrapper.findAll('button').find((button) => button.text() === '保存')!.trigger('click')
    await flushPromises()

    expect(createNote).toHaveBeenCalledWith(7, expect.objectContaining({
      cfiRange: selection.cfiRange,
      quoteText: selection.quoteText,
      color: 'BLUE',
      noteContent: 'A note about this passage.',
    }))
    expect(wrapper.emitted('close')).toHaveLength(1)
  })

  it('opens the ask-agent panel and emits a quick WHO_IS_THIS selection ask request', async () => {
    const wrapper = mountPopover()
    await wrapper.get('[data-testid="highlight-ask-trigger"]').trigger('click')
    expect(wrapper.find('[data-testid="highlight-ask-panel"]').exists()).toBe(true)

    await wrapper.get('[data-testid="highlight-ask-who"]').trigger('click')
    const emitted = wrapper.emitted('ask')
    expect(emitted).toHaveLength(1)
    expect(emitted![0]![0]).toEqual(expect.objectContaining({
      selection,
      intentHint: 'WHO_IS_THIS',
      question: '「A memorable sentence.」是谁？',
      autoSend: true,
    }))
    expect(wrapper.emitted('close')).toHaveLength(1)
  })

  it('requests only a local explanation rather than an analysis of the whole chapter', async () => {
    const wrapper = mountPopover()
    await wrapper.get('[data-testid="highlight-ask-trigger"]').trigger('click')
    await wrapper.get('[data-testid="highlight-ask-explain"]').trigger('click')
    expect(wrapper.emitted('ask')?.[0]?.[0]).toMatchObject({
      selection, intentHint: 'EXPLAIN_SELECTION', question: '请解释「A memorable sentence.」这段话的含义。',
    })
  })

  it('copies the selected quote text to clipboard with visual confirmation', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', {
      value: { writeText },
      configurable: true,
    })
    const wrapper = mountPopover()
    await wrapper.get('[data-testid="highlight-copy-trigger"]').trigger('click')
    await flushPromises()

    expect(writeText).toHaveBeenCalledWith(selection.quoteText)
    expect(wrapper.get('[data-testid="highlight-copy-trigger"]').text()).toContain('已复制')
  })
})
