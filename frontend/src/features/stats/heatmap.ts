import type { DailyReading } from './statsApi'

export interface HeatmapCell {
  date: string
  totalSeconds: number
  level: number
}

export interface HeatmapMonthLabel {
  weekIndex: number
  label: string
}

export interface HeatmapWeek {
  days: Array<HeatmapCell | null>
}

export interface HeatmapModel {
  cells: HeatmapCell[]
  weeks: HeatmapWeek[]
  monthLabels: HeatmapMonthLabel[]
}

export interface ReadingMetrics {
  activeDays: number
  yearTotalSeconds: number
  averageSeconds: number
  currentStreak: number
  longestStreak: number
}

export const HEATMAP_COLORS = ['#EBE8E1', '#D2CEC5', '#9B968B', '#59554E', '#1A1918']
export const WEEKDAY_LABELS = ['一', '', '三', '', '五', '', '']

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
): HeatmapModel {
  const totals = new Map(data.map((item) => [item.date, Number(item.totalSeconds) || 0]))
  const end = startOfDay(endDate)
  const start = new Date(end)
  start.setDate(end.getDate() - days + 1)
  const cells = Array.from({ length: days }, (_, index) => {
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

  const leading = (start.getDay() + 6) % 7
  const weekCount = Math.ceil((leading + days) / 7)
  const weeks = Array.from({ length: weekCount }, (_, weekIndex) => ({
    days: Array.from({ length: 7 }, (_, weekday) => {
      const offset = weekIndex * 7 + weekday - leading
      return offset >= 0 && offset < cells.length ? cells[offset]! : null
    }),
  }))

  const rawLabels: HeatmapMonthLabel[] = []
  const firstMonth = monthKey(start)
  rawLabels.push({ weekIndex: 0, label: monthLabel(start) })
  for (let index = 1; index < cells.length; index += 1) {
    const cell = cells[index]!
    if (cell.date.endsWith('-01')) {
      const date = parseLocalDate(cell.date)
      if (monthKey(date) !== firstMonth || index > 0) {
        rawLabels.push({
          weekIndex: Math.floor((leading + index) / 7),
          label: monthLabel(date),
        })
      }
    }
  }

  const monthLabels: HeatmapMonthLabel[] = []
  for (const label of rawLabels) {
    const previous = monthLabels.at(-1)
    if (previous && label.weekIndex - previous.weekIndex < 3) {
      monthLabels.pop()
    }
    monthLabels.push(label)
  }

  return { cells, weeks, monthLabels }
}

export function heatLevel(totalSeconds: number): number {
  if (totalSeconds <= 0) return 0
  if (totalSeconds < 10 * 60) return 1
  if (totalSeconds < 30 * 60) return 2
  if (totalSeconds < 60 * 60) return 3
  return 4
}

export function calculateReadingMetrics(
  cells: HeatmapCell[],
  today = cells.at(-1)?.date,
): ReadingMetrics {
  const activeDays = cells.filter((cell) => cell.totalSeconds > 0).length
  const yearTotalSeconds = cells.reduce((total, cell) => total + cell.totalSeconds, 0)

  let longestStreak = 0
  let runningStreak = 0
  for (const cell of cells) {
    if (cell.totalSeconds > 0) {
      runningStreak += 1
      longestStreak = Math.max(longestStreak, runningStreak)
    } else {
      runningStreak = 0
    }
  }

  const activeDates = new Set(cells.filter((cell) => cell.totalSeconds > 0).map((cell) => cell.date))
  let currentStreak = 0
  if (today) {
    const cursor = parseLocalDate(today)
    while (activeDates.has(localIsoDate(cursor))) {
      currentStreak += 1
      cursor.setDate(cursor.getDate() - 1)
    }
  }

  return {
    activeDays,
    yearTotalSeconds,
    averageSeconds: activeDays > 0 ? Math.round(yearTotalSeconds / activeDays) : 0,
    currentStreak,
    longestStreak,
  }
}

export function formatHeatmapRange(cells: HeatmapCell[]): string {
  const first = cells[0]?.date
  const last = cells.at(-1)?.date
  if (!first || !last) return ''
  return `${first.slice(0, 7).replace('-', '.')} — ${last.slice(0, 7).replace('-', '.')}`
}

function startOfDay(value: Date): Date {
  return new Date(value.getFullYear(), value.getMonth(), value.getDate())
}

export function localIsoDate(value: Date): string {
  const year = value.getFullYear()
  const month = String(value.getMonth() + 1).padStart(2, '0')
  const day = String(value.getDate()).padStart(2, '0')
  return `${year}-${month}-${day}`
}

export function parseLocalDate(value: string): Date {
  return new Date(`${value}T00:00:00`)
}

function monthKey(date: Date): string {
  return `${date.getFullYear()}-${date.getMonth()}`
}

function monthLabel(date: Date): string {
  return `${date.getMonth() + 1}月`
}
