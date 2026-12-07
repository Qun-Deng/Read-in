import { describe, expect, it, vi } from 'vitest'

import { EpubEngine } from './EpubEngine'

function engineWithAnnotations(highlight: (...args: unknown[]) => void) {
  const annotations = { highlight: vi.fn(highlight), remove: vi.fn() }
  const engine = new EpubEngine()
  Object.assign(engine, { rendition: { annotations } })
  return { engine, annotations }
}

describe('EpubEngine.addHighlight', () => {
  it('draws a highlight with a color class', () => {
    const { engine, annotations } = engineWithAnnotations(() => undefined)

    expect(engine.addHighlight('epubcfi(/6/2!/4/4,/1:0,/1:5)', 'GREEN')).toBe(true)

    expect(annotations.highlight).toHaveBeenCalledWith(
      'epubcfi(/6/2!/4/4,/1:0,/1:5)',
      { color: 'GREEN' },
      expect.any(Function),
      'readin-highlight-green',
      expect.objectContaining({ fill: expect.any(String) }),
    )
  })

  it('skips a highlight whose CFI no longer resolves instead of throwing', () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined)
    const { engine, annotations } = engineWithAnnotations(() => {
      throw new DOMException('There is no child at offset 2.', 'IndexSizeError')
    })

    expect(engine.addHighlight('epubcfi(/6/2!/4/8,/1:0,/1:99)', 'RED')).toBe(false)

    expect(annotations.remove).toHaveBeenCalledWith('epubcfi(/6/2!/4/8,/1:0,/1:99)', 'highlight')
    expect(warn).toHaveBeenCalled()
    annotations.remove.mockClear()
    engine.removeHighlight('epubcfi(/6/2!/4/8,/1:0,/1:99)')
    expect(annotations.remove).not.toHaveBeenCalled()
    warn.mockRestore()
  })
})
