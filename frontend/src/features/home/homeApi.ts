import { apiRequest } from '@/shared/api/http'
import type { HighlightColor } from '@/features/reader/engine/EpubEngine'
import { readerTimeZone } from '@/features/stats/statsApi'
import type { ParseJobStatus } from '@/features/book/types'

export interface ContinueBook {
  bookId: number
  title: string
  author: string | null
  status: 'UNREAD' | 'READING' | 'FINISHED'
  /** null when the book has never been opened. */
  progressPercent: number | null
  lastReadAt: string | null
  spineIndex?: number | null
  chapterTitle?: string | null
  parseStatus?: ParseJobStatus | null
}

export interface ReadingRhythm {
  todaySeconds: number
  weekSeconds: number
  activeDaysThisWeek: number
  streakDays: number
}

export interface HomeNote {
  id: number
  bookId: number
  bookTitle: string
  chapterTitle: string | null
  quoteText: string
  noteContent: string | null
  cfiRange: string
  color: HighlightColor
  createdAt: string
}

export interface HomeReflection {
  id: number
  bookId: number
  bookTitle: string
  spineIndex: number | null
  chapterTitle: string | null
  content: string
  createdAt: string
}

export interface HomeSummary {
  lastFinished?: { bookId: number; title: string } | null
  latestPair?: { sourceTitle: string; targetTitle: string } | null
  continueReading: ContinueBook[]
  rhythm: ReadingRhythm
  counts: { books: number; notes: number; reflections: number; concepts: number; links: number }
  recentNotes: HomeNote[]
  latestReflection: HomeReflection | null
  topConcepts: { id: number; name: string; books: number; mentions: number }[]
  linksThisWeek: number
}

export function getHome(): Promise<HomeSummary> {
  const tz = readerTimeZone()
  return apiRequest({ method: 'GET', url: '/home', params: tz ? { tz } : {} })
}

/** "1 小时 5 分" / "25 分" / "0 分"; seconds under a minute round down. */
export function formatMinutes(seconds: number): string {
  const minutes = Math.floor(seconds / 60)
  if (minutes < 60) return `${minutes} 分`
  const hours = Math.floor(minutes / 60)
  const rest = minutes % 60
  return rest ? `${hours} 小时 ${rest} 分` : `${hours} 小时`
}

const WEEKDAYS = ['日', '一', '二', '三', '四', '五', '六']

export function todayLine(now = new Date()): string {
  return `${now.getMonth() + 1} 月 ${now.getDate()} 日 · 星期${WEEKDAYS[now.getDay()]}`
}
