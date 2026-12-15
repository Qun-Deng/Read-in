import { beforeEach, describe, expect, it, vi } from 'vitest'

const apiRequest = vi.fn()
vi.mock('@/shared/api/http', () => ({ apiRequest: (...args: unknown[]) => apiRequest(...args) }))

import {
  communityAssistantLocation,
  communityColor,
  getGraph,
  listGraphCommunities,
  listNoteLinks,
  nodeLocation,
  rebuildGraphCommunities,
  removeLink,
  type GraphNode,
} from './graphApi'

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
    await listGraphCommunities()
    await rebuildGraphCommunities()
    expect(apiRequest.mock.calls.map(([config]) => config)).toEqual([
      { method: 'GET', url: '/graph', params: { bookId: 3, concepts: 20 } },
      { method: 'GET', url: '/notes/7/links' },
      { method: 'DELETE', url: '/graph/links/9' },
      { method: 'GET', url: '/graph/communities' },
      { method: 'POST', url: '/graph/communities/rebuild' },
    ])
  })

  it('builds deterministic community colors and assistant synthesis routes', () => {
    expect(communityColor(0)).toMatch(/^#[0-9A-F]{6}$/i)
    expect(communityColor(6)).toBe(communityColor(0))
    expect(communityAssistantLocation({
      id: 1, communityIndex: 0, title: '孤独与反抗', summary: '跨书总结',
      conceptCount: 3, bookCount: 2, modularityScore: 0.42,
      concepts: ['孤独', '荒诞'], bookTitles: ['局外人', '西西弗神话'],
    })).toEqual({
      name: 'assistant',
      query: {
        mode: 'IDEA_SYNTHESIS',
        prompt: expect.stringContaining('孤独与反抗'),
        communityId: '1',
      },
    })
  })

  it('opens each node type where it lives', () => {
    expect(nodeLocation(node({ cfi: 'epubcfi(/6/2)' }))).toEqual(
      { name: 'reader', params: { bookId: 3 }, query: { cfi: 'epubcfi(/6/2)' } })
    expect(nodeLocation(node({ type: 'PASSAGE', spineIndex: 4 }))).toEqual(
      { name: 'reader', params: { bookId: 3 }, query: { spine: '4' } })
    expect(nodeLocation(node({ type: 'REFLECTION' }))).toEqual(
      { name: 'book', params: { bookId: 3 }, query: { tab: 'reflections', reflection: '1' } })
    expect(nodeLocation(node({ type: 'PASSAGE' }))).toBeNull()
    expect(nodeLocation(node({ type: 'NOTE' }))).toBeNull()
    expect(nodeLocation(node({ type: 'BOOK' }))).toEqual(
      { name: 'book', params: { bookId: 3 }, query: { tab: 'graph' } })
    expect(nodeLocation(node({ type: 'CONCEPT', bookId: null }))).toBeNull()
  })
})
