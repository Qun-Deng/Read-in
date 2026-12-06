import { queryOptions } from '@tanstack/vue-query'

import { apiRequest } from '@/shared/api/http'
import type { DailyReading } from '@/features/stats/statsApi'

export type Period = 'DAY' | 'WEEK'

export interface ReviewPeriod {
  period: Period
  date: string
}

export interface ReadingPatterns {
  startDate: string
  endDate: string
  totalSeconds: number
  totalSessions: number
  activeDays: number
  daily: DailyReading[]
  books: { bookId: number; title: string; totalSeconds: number }[]
  hours: { hour: number; totalSeconds: number }[]
}

export interface ReadingReview {
  patterns: ReadingPatterns
  reflection: string | null
}

export function patternsQuery({ period, date }: ReviewPeriod) {
  return queryOptions({
    queryKey: ['reading-patterns', period, date],
    staleTime: 0,
    queryFn: ({ signal }) => apiRequest<ReadingPatterns>({
      method: 'GET',
      url: '/reading/stats/patterns',
      params: { period, date },
      signal,
    }),
  })
}

export function generateReview({ period, date }: ReviewPeriod): Promise<ReadingReview> {
  return apiRequest({
    method: 'POST',
    url: '/reading/reviews',
    data: { period, date },
    timeout: 40_000,
  })
}
