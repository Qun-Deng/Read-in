import { describe, expect, it } from 'vitest'

import { formatReadingRange, type ScheduleEntry } from './planView'

function entry(overrides: Partial<ScheduleEntry> = {}): ScheduleEntry {
  return {
    bookId: 39,
    bookTitle: '超时空辉夜姬',
    scheduledDate: '2026-12-12',
    startSpineIndex: 13,
    startChunkIndex: 146,
    endSpineIndex: 13,
    endChunkIndex: 166,
    plannedMinutes: 20,
    position: 1,
    ...overrides,
  }
}

describe('formatReadingRange', () => {
  it('shows the actual chapter title instead of treating spineIndex as a chapter number', () => {
    const label = formatReadingRange(entry({
      startSpineIndex: 13,
      endSpineIndex: 13,
      startChapterTitle: '第五章',
      endChapterTitle: '第五章',
    }))

    expect(label).toBe('第五章 · 片段 147-167')
    expect(label).not.toContain('第 13 章')
  })

  it('formats a multi-chapter span using both chapter titles', () => {
    const label = formatReadingRange(entry({
      startSpineIndex: 13,
      endSpineIndex: 15,
      startChunkIndex: 186,
      endChunkIndex: 206,
      startChapterTitle: '第五章',
      endChapterTitle: '续・终章',
    }))

    expect(label).toBe('第五章 至 续・终章 · 片段 187-207')
  })

  it('omits chapter text instead of inventing a chapter number when no valid title exists', () => {
    expect(formatReadingRange(entry({ startChapterTitle: null, endChapterTitle: null })))
      .toBe('片段 147-167')
    expect(formatReadingRange(entry({ startChapterTitle: 'Unnamed chapter', endChapterTitle: 'Unnamed chapter' })))
      .toBe('片段 147-167')
    expect(formatReadingRange(entry({ startChapterTitle: '超时空辉夜姬', endChapterTitle: '超时空辉夜姬' })))
      .toBe('片段 147-167')
  })

  it('formats single-chunk entries without a redundant range', () => {
    expect(formatReadingRange(entry({
      startChunkIndex: 7,
      endChunkIndex: 7,
      startChapterTitle: '序章',
      endChapterTitle: '序章',
    }))).toBe('序章 · 片段 8')

    expect(formatReadingRange(entry({
      startChunkIndex: 7,
      endChunkIndex: 7,
      startChapterTitle: null,
      endChapterTitle: null,
    }))).toBe('片段 8')
  })
})
