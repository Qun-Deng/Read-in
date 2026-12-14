import type {
  PlanDraft,
  PlanIntensity,
  PlanItem,
  PlanItemStatus,
  PlanProposalStatus,
  ReadingPlan,
} from './planApi'
import { ApiError } from '@/shared/api/api-error'

export const PLAN_STATUS_LABELS: Record<PlanItemStatus, string> = {
  PLANNED: '待阅读',
  COMPLETED: '已完成',
  SKIPPED: '已跳过',
}

export const INTENSITY_LABELS: Record<PlanIntensity, string> = {
  LIGHT: '轻量',
  BALANCED: '平衡',
  INTENSE: '紧凑',
}

export const PROPOSAL_STATUS_LABELS: Record<PlanProposalStatus, string> = {
  PENDING: '待确认',
  CONFIRMED: '已启用',
  REJECTED: '已拒绝',
  EXPIRED: '已过期',
}

export interface ScheduleEntry {
  id?: number
  bookId: number | null
  bookTitle: string
  scheduledDate: string
  startSpineIndex: number
  startChunkIndex: number
  endSpineIndex: number
  endChunkIndex: number
  plannedMinutes: number
  position: number
  status?: PlanItemStatus
  startChapterTitle?: string | null
  endChapterTitle?: string | null
}

export interface ScheduleDay {
  date: string
  label: string
  totalMinutes: number
  entries: ScheduleEntry[]
}

export interface InitialPlanFormValue {
  startDate: string
  days: number
  dailyMinutes: number
  selectedBookIds: number[]
}

export function parsePlanDate(value: string): Date {
  const [year, month, day] = value.split('-').map(Number)
  return new Date(year, month - 1, day)
}

export function localIsoDate(date: Date): string {
  const year = date.getFullYear()
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const day = String(date.getDate()).padStart(2, '0')
  return `${year}-${month}-${day}`
}

export function formatPlanDate(value: string): string {
  return new Intl.DateTimeFormat('zh-CN', {
    month: 'numeric',
    day: 'numeric',
  }).format(parsePlanDate(value))
}

export function formatPlanDay(value: string): string {
  const date = parsePlanDate(value)
  const monthDay = new Intl.DateTimeFormat('zh-CN', {
    month: 'numeric',
    day: 'numeric',
    weekday: undefined,
  }).format(date)
  const weekday = new Intl.DateTimeFormat('zh-CN', {
    weekday: 'short',
  }).format(date)
  return `${monthDay} · ${weekday}`
}

export function formatPlanRange(startDate: string, endDate: string): string {
  return `${formatPlanDate(startDate)} 至 ${formatPlanDate(endDate)}`
}

function normalizeChapterTitle(
  title: string | null | undefined,
  bookTitle?: string,
): string | null {
  const trimmed = title?.trim()
  if (!trimmed) return null
  if (/^unnamed chapter$/i.test(trimmed)) return null
  if (bookTitle && trimmed === bookTitle.trim()) return null
  return trimmed
}

export function formatReadingRange(entry: ScheduleEntry): string {
  const chunkStart = entry.startChunkIndex + 1
  const chunkEnd = entry.endChunkIndex + 1
  const chunks = chunkStart === chunkEnd
    ? `片段 ${chunkStart}`
    : `片段 ${chunkStart}-${chunkEnd}`

  const startTitle = normalizeChapterTitle(entry.startChapterTitle, entry.bookTitle)
  const endTitle = normalizeChapterTitle(entry.endChapterTitle, entry.bookTitle)

  if (startTitle && endTitle) {
    const chapter = startTitle === endTitle ? startTitle : `${startTitle} 至 ${endTitle}`
    return `${chapter} · ${chunks}`
  }
  if (startTitle) {
    return `${startTitle} · ${chunks}`
  }
  if (endTitle) {
    return `${endTitle} · ${chunks}`
  }
  return chunks
}

export function entriesFromPlan(plan: ReadingPlan): ScheduleEntry[] {
  return plan.items.map(item => ({
    id: item.id,
    bookId: item.bookId,
    bookTitle: item.bookTitle || '已删除书籍',
    scheduledDate: item.scheduledDate,
    startSpineIndex: item.startSpineIndex,
    startChunkIndex: item.startChunkIndex,
    endSpineIndex: item.endSpineIndex,
    endChunkIndex: item.endChunkIndex,
    plannedMinutes: item.plannedMinutes,
    position: item.position,
    status: item.status,
    startChapterTitle: item.startChapterTitle ?? null,
    endChapterTitle: item.endChapterTitle ?? null,
  }))
}

export function entriesFromDraft(draft: PlanDraft): ScheduleEntry[] {
  return draft.items.map(item => ({
    bookId: item.bookId,
    bookTitle: item.bookTitle,
    scheduledDate: item.scheduledDate,
    startSpineIndex: item.startSpineIndex,
    startChunkIndex: item.startChunkIndex,
    endSpineIndex: item.endSpineIndex,
    endChunkIndex: item.endChunkIndex,
    plannedMinutes: item.plannedMinutes,
    position: item.position,
    startChapterTitle: item.startChapterTitle ?? null,
    endChapterTitle: item.endChapterTitle ?? null,
  }))
}

export function groupScheduleEntries(entries: ScheduleEntry[]): ScheduleDay[] {
  const groups = new Map<string, ScheduleEntry[]>()
  entries.forEach((entry) => {
    const current = groups.get(entry.scheduledDate) ?? []
    current.push(entry)
    groups.set(entry.scheduledDate, current)
  })
  return [...groups.entries()]
    .sort(([left], [right]) => left.localeCompare(right))
    .map(([date, dayEntries]) => ({
      date,
      label: formatPlanDay(date),
      totalMinutes: dayEntries.reduce((sum, entry) => sum + entry.plannedMinutes, 0),
      entries: dayEntries.toSorted((left, right) => left.position - right.position),
    }))
}

export function planErrorMessage(cause: unknown, bookTitles: string[] = []): string {
  if (!(cause instanceof ApiError)) return '计划暂时无法加载'
  if (cause.code === 0) return '网络连接中断，请稍后重试'
  if (cause.code === 503) return '计划服务尚未配置完成'
  if (cause.code === 504) return '计划生成超时，请重试'
  const message = cause.message.toLowerCase()
  if (message.includes('active plan already exists')) return '已有进行中的阅读计划'
  if (message.includes('no active reading plan')) return '当前没有进行中的阅读计划'
  if (message.includes('no future dates to replan')) return '当前计划没有可调整的未来日期'
  if (message.includes('adherence does not require replanning')) return '当前阅读进度不需要调整计划'
  if (message.includes('no completed plan days')) return '还没有可评估的计划日'
  if (message.includes('plan draft contains an invalid item')) {
    return '计划生成失败：书籍章节数据不完整，请稍后重试'
  }
  if (message.includes('no eligible reading or selected unread')) return '没有可用于计划的已解析书目'
  if (message.includes('selected books are unavailable')) {
    const names = bookTitles.map(title => title.trim()).filter(Boolean).slice(0, 3)
      .map(title => `《${title}》`).join('、')
    return names ? `所选书籍不能用于本次计划：${names}` : '所选书籍不能用于本次计划'
  }
  if (message.includes('no eligible parsed books')) return '没有可用于计划的已解析书目'
  if (message.includes('deleted book')) return '计划包含已删除的书籍，暂时无法调整'
  if (message.includes('did not produce any future changes')) return '本次评估没有产生需要确认的调整'
  if (message.includes('base plan version is no longer active')) return '基础计划版本已变化，请重新评估'
  if (message.includes('plan proposal is no longer pending')) return '提案已失效，请查看最新状态'
  return cause.userMessage || '计划操作失败'
}

export function replacePlanItem(plan: ReadingPlan, item: PlanItem): ReadingPlan {
  return {
    ...plan,
    items: plan.items.map(current => current.id === item.id ? item : current),
    updatedAt: new Date().toISOString(),
  }
}
