import type { DailyReading } from './statsApi'

export interface HeatmapCell {
  date: string
  totalSeconds: number
  level: number
}

export const HEATMAP_COLORS = ['#EBE8E1', '#C8C3B8', '#8C877C', '#4D4A44', '#1A1918']

export function formatReadingDuration(seconds: number): string {
  const safeSeconds = Math.max(0, Math.floor(seconds || 0))
  const minutes = Math.floor(safeSeconds / 60)
  if (minutes < 60) return `${minutes} 分钟`
  const hours = Math.floor(minutes / 60)
  const remainder = minutes % 60
  return remainder === 0 ? `${hours} 小时` : `${hours} 小时 ${remainder} 分钟`
}

export function buildHeatmap(
  data: DailyReading[],
  days: number,
  endDate = new Date(),
): HeatmapCell[] {
  const totals = new Map(data.map((item) => [item.date, Number(item.totalSeconds) || 0]))
  const end = startOfDay(endDate)
  const start = new Date(end)
  start.setDate(end.getDate() - days + 1)
  return Array.from({ length: days }, (_, index) => {
    const date = new Date(start)
    date.setDate(start.getDate() + index)
    const key = localIsoDate(date)
    const totalSeconds = totals.get(key) ?? 0
    return {
      date: key,
      totalSeconds,
      level: heatLevel(totalSeconds),
    }
  })
}

export function heatmapLeadingBlanks(cells: HeatmapCell[]): number {
  if (cells.length === 0) return 0
  const first = new Date(`${cells[0]!.date}T00:00:00`)
  return (first.getDay() + 6) % 7
}

export function heatLevel(totalSeconds: number): number {
  if (totalSeconds <= 0) return 0
  if (totalSeconds < 10 * 60) return 1
  if (totalSeconds < 30 * 60) return 2
  if (totalSeconds < 60 * 60) return 3
  return 4
}

function startOfDay(value: Date): Date {
  return new Date(value.getFullYear(), value.getMonth(), value.getDate())
}

function localIsoDate(value: Date): string {
  const year = value.getFullYear()
  const month = String(value.getMonth() + 1).padStart(2, '0')
  const day = String(value.getDate()).padStart(2, '0')
  return `${year}-${month}-${day}`
}
