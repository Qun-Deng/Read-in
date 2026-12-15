import type { RouteLocationRaw } from 'vue-router'

import { apiRequest } from '@/shared/api/http'

export type GraphNodeType = 'BOOK' | 'CONCEPT' | 'NOTE' | 'REFLECTION' | 'PASSAGE'
export type RelationType = 'COMPLEMENT' | 'CONTRAST' | 'EXTENDS'

export interface GraphNode {
  /** "type:refId", e.g. "concept:9". */
  id: string
  type: GraphNodeType
  refId: number
  label: string
  bookId: number | null
  bookTitle: string | null
  chapterTitle: string | null
  cfi: string | null
  spineIndex: number | null
  weight: number
  communityId?: number | null
}

export interface GraphCommunity {
  id: number
  communityIndex: number
  title: string
  summary: string
  conceptCount: number
  bookCount: number
  modularityScore: number
  concepts: string[]
  bookTitles: string[]
}

export interface GraphEdge {
  id: string
  source: string
  target: string
  type: 'MENTIONS' | 'RELATES'
  relationType: RelationType | null
  explanation: string | null
  /** Set on a single relation (removable); null on book-to-book aggregates. */
  linkId: number | null
  weight: number
}

export interface KnowledgeGraph {
  nodes: GraphNode[]
  edges: GraphEdge[]
  truncated: boolean
  pendingSources: number
  communities?: GraphCommunity[]
}

export interface RelatedLink {
  linkId: number
  relationType: RelationType
  explanation: string
  other: GraphNode
}

export const DEFAULT_CONCEPTS = 40

export const RELATION_LABELS: Record<RelationType, string> = {
  COMPLEMENT: '相互补充',
  CONTRAST: '彼此对照',
  EXTENDS: '向前延伸',
}

export const NODE_TYPE_LABELS: Record<GraphNodeType, string> = {
  BOOK: '书籍',
  CONCEPT: '概念',
  NOTE: '划线',
  REFLECTION: '札记',
  PASSAGE: '原文',
}

export const COMMUNITY_PALETTE = [
  '#B8894A',
  '#5F7F6A',
  '#4F6D8B',
  '#9B5146',
  '#7A5C7E',
  '#7B7D4E',
] as const

export function communityColor(communityIndex: number): string {
  const safe = Math.abs(Math.trunc(communityIndex))
  return COMMUNITY_PALETTE[safe % COMMUNITY_PALETTE.length]!
}

export function getGraph(params: { bookId?: number; concepts?: number } = {}): Promise<KnowledgeGraph> {
  return apiRequest({ method: 'GET', url: '/graph', params })
}

export function listGraphCommunities(): Promise<GraphCommunity[]> {
  return apiRequest({ method: 'GET', url: '/graph/communities' })
}

export function rebuildGraphCommunities(): Promise<GraphCommunity[]> {
  return apiRequest({ method: 'POST', url: '/graph/communities/rebuild' })
}

export function communityAssistantLocation(community: GraphCommunity): RouteLocationRaw {
  const concepts = community.concepts.slice(0, 5).join('、')
  const prompt = concepts
    ? `请结合我读过的书与笔记，深度梳理「${community.title}」这一主题脉络（涉及概念：${concepts}），分析不同书之间的思想呼应与张力。`
    : `请结合我读过的书与笔记，深度梳理「${community.title}」这一跨书主题脉络。`
  return {
    name: 'assistant',
    query: {
      mode: 'IDEA_SYNTHESIS',
      prompt,
      communityId: String(community.id),
    },
  }
}

export function nodeAssistantLocation(node: GraphNode): RouteLocationRaw {
  if (node.type === 'CONCEPT') {
    return {
      name: 'assistant',
      query: {
        mode: 'IDEA_SYNTHESIS',
        prompt: `请结合我读过的书与划线，梳理「${node.label}」这个概念在不同书里的讨论、呼应与分歧。`,
        concept: node.label,
      },
    }
  }
  if (node.type === 'BOOK') {
    return {
      name: 'assistant',
      query: {
        mode: 'IDEA_SYNTHESIS',
        prompt: `请结合我在《${node.label}》中的划线、札记和知识图谱，梳理它与我书架上其他书之间的思想联系。`,
      },
    }
  }
  const bookPrefix = node.bookTitle ? `在《${node.bookTitle}》中` : ''
  return {
    name: 'assistant',
    query: {
      mode: 'IDEA_SYNTHESIS',
      prompt: `请围绕我${bookPrefix}留下的这段${NODE_TYPE_LABELS[node.type]}「${node.label}」，延伸探讨它背后的观点以及与其他书的互文关系。`,
      ...(node.type === 'NOTE' ? { noteId: String(node.refId) } : {}),
    },
  }
}

export function edgeAssistantLocation(
  edge: GraphEdge,
  source?: GraphNode,
  target?: GraphNode,
): RouteLocationRaw {
  const relationText = edge.relationType ? RELATION_LABELS[edge.relationType] : '关联'
  const pair = source && target
    ? `「${source.label}」与「${target.label}」`
    : '这两个节点'
  const detail = edge.explanation ? `（图谱说明：${edge.explanation}）` : ''
  return {
    name: 'assistant',
    query: {
      mode: 'IDEA_SYNTHESIS',
      prompt: `请深入分析${pair}之间的「${relationText}」关系${detail}，并结合相关原文与我的笔记展开讨论。`,
      ...(edge.linkId ? { linkId: String(edge.linkId) } : {}),
    },
  }
}

export interface PairedLink {
  id: number
  relationType: RelationType
  explanation: string
  sourceNote: GraphNode
  target: GraphNode
}

export function linksBetween(first: number, second: number): Promise<PairedLink[]> {
  return apiRequest({ method: 'GET', url: '/graph/links', params: { first, second } })
}

export function listNoteLinks(noteId: number): Promise<RelatedLink[]> {
  return apiRequest({ method: 'GET', url: `/notes/${noteId}/links` })
}

export function removeLink(linkId: number): Promise<void> {
  return apiRequest({ method: 'DELETE', url: `/graph/links/${linkId}` })
}

/** Where a node opens: notes and passages in the reader, reflections and books on the book page. */
export function nodeLocation(node: GraphNode): RouteLocationRaw | null {
  if (node.bookId === null) return null
  if (node.type === 'NOTE' && !node.cfi) return null
  if (node.type === 'NOTE' && node.cfi) {
    return { name: 'reader', params: { bookId: node.bookId }, query: { cfi: node.cfi } }
  }
  if (node.type === 'PASSAGE') {
    return node.spineIndex ? { name: 'reader', params: { bookId: node.bookId }, query: { spine: String(node.spineIndex) } } : null
  }
  if (node.type === 'REFLECTION') {
    return { name: 'book', params: { bookId: node.bookId }, query: { tab: 'reflections', reflection: String(node.refId) } }
  }
  return { name: 'book', params: { bookId: node.bookId }, query: { tab: 'graph' } }
}
