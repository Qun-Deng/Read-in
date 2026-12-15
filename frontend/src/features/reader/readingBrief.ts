import { BOOK_SCOPE_OPTIONS, type BookDrawerScopeLevel } from '@/features/agent/agentApi'
import type { RelocateEvent, SelectionEvent } from './engine/EpubEngine'
import type { ReadingProgress } from './readerApi'
import type { AssistantCitation } from '@/features/assistant/assistantApi'

export type ReadingSource = Pick<AssistantCitation, 'label' | 'bookId' | 'chapterTitle' | 'spineIndex' | 'cfi' | 'excerpt'>

export type ReadingBrief =
  | { kind: 'person' | 'explain'; selection: SelectionEvent }
  | { kind: 'resume'; days: number; beforePage?: string; chapter: string }

export interface SourcePreview {
  label: string
  busy: boolean
  returnFailed?: boolean
}

export function savedScope(bookId: number): BookDrawerScopeLevel {
  try {
    const saved = sessionStorage.getItem(`readin.bookChat.scope.${bookId}`)
    return BOOK_SCOPE_OPTIONS.find(option => option.value === saved)?.value ?? 'READ_SO_FAR'
  } catch {
    return 'READ_SO_FAR'
  }
}

export function daysAway(progress: { spineIndex?: number | null; progressPercent: number | null; lastReadAt?: string | null; clientUpdatedAt?: string }, now = Date.now()): number | null {
  if (!progress.spineIndex || !progress.progressPercent || progress.progressPercent <= 0 || progress.progressPercent >= 99) return null
  const last = Date.parse(progress.lastReadAt ?? progress.clientUpdatedAt ?? '')
  const days = Math.floor((now - last) / 86_400_000)
  return Number.isFinite(days) && days >= 2 ? days : null
}

export function resumeGap(progress: ReadingProgress | null, current: RelocateEvent, now = Date.now()): number | null {
  if (!progress?.cfi || !current.cfi || progress.spineIndex !== current.spineIndex) return null
  return daysAway(progress, now)
}

export function briefPosition(brief: ReadingBrief, width: number, height: number) {
  const margin = 14
  const panel = Math.min(width - margin * 2, brief.kind === 'resume' ? 456 : 396)
  const base = { width: panel + 'px', maxHeight: Math.min(height - 28, 480) + 'px' }
  if (brief.kind === 'resume') {
    return { ...base, left: (width - panel) / 2 + 'px', bottom: '16px' }
  }
  const { x, y, width: w, height: h } = brief.selection
  const left = Math.max(margin, Math.min(width - panel - margin, x + w / 2 - panel / 2))
  const below = height - y - h > y
  const gap = Math.max(margin, Math.min(height - 200, (below ? y + h : height - y) + 12))
  return { ...base, left: left + 'px', [below ? 'top' : 'bottom']: gap + 'px',
    maxHeight: Math.min(height - gap - margin, 440) + 'px' }
}
