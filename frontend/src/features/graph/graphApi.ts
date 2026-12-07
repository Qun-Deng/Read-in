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

export function getGraph(params: { bookId?: number; concepts?: number } = {}): Promise<KnowledgeGraph> {
  return apiRequest({ method: 'GET', url: '/graph', params })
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
  if (node.type === 'NOTE' && node.cfi) {
    return { name: 'reader', params: { bookId: node.bookId }, query: { cfi: node.cfi } }
  }
  if (node.type === 'PASSAGE') {
    return { name: 'reader', params: { bookId: node.bookId }, query: node.spineIndex ? { spine: String(node.spineIndex) } : {} }
  }
  if (node.type === 'REFLECTION') {
    return { name: 'book', params: { bookId: node.bookId }, query: { tab: 'reflections' } }
  }
  return { name: 'book', params: { bookId: node.bookId }, query: { tab: 'graph' } }
}
