import { apiRequest } from '@/shared/api/http'

export type EchoStatus = 'PENDING' | 'SAVED' | 'IGNORED'
export type EchoCandidateType = 'NOTE' | 'CHUNK'
export type EchoRelationType = 'COMPLEMENT' | 'CONTRAST' | 'EXTENDS'

export interface EchoEvidence {
  noteId: number | null
  chunkId: number | null
  bookId: number
  bookTitle: string
  cfiRange: string | null
  chapterTitle: string | null
  spineIndex: number | null
  quoteText: string
  content: string | null
}

export interface CrossBookEcho {
  id: number
  status: EchoStatus
  candidateType: EchoCandidateType
  relationType: EchoRelationType
  explanation: string
  source: EchoEvidence
  candidate: EchoEvidence
  createdAt: string
  savedAt: string | null
  ignoredUntil: string | null
}

export interface EchoListParams {
  bookId?: number
  status?: EchoStatus
}

export interface ReaderLocation {
  name: 'reader'
  params: { bookId: number }
  query: Record<string, string>
}

export function listEchoes(params: EchoListParams = {}): Promise<CrossBookEcho[]> {
  return apiRequest({
    method: 'GET',
    url: '/echoes',
    params,
  })
}

export function saveEcho(echoId: number): Promise<CrossBookEcho> {
  return apiRequest({
    method: 'POST',
    url: `/echoes/${echoId}/save`,
  })
}

export function ignoreEcho(echoId: number): Promise<CrossBookEcho> {
  return apiRequest({
    method: 'POST',
    url: `/echoes/${echoId}/ignore`,
  })
}

export function readerLocation(evidence: EchoEvidence): ReaderLocation {
  const query: Record<string, string> = {}
  if (evidence.cfiRange) {
    query.cfi = evidence.cfiRange
  } else if (evidence.spineIndex !== null) {
    query.spine = String(evidence.spineIndex)
  }
  return {
    name: 'reader',
    params: { bookId: evidence.bookId },
    query,
  }
}
