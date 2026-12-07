import { beforeEach, describe, expect, it, vi } from 'vitest'

const apiRequest = vi.fn()
vi.mock('@/shared/api/http', () => ({ apiRequest: (...args: unknown[]) => apiRequest(...args) }))

import { getGraph, listNoteLinks, nodeLocation, removeLink, type GraphNode } from './graphApi'

function node(overrides: Partial<GraphNode>): GraphNode {
  return {
    id: 'note:1', type: 'NOTE', refId: 1, label: 'x', bookId: 3, bookTitle: 'B',
    chapterTitle: null, cfi: null, spineIndex: null, weight: 1, ...overrides,
  }
}

describe('graphApi', () => {
  beforeEach(() => apiRequest.mockReset().mockResolvedValue(undefined))

  it('calls the graph endpoints', async () => {
    await getGraph({ bookId: 3, concepts: 20 })
    await listNoteLinks(7)
    await removeLink(9)
    expect(apiRequest.mock.calls.map(([config]) => config)).toEqual([
      { method: 'GET', url: '/graph', params: { bookId: 3, concepts: 20 } },
      { method: 'GET', url: '/notes/7/links' },
      { method: 'DELETE', url: '/graph/links/9' },
    ])
  })

  it('opens each node type where it lives', () => {
    expect(nodeLocation(node({ cfi: 'epubcfi(/6/2)' }))).toEqual(
      { name: 'reader', params: { bookId: 3 }, query: { cfi: 'epubcfi(/6/2)' } })
    expect(nodeLocation(node({ type: 'PASSAGE', spineIndex: 4 }))).toEqual(
      { name: 'reader', params: { bookId: 3 }, query: { spine: '4' } })
    expect(nodeLocation(node({ type: 'REFLECTION' }))).toEqual(
      { name: 'book', params: { bookId: 3 }, query: { tab: 'reflections' } })
    expect(nodeLocation(node({ type: 'BOOK' }))).toEqual(
      { name: 'book', params: { bookId: 3 }, query: { tab: 'graph' } })
    expect(nodeLocation(node({ type: 'CONCEPT', bookId: null }))).toBeNull()
  })
})
