import { apiRequest } from '@/shared/api/http'

export type MemoryType = 'INSIGHT' | 'QUESTION' | 'CROSS_BOOK_LINK' | 'PREFERENCE_HINT'

export interface ReaderMemory {
  id: number
  type: MemoryType
  content: string
  sourceSessionId: number | null
  bookIds: number[]
  salience: number
  lastAccessedAt: string | null
  createdAt: string
}

export const MEMORY_TYPE_LABELS: Record<MemoryType, string> = {
  INSIGHT: '阅读洞察',
  QUESTION: '延伸问题',
  CROSS_BOOK_LINK: '跨书关联',
  PREFERENCE_HINT: '偏好线索',
}

export interface ReaderMemoryBrief {
  version: number
  contentMd: string
  tokenCount: number
  userEditedAt: string | null
  updatedAt: string | null
}

export async function listMemories(): Promise<ReaderMemory[]> {
  const data = await apiRequest<ReaderMemory[]>({ method: 'GET', url: '/memories' })
  return Array.isArray(data) ? data : []
}

export function forgetMemory(memoryId: number): Promise<void> {
  return apiRequest({ method: 'DELETE', url: `/memories/${memoryId}` })
}

export function getMemoryBrief(): Promise<ReaderMemoryBrief> {
  return apiRequest({ method: 'GET', url: '/memory/brief' })
}

export function updateMemoryBrief(contentMd: string): Promise<ReaderMemoryBrief> {
  return apiRequest({
    method: 'PUT',
    url: '/memory/brief',
    data: { contentMd },
  })
}

export function refreshMemoryBrief(): Promise<ReaderMemoryBrief> {
  return apiRequest({ method: 'POST', url: '/memory/brief/refresh' })
}
