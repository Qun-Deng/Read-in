import { beforeEach, describe, expect, it, vi } from 'vitest'

const epubFactory = vi.fn()
const loadCachedLocations = vi.fn<() => Promise<string | null>>()
const saveCachedLocations = vi.fn<() => Promise<void>>()

vi.mock('epubjs', () => ({
  default: (...args: unknown[]) => epubFactory(...args),
}))

vi.mock('./locationsCache', () => ({
  loadCachedLocations: (...args: unknown[]) => loadCachedLocations(...(args as [])),
  saveCachedLocations: (...args: unknown[]) => saveCachedLocations(...(args as [])),
}))

import { EpubEngine } from './EpubEngine'

function engineWithAnnotations(highlight: (...args: unknown[]) => void) {
  const annotations = { highlight: vi.fn(highlight), remove: vi.fn() }
  const engine = new EpubEngine()
  Object.assign(engine, { rendition: { annotations } })
  return { engine, annotations }
}

function createMockBook(overrides?: {
  ready?: Promise<void>
  generateLocations?: () => Promise<string[]>
  percentageFromCfi?: (cfi: string) => number
}) {
  const listeners = new Map<string, (...args: unknown[]) => void>()
  const rendition = {
    themes: { register: vi.fn(), select: vi.fn(), fontSize: vi.fn() },
    hooks: { content: { register: vi.fn() } },
    on: vi.fn((event: string, cb: (...args: unknown[]) => void) => listeners.set(event, cb)),
    off: vi.fn(),
    display: vi.fn().mockResolvedValue(undefined),
    getContents: vi.fn().mockReturnValue([]),
    destroy: vi.fn(),
  }
  const book = {
    ready: overrides?.ready ?? Promise.resolve(),
    renderTo: vi.fn().mockReturnValue(rendition),
    spine: {
      get: vi.fn((index: number) => ({ href: `chapter-${index + 1}.xhtml` })),
    },
    navigation: {
      toc: [{ id: 'ch2', href: 'chapter-2.xhtml', label: '第二章', subitems: [] }],
    },
    locations: {
      generate: vi.fn(overrides?.generateLocations ?? (() => Promise.resolve([]))),
      load: vi.fn(),
      save: vi.fn().mockReturnValue('["epubcfi(/6/2)"]'),
      percentageFromCfi: vi.fn(overrides?.percentageFromCfi ?? (() => -1)),
    },
    destroy: vi.fn(),
  }
  return { book, rendition, listeners }
}

beforeEach(() => {
  epubFactory.mockReset()
  loadCachedLocations.mockReset().mockResolvedValue(null)
  saveCachedLocations.mockReset().mockResolvedValue(undefined)
})

describe('EpubEngine.open', () => {
  it('resolves immediately without waiting for background locations generation and jumps directly to initialSpine', async () => {
    const neverResolves = new Promise<string[]>(() => undefined)
    const { book, rendition } = createMockBook({ generateLocations: () => neverResolves })
    epubFactory.mockReturnValue(book)

    const engine = new EpubEngine()
    const buffer = new ArrayBuffer(16)
    const container = document.createElement('div')

    await engine.open(buffer, container, { initialSpine: 2, cacheKey: '7:16', timeoutMs: 2_000 })

    expect(epubFactory).toHaveBeenCalledWith(buffer)
    expect(rendition.display).toHaveBeenCalledWith('chapter-2.xhtml')
    expect(book.locations.generate).toHaveBeenCalledWith(1_000)
    engine.destroy()
  })

  it('hydrates locations from cache without calling generate and updates percentage', async () => {
    loadCachedLocations.mockResolvedValue('["epubcfi(/6/2)"]')
    let loaded = false
    const { book, listeners } = createMockBook({
      percentageFromCfi: () => (loaded ? 0.42 : -1),
    })
    book.locations.load.mockImplementation(() => {
      loaded = true
    })
    epubFactory.mockReturnValue(book)

    const engine = new EpubEngine()
    const relocateEvents: number[] = []
    engine.onRelocate((event) => relocateEvents.push(event.percentage))

    await engine.open(new ArrayBuffer(8), document.createElement('div'), { cacheKey: '7:8' })
    listeners.get('relocated')?.({
      start: { cfi: 'epubcfi(/6/4!/4/2)', index: 1, href: 'chapter-2.xhtml', percentage: 0.2 },
    })
    await vi.waitFor(() => {
      expect(book.locations.load).toHaveBeenCalledWith('["epubcfi(/6/2)"]')
      expect(relocateEvents).toContain(42)
    })

    expect(book.locations.generate).not.toHaveBeenCalled()
    engine.destroy()
  })

  it('rejects cleanly and destroys the book when opening times out', async () => {
    const { book } = createMockBook({ ready: new Promise<void>(() => undefined) })
    epubFactory.mockReturnValue(book)

    const engine = new EpubEngine()
    await expect(
      engine.open(new ArrayBuffer(8), document.createElement('div'), { timeoutMs: 30 }),
    ).rejects.toThrow('打开电子书超时')

    expect(book.destroy).toHaveBeenCalled()
  })
})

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
