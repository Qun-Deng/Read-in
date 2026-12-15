import { flushPromises, mount } from '@vue/test-utils'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { getGraph, rebuildGraphCommunities, removeLink, type GraphNode, type KnowledgeGraph } from './graphApi'
import GraphView from './GraphView.vue'

vi.mock('./graphApi', async (importOriginal) => ({
  ...(await importOriginal<typeof import('./graphApi')>()),
  getGraph: vi.fn(),
  removeLink: vi.fn(),
  rebuildGraphCommunities: vi.fn(),
}))

const node = (id: string, type: GraphNode['type'], label: string, weight = 1, extra: Partial<GraphNode> = {}): GraphNode => ({
  id, type, refId: Number(id.split(':')[1]), label, bookId: 3, bookTitle: '夜的图书馆',
  chapterTitle: '第一章', cfi: 'epubcfi(/6/2)', spineIndex: null, weight, ...extra,
})

const graph: KnowledgeGraph = {
  nodes: [
    node('concept:1', 'CONCEPT', '自由意志', 3, { bookId: null, bookTitle: null, chapterTitle: null, cfi: null }),
    node('concept:2', 'CONCEPT', '记忆', 1, { bookId: null, bookTitle: null, chapterTitle: null, cfi: null }),
    node('note:10', 'NOTE', '人是否拥有自由意志'),
    node('note:11', 'NOTE', '选择塑造了人'),
  ],
  edges: [
    { id: 'mentions:note:10:1', source: 'note:10', target: 'concept:1', type: 'MENTIONS', relationType: null, explanation: null, linkId: null, weight: 1 },
    { id: 'link:7', source: 'note:10', target: 'note:11', type: 'RELATES', relationType: 'EXTENDS', explanation: '选择延伸了自由的讨论', linkId: 7, weight: 1 },
  ],
  truncated: true,
  pendingSources: 2,
}

async function mountView(bookId?: number) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', component: { template: '<div />' } },
      { path: '/reader/:bookId', name: 'reader', component: { template: '<div />' } },
      { path: '/books/:bookId', name: 'book', component: { template: '<div />' } },
      { path: '/assistant', name: 'assistant', component: { template: '<div />' } },
    ],
  })
  await router.push('/')
  const wrapper = mount(GraphView, {
    props: { bookId },
    attachTo: document.body,
    global: {
      plugins: [[VueQueryPlugin, { queryClient: new QueryClient({ defaultOptions: { queries: { retry: false } } }) }], router],
      stubs: { KnowledgeGraphCanvas: true, Teleport: true },
    },
  })
  await flushPromises()
  return wrapper
}

const button = (wrapper: Awaited<ReturnType<typeof mountView>>, text: string) =>
  wrapper.findAll('button').find((b) => b.text().replace(/\s+/g, '').includes(text))!

describe('GraphView', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(getGraph).mockResolvedValue(graph)
  })

  it('loads the requested graph and explains what is pending or hidden', async () => {
    const wrapper = await mountView(3)
    expect(getGraph).toHaveBeenCalledWith({ bookId: 3, concepts: 40 })
    expect(wrapper.get('[data-testid="graph-pending"]').text()).toContain('2 条')
    expect(wrapper.text()).toContain('只显示了最常出现的部分概念')
    expect(wrapper.find('graph-canvas-stub, knowledge-graph-canvas-stub').attributes('label')).toContain('本书图谱')

    await wrapper.get('select').setValue('80')
    await flushPromises()
    expect(getGraph).toHaveBeenLastCalledWith({ bookId: 3, concepts: 80 })
  })

  it('selects a concept from the list and walks to its neighbours', async () => {
    const wrapper = await mountView()
    const chips = wrapper.findAll('[data-testid="graph-detail"] button').map((b) => b.text())
    expect(chips[0]).toContain('自由意志')

    await button(wrapper, '自由意志').trigger('click')
    const detail = wrapper.get('[data-testid="graph-detail"]')
    expect(detail.text()).toContain('概念')
    expect(detail.text()).toContain('相连的 1 项')

    await button(wrapper, '人是否拥有自由意志').trigger('click')
    expect(wrapper.get('[data-testid="graph-detail"]').text()).toContain('向前延伸')
    expect(wrapper.get('[data-testid="graph-detail"] a').attributes('href')).toBe('/reader/3?cfi=epubcfi(/6/2)')
    expect(wrapper.get('[data-testid="graph-node-ask"]').attributes('href')).toContain('/assistant?mode=IDEA_SYNTHESIS')
  })

  it('removes a relation after confirmation and reloads the graph', async () => {
    vi.mocked(removeLink).mockResolvedValue(undefined)
    const wrapper = await mountView()
    await button(wrapper, '自由意志').trigger('click')
    await button(wrapper, '人是否拥有自由意志').trigger('click')
    await button(wrapper, '移除关联').trigger('click')
    expect(wrapper.text()).toContain('移除这条关联？')

    await wrapper.findAll('button').filter((b) => b.text().trim() === '移除').at(-1)!.trigger('click')
    await flushPromises()
    expect(removeLink).toHaveBeenCalledWith(7)
    expect(getGraph).toHaveBeenCalledTimes(2)
  })

  it('compares both sides of a relation with independent source destinations', async () => {
    const wrapper = await mountView(3)
    wrapper.getComponent({ name: 'KnowledgeGraphCanvas' }).vm.$emit('select', 'link:7')
    await flushPromises()
    const sources = wrapper.get('[data-testid="relation-sources"]')
    expect(sources.findAll('a')).toHaveLength(2)
    expect(sources.text()).toContain('夜的图书馆')
    expect(sources.text()).toContain('第一章')
    expect(wrapper.text()).toContain('选择延伸了自由的讨论')
  })

  it('shows an inviting empty state', async () => {
    vi.mocked(getGraph).mockResolvedValue({ nodes: [], edges: [], truncated: false, pendingSources: 0 })
    const wrapper = await mountView()
    expect(wrapper.get('[data-testid="graph-empty"]').text()).toContain('图谱还是一片空白')
  })

  it('displays GraphRAG theme communities, rebuilds them and links into assistant synthesis', async () => {
    vi.mocked(getGraph).mockResolvedValue({
      ...graph,
      nodes: [
        node('concept:1', 'CONCEPT', '自由意志', 3, { bookId: null, bookTitle: null, chapterTitle: null, cfi: null, communityId: 101 }),
        node('concept:2', 'CONCEPT', '记忆', 1, { bookId: null, bookTitle: null, chapterTitle: null, cfi: null, communityId: 101 }),
      ],
      communities: [
        {
          id: 101, communityIndex: 0, title: '自由意志 · 记忆',
          summary: '两本书围绕选择与记忆交织出存在主题。',
          conceptCount: 2, bookCount: 2, modularityScore: 0.45,
          concepts: ['自由意志', '记忆'], bookTitles: ['夜的图书馆', '局外人'],
        },
      ],
    })
    vi.mocked(rebuildGraphCommunities).mockResolvedValue([])

    const wrapper = await mountView()
    const pills = wrapper.get('[data-testid="graph-communities"]')
    expect(pills.text()).toContain('自由意志 · 记忆')

    await pills.findAll('button')[1]!.trigger('click')
    const detail = wrapper.get('[data-testid="graph-community-detail"]')
    expect(detail.text()).toContain('两本书围绕选择与记忆交织出存在主题。')
    expect(detail.get('[data-testid="graph-community-ask"]').attributes('href')).toContain('/assistant?mode=IDEA_SYNTHESIS')

    await wrapper.get('[data-testid="graph-rebuild-communities"]').trigger('click')
    await flushPromises()
    expect(rebuildGraphCommunities).toHaveBeenCalledTimes(1)
    expect(getGraph).toHaveBeenCalledTimes(2)
  })
})
