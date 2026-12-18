import { apiRequest } from '@/shared/api/http'
import { confirmAgentProposal } from '@/features/agent/agentApi'
import type { PageResult } from '@/shared/types/api'

export interface Reflection {
  id: number
  bookId: number
  bookTitle: string
  /** Reader spine index (1-based) of the chapter; null for a whole-book reflection. */
  spineIndex: number | null
  chapterTitle: string | null
  content: string
  createdAt: string
  updatedAt: string
}

export interface CreateReflectionPayload {
  spineIndex: number | null
  chapterTitle?: string | null
  content: string
}

export const REFLECTION_MAX_LENGTH = 10_000

export interface ReflectionSource {
  label: string
  type: 'PASSAGE' | 'NOTE' | 'REFLECTION'
  refId: number
  bookId: number
  bookTitle: string
  cfi?: string | null
  spineIndex?: number | null
  chapterTitle?: string | null
  excerpt?: string | null
}

export function getSources(id: number): Promise<Partial<ReflectionSource>[]> {
  return apiRequest({ method: 'GET', url: '/reflections/' + id + '/sources' })
}

export function fromAnswer(bookId: number, requestId: string, saveId: string, content: string): Promise<Reflection> {
  return apiRequest({ method: 'POST', url: '/books/' + bookId + '/reflections/from-answer', data: { requestId, saveId, content } })
}

export async function confirmEdited(requestId: string, actionIndex: number, payload: Record<string, unknown>, editedContent: string) {
  const result = await confirmAgentProposal('DRAFT_REFLECTION', payload, requestId, actionIndex, editedContent)
  if (result.resourceId == null) throw new Error('缺少札记回执')
  return { resourceId: result.resourceId, message: result.message }
}

export function createReflection(bookId: number, payload: CreateReflectionPayload): Promise<Reflection> {
  return apiRequest({ method: 'POST', url: `/books/${bookId}/reflections`, data: payload })
}

export function listReflections(params: { bookId?: number; page: number; size: number }): Promise<PageResult<Reflection>> {
  return apiRequest({ method: 'GET', url: '/reflections', params })
}

export function updateReflection(id: number, content: string): Promise<Reflection> {
  return apiRequest({ method: 'PATCH', url: `/reflections/${id}`, data: { content } })
}

export function deleteReflection(id: number): Promise<void> {
  return apiRequest({ method: 'DELETE', url: `/reflections/${id}` })
}

export function reflectionScope(reflection: Pick<Reflection, 'spineIndex' | 'chapterTitle'>): string {
  if (reflection.spineIndex === null) return '全书'
  return reflection.chapterTitle || `第 ${reflection.spineIndex} 节`
}
