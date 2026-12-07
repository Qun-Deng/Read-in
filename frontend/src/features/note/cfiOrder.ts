/**
 * Orders EPUB CFIs by position in the book without loading epub.js.
 * A CFI is a path of integer steps (`/6/14!/4/2/1:8`); comparing the
 * start of each range step by step gives reading order. Malformed CFIs
 * sort last so they never hide valid notes.
 */
export function cfiSteps(cfi: string): number[] | null {
  const body = cfi.match(/^epubcfi\((.*)\)$/)?.[1]
  if (!body) return null
  // Range CFIs are "base,start,end"; the start of the range is base + start.
  const [base = '', start = ''] = body.split(',')
  const steps = (base + start).match(/\d+/g)
  return steps ? steps.map(Number) : null
}

export function compareCfi(a: string, b: string): number {
  const left = cfiSteps(a)
  const right = cfiSteps(b)
  if (!left || !right) return left ? -1 : right ? 1 : 0
  for (let i = 0; i < Math.min(left.length, right.length); i += 1) {
    if (left[i] !== right[i]) return left[i]! - right[i]!
  }
  return left.length - right.length
}

export interface ChapterGroup<T> {
  chapterTitle: string
  notes: T[]
}

/** Sorts notes into reading order and groups consecutive notes of the same chapter. */
export function groupByChapter<T extends { cfiRange: string; chapterTitle: string | null; id: number }>(
  notes: readonly T[],
): ChapterGroup<T>[] {
  const sorted = [...notes].sort((a, b) => compareCfi(a.cfiRange, b.cfiRange) || a.id - b.id)
  const groups: ChapterGroup<T>[] = []
  for (const note of sorted) {
    const title = note.chapterTitle || '未知章节'
    const last = groups.at(-1)
    if (last && last.chapterTitle === title) last.notes.push(note)
    else groups.push({ chapterTitle: title, notes: [note] })
  }
  return groups
}
