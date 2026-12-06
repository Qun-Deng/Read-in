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

export function getReadingSummary(): Promise<ReadingStatsSummary> {
  return apiRequest({
    method: 'GET',
    url: '/reading/stats/summary',
  })
}

export function getReadingHeatmap(days: number): Promise<DailyReading[]> {
  return apiRequest({
    method: 'GET',
    url: '/reading/stats/heatmap',
    params: { days },
  })
}
