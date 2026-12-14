import { describe, expect, it } from 'vitest'
import { briefPosition, resumeGap } from './readingBrief'

const now = Date.parse('2026-12-14T12:00:00Z')
const current = { cfi: 'page', percentage: 44, spineIndex: 3, chapterTitle: '第三章' }
const progress = { cfi: 'page', progressPercent: 44, spineIndex: 3, clientUpdatedAt: '2026-12-06T12:00:00Z' }

describe('resume timing', () => {
  it('uses the latest activity and only suggests a recap after two full days', () => {
    expect(resumeGap(progress, current, now)).toBe(8)
    expect(resumeGap({ ...progress, lastReadAt: '2026-12-12T12:00:00Z' }, current, now)).toBe(2)
    expect(resumeGap({ ...progress, lastReadAt: '2026-12-12T12:00:01Z' }, current, now)).toBeNull()
  })

  it('avoids first reads, complete books, invalid dates and unreliable restores', () => {
    expect(resumeGap(null, current, now)).toBeNull()
    for (const override of [{ progressPercent: 0 }, { progressPercent: 99 }, { cfi: '' },
      { spineIndex: 4 }, { lastReadAt: 'bad' }, { lastReadAt: '2027-01-01' }]) {
      expect(resumeGap({ ...progress, ...override }, current, now)).toBeNull()
    }
  })

  it('centers the recap after resizing a desktop window', () => {
    const recap = { kind: 'resume' as const, days: 3, chapter: '第二章' }
    expect(briefPosition(recap, 1280, 720)).toMatchObject({ left: '412px', width: '456px', bottom: '16px' })
    expect(briefPosition(recap, 1024, 480)).toMatchObject({ left: '284px', maxHeight: '452px' })
  })
})
