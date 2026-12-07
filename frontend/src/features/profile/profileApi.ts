import { queryOptions } from '@tanstack/vue-query'

import { apiRequest } from '@/shared/api/http'

export type ProfileFacetType =
  | 'TOPIC'
  | 'GENRE'
  | 'AUTHOR'
  | 'LANGUAGE'
  | 'GOAL'
  | 'READING_WINDOW'
  | 'SESSION_LENGTH'
  | 'ENGAGEMENT'
  | 'REFLECTION_STYLE'

export type ProfileStance = 'LIKE' | 'DISLIKE' | 'NEUTRAL'
export type ProfileFacetOrigin = 'EXPLICIT' | 'INFERRED'
export type ProfileFacetStatus = 'ACTIVE' | 'RETIRED'
export type ProfileEvidenceType = 'READING_SESSION' | 'BOOK' | 'NOTE' | 'SAVED_ECHO'

export interface ProfileEvidence {
  type: ProfileEvidenceType
  sourceId: number
  bookId: number | null
  label: string
}

export interface ProfileFacet {
  id: number
  type: ProfileFacetType
  value: string
  stance: ProfileStance
  origin: ProfileFacetOrigin
  confidence: number | null
  statement: string | null
  status: ProfileFacetStatus
  evidence: ProfileEvidence[]
  lastObservedAt: string | null
  createdAt: string
  updatedAt: string
}

export interface ReaderProfile {
  version: number
  explicitPreferences: ProfileFacet[]
  inferredFacets: ProfileFacet[]
  updatedAt: string | null
}

export function getProfile(): Promise<ReaderProfile> {
  return apiRequest({
    method: 'GET',
    url: '/profile',
  })
}

export function profileQuery() {
  return queryOptions({
    queryKey: ['reader-profile'],
    queryFn: getProfile,
    staleTime: 30_000,
  })
}
