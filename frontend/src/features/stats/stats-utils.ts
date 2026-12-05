import type { DailyReading, HeatmapDay } from './stats-api'

export type HeatmapCell = HeatmapDay | null

export function fillHeatmap(
  entries: DailyReading[],
  days: number,
  today = new Date(),
): HeatmapDay[] {
  const byDate = new Map(entries.map((entry) => [entry.date, entry.totalSeconds]))
  const result: HeatmapDay[] = []
  for (let offset = days - 1; offset >= 0; offset -= 1) {
    const date = new Date(today.getFullYear(), today.getMonth(), today.getDate() - offset)
    const key = localDateKey(date)
    result.push({
      date: key,
      totalSeconds: byDate.get(key) ?? 0,
      dayOfWeek: date.getDay(),
    })
  }
  return result
}

export function heatmapCells(days: HeatmapDay[]): HeatmapCell[] {
  const leading = days[0]?.dayOfWeek ?? 0
  return [
    ...Array.from({ length: leading }, () => null),
    ...days,
  ]
}

export function heatLevel(seconds: number): number {
  if (seconds <= 0) return 0
  if (seconds < 10 * 60) return 1
  if (seconds < 30 * 60) return 2
  if (seconds < 60 * 60) return 3
  return 4
}

export function formatDuration(seconds: number): string {
  if (seconds < 60) {
    return `${seconds} 秒`
  }
  const minutes = Math.floor(seconds / 60)
  if (minutes < 60) {
    return `${minutes} 分钟`
  }
  const hours = Math.floor(minutes / 60)
  const remainder = minutes % 60
  return remainder ? `${hours} 小时 ${remainder} 分钟` : `${hours} 小时`
}

function localDateKey(date: Date): string {
  const year = date.getFullYear()
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const day = String(date.getDate()).padStart(2, '0')
  return `${year}-${month}-${day}`
}
