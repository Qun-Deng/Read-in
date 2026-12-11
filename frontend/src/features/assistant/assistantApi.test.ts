import { describe, expect, it } from 'vitest'

import { citationLocation, sessionDisplayTitle, splitCitations, type AssistantCitation } from './assistantApi'

const citation = (overrides: Partial<AssistantCitation>): AssistantCitation => ({
  label: 'N1', type: 'NOTE', refId: 1, bookId: 4, bookTitle: 'B', chapterTitle: null,
  excerpt: '', cfi: 'epubcfi(/6/2)', spineIndex: null, ...overrides,
})

describe('assistantApi', () => {
  it('splits answers around citation markers', () => {
    expect(splitCitations('孤独[N1]与城市[C2][R1]。[X1]')).toEqual([
      { kind: 'text', text: '孤独' },
      { kind: 'cite', label: 'N1' },
      { kind: 'text', text: '与城市' },
      { kind: 'cite', label: 'C2' },
      { kind: 'cite', label: 'R1' },
      { kind: 'text', text: '。[X1]' },
    ])
    expect(splitCitations('')).toEqual([])
  })

  it('opens each citation where it lives', () => {
    expect(citationLocation(citation({}))).toEqual({ name: 'reader', params: { bookId: 4 }, query: { cfi: 'epubcfi(/6/2)' } })
    expect(citationLocation(citation({ type: 'REFLECTION', cfi: null }))).toEqual(
      { name: 'book', params: { bookId: 4 }, query: { tab: 'reflections' } })
    expect(citationLocation(citation({ type: 'PASSAGE', cfi: null, spineIndex: 7 }))).toEqual(
      { name: 'reader', params: { bookId: 4 }, query: { spine: '7' } })
  })

  it('prefers custom or auto-generated title over preview', () => {
    expect(sessionDisplayTitle({ title: '《西线无战事》主题梳理', preview: '我最近读的书里有哪些主题？' }))
      .toBe('《西线无战事》主题梳理')
    expect(sessionDisplayTitle({ title: null, preview: '我最近读的书里\n有哪些主题？' }))
      .toBe('我最近读的书里 有哪些主题？')
    expect(sessionDisplayTitle({ title: '   ', preview: null }))
      .toBe('未命名对话')
  })
})
