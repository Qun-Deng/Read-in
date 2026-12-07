import { apiRequest } from '@/shared/api/http'

export interface ReadingStatsSummary {
  totalSeconds: number
  todaySeconds: number
  totalSessions: number
}

export interface DailyReading {
  date: string
  totalSeconds: number
}

/** The reader's IANA zone; the backend computes "today" in it. */
export function readerTimeZone(): string | undefined {
  try {
    return Intl.DateTimeFormat().resolvedOptions().timeZone || undefined
  } catch {
    return undefined
  }
}

export function getReadingSummary(): Promise<ReadingStatsSummary> {
  return apiRequest({
    method: 'GET',
    url: '/reading/stats/summary',
    params: { tz: readerTimeZone() },
  })
}

export function getReadingHeatmap(days: number): Promise<DailyReading[]> {
  return apiRequest({
    method: 'GET',
    url: '/reading/stats/heatmap',
    params: { days, tz: readerTimeZone() },
  })
}
