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

export interface PreferencePayload {
  type: ProfileFacetType
  value: string
  stance: ProfileStance
}

export function getProfile(): Promise<ReaderProfile> {
  return apiRequest({
    method: 'GET',
    url: '/profile',
  })
}

export function createPreference(payload: PreferencePayload): Promise<ProfileFacet> {
  return apiRequest({
    method: 'POST',
    url: '/profile/preferences',
    data: payload,
  })
}

export function updatePreference(
  facetId: number,
  payload: PreferencePayload,
): Promise<ProfileFacet> {
  return apiRequest({
    method: 'PUT',
    url: `/profile/preferences/${facetId}`,
    data: payload,
  })
}

export function deletePreference(facetId: number): Promise<ReaderProfile> {
  return apiRequest({
    method: 'DELETE',
    url: `/profile/preferences/${facetId}`,
  })
}

export function refreshProfile(requestId: string): Promise<ReaderProfile> {
  return apiRequest({
    method: 'POST',
    url: '/profile/refresh',
    data: { requestId },
    timeout: 45_000,
  })
}

export function profileQuery() {
  return queryOptions({
    queryKey: ['reader-profile'],
    queryFn: getProfile,
    staleTime: 30_000,
  })
}
