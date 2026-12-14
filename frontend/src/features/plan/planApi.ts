import { queryOptions } from '@tanstack/vue-query'

import { apiRequest } from '@/shared/api/http'
import { listBooks } from '@/features/book/book-api'

export async function planCandidates() {
  const [limit, first] = await Promise.all([
    apiRequest<number>({ method: 'GET', url: '/plans/book-limit' }),
    listBooks({ page: 1, size: 100 }),
  ])
  const books = new Map(first.records.map(book => [book.id, book]))
  for (let page = 2; page <= first.pages; page++) {
    const next = await listBooks({ page, size: 100 })
    for (const book of next.records) books.set(book.id, book)
  }
  return { limit, records: [...books.values()] }
}

export type PlanIntensity = 'LIGHT' | 'BALANCED' | 'INTENSE'
export type PlanProposalKind = 'INITIAL' | 'REPLAN'
export type PlanProposalStatus = 'PENDING' | 'CONFIRMED' | 'REJECTED' | 'EXPIRED'
export type PlanStatus = 'ACTIVE' | 'SUPERSEDED'
export type PlanItemStatus = 'PLANNED' | 'COMPLETED' | 'SKIPPED'
export type DiffAction = 'ADDED' | 'REMOVED' | 'MODIFIED'

export interface InitialPlanInput {
  startDate: string
  days: number
  dailyMinutes: number
  selectedBookIds: number[]
}

export interface ReplanBookAdjustment {
  bookId: number
  bookTitle: string
  plannedMinutes: number
  actualMinutes: number
  adherenceRatio: number | null
  futureDailyMinuteCap: number
}

export interface ReplanInput {
  basePlanId: number
  basePlanVersion: number
  evaluationDate: string
  rescheduleFromDate: string
  trigger: 'MANUAL' | 'SCHEDULED'
  preservedItemCount: number
  adherenceRatio: number
  missedPlanDays: number
  adjustments: ReplanBookAdjustment[]
  dedupKey: string
}

export type PlanProposalInput = InitialPlanInput | ReplanInput

export interface PlanDraftItem {
  bookId: number
  bookTitle: string
  scheduledDate: string
  startSpineIndex: number
  startChunkIndex: number
  endSpineIndex: number
  endChunkIndex: number
  plannedMinutes: number
  position: number
  startChapterTitle?: string | null
  endChapterTitle?: string | null
}

export interface PlanDraftDiffChange {
  action: DiffAction
  before: PlanDraftItem | null
  after: PlanDraftItem | null
}

export interface PlanDraftDiff {
  basePlanId: number
  basePlanVersion: number
  preservedPastItemCount: number
  addedItemCount: number
  removedItemCount: number
  modifiedItemCount: number
  preservedPastItems: PlanDraftItem[]
  changes: PlanDraftDiffChange[]
}

export interface PlanDraft {
  startDate: string
  endDate: string
  dailyMinutes: number
  estimatedCharsPerMinute: number
  estimated: boolean
  overCapacity: boolean
  intensity: PlanIntensity
  rankedBookIds: number[]
  items: PlanDraftItem[]
  diff: PlanDraftDiff | null
}

export interface PlanProposal {
  id: number
  requestId: string
  kind: PlanProposalKind
  status: PlanProposalStatus
  basePlanId: number | null
  basePlanVersion: number | null
  input: PlanProposalInput
  draft: PlanDraft
  explanation: string | null
  expiresAt: string
  confirmedAt: string | null
  createdAt: string
}

export interface PlanItem {
  id: number
  bookId: number | null
  bookTitle: string | null
  scheduledDate: string
  startSpineIndex: number
  startChunkIndex: number
  endSpineIndex: number
  endChunkIndex: number
  plannedMinutes: number
  position: number
  status: PlanItemStatus
  startChapterTitle?: string | null
  endChapterTitle?: string | null
}

export interface ReadingPlan {
  id: number
  version: number
  status: PlanStatus
  startDate: string
  endDate: string
  dailyMinutes: number
  sourceProposalId: number
  createdAt: string
  updatedAt: string
  items: PlanItem[]
}

export interface CreateInitialProposalPayload {
  requestId: string
  startDate: string
  days: number
  dailyMinutes: number
  selectedBookIds: number[]
}

export function getActivePlan(): Promise<ReadingPlan | null> {
  return apiRequest({
    method: 'GET',
    url: '/plans/active',
  })
}

export function getPlan(planId: number): Promise<ReadingPlan> {
  return apiRequest({
    method: 'GET',
    url: `/plans/${planId}`,
  })
}

export function createInitialPlanProposal(
  payload: CreateInitialProposalPayload,
): Promise<PlanProposal> {
  return apiRequest({
    method: 'POST',
    url: '/plans/proposals',
    data: payload,
    timeout: 60_000,
  })
}

export function getPlanProposal(proposalId: number): Promise<PlanProposal> {
  return apiRequest({
    method: 'GET',
    url: `/plans/proposals/${proposalId}`,
  })
}

export function confirmPlanProposal(proposalId: number): Promise<ReadingPlan> {
  return apiRequest({
    method: 'POST',
    url: `/plans/proposals/${proposalId}/confirm`,
    timeout: 30_000,
  })
}

export function rejectPlanProposal(proposalId: number): Promise<PlanProposal> {
  return apiRequest({
    method: 'POST',
    url: `/plans/proposals/${proposalId}/reject`,
  })
}

export function createReplanProposal(requestId: string): Promise<PlanProposal> {
  return apiRequest({
    method: 'POST',
    url: '/plans/replan-proposals',
    data: { requestId },
    timeout: 75_000,
  })
}

export function updatePlanItem(itemId: number, status: PlanItemStatus): Promise<PlanItem> {
  return apiRequest({
    method: 'PATCH',
    url: `/plan-items/${itemId}`,
    data: { status },
  })
}

export function activePlanQuery() {
  return queryOptions({
    queryKey: ['active-reading-plan'],
    queryFn: getActivePlan,
    staleTime: 0,
  })
}
