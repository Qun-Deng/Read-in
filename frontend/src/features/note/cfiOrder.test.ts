import { describe, expect, it } from 'vitest'

import { cfiSteps, compareCfi, groupByChapter } from './cfiOrder'

describe('cfiOrder', () => {
  it('reads the start of range and point CFIs', () => {
    expect(cfiSteps('epubcfi(/6/14!/4/2,/1:0,/1:24)')).toEqual([6, 14, 4, 2, 1, 0])
    expect(cfiSteps('epubcfi(/6/4!/4/2/1:8)')).toEqual([6, 4, 4, 2, 1, 8])
    expect(cfiSteps('nonsense')).toBeNull()
  })

  it('orders by spine, then path, then character offset', () => {
    const cfis = [
      'epubcfi(/6/14!/4/2,/1:30,/1:40)',
      'epubcfi(/6/4!/4/10,/1:0,/1:5)',
      'epubcfi(/6/14!/4/2,/1:3,/1:9)',
      'epubcfi(/6/4!/4/2,/1:0,/1:5)',
      'bad',
    ]
    expect([...cfis].sort(compareCfi)).toEqual([
      'epubcfi(/6/4!/4/2,/1:0,/1:5)',
      'epubcfi(/6/4!/4/10,/1:0,/1:5)',
      'epubcfi(/6/14!/4/2,/1:3,/1:9)',
      'epubcfi(/6/14!/4/2,/1:30,/1:40)',
      'bad',
    ])
  })

  it('groups consecutive notes by chapter in reading order', () => {
    const groups = groupByChapter([
      { id: 3, cfiRange: 'epubcfi(/6/8!/4/2,/1:0,/1:5)', chapterTitle: '第二章' },
      { id: 1, cfiRange: 'epubcfi(/6/4!/4/2,/1:0,/1:5)', chapterTitle: '第一章' },
      { id: 2, cfiRange: 'epubcfi(/6/4!/4/6,/1:0,/1:5)', chapterTitle: '第一章' },
      { id: 4, cfiRange: 'epubcfi(/6/10!/4/2,/1:0,/1:5)', chapterTitle: null },
    ])
    expect(groups.map((g) => [g.chapterTitle, g.notes.map((n) => n.id)])).toEqual([
      ['第一章', [1, 2]],
      ['第二章', [3]],
      ['未知章节', [4]],
    ])
  })
})
