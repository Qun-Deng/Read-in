import { apiRequest } from '@/shared/api/http'

export interface ReadingStats {
  totalSeconds: number
  todaySeconds: number
  totalSessions: number
  finishedBooks: number
}

export interface DailyReading {
  date: string
  totalSeconds: number
}

export interface HeatmapDay extends DailyReading {
  dayOfWeek: number
}

export const statsApi = {
  summary() {
    return apiRequest<ReadingStats>({
      method: 'GET',
      url: '/reading/stats/summary',
    })
  },

  heatmap(days: number) {
    return apiRequest<DailyReading[]>({
      method: 'GET',
      url: '/reading/stats/heatmap',
      params: { days },
    })
  },
}
