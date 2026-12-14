import { beforeEach, describe, expect, it, vi } from 'vitest'

const epubFactory = vi.fn()
const loadCachedLocations = vi.fn<typeof import('./locationsCache').loadCachedLocations>()
const saveCachedLocations = vi.fn<() => Promise<void>>()

vi.mock('epubjs', () => ({
  default: (...args: unknown[]) => epubFactory(...args),
}))

vi.mock('./locationsCache', () => ({
  loadCachedLocations: (key: string) => loadCachedLocations(key),
  saveCachedLocations: (...args: unknown[]) => saveCachedLocations(...(args as [])),
}))

import { computeSelectionAnchorRect, EpubEngine, type RelocateEvent } from './EpubEngine'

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
  const sections = [0, 1, 2].map(index => ({
    index, linear: true,
    href: `chapter-${index + 1}.xhtml`, cfiBase: `/6/${(index + 1) * 2}`,
    cfiFromElement: vi.fn((el: Element) => `anchor:${el.id}`),
  }))
  const rendition = {
    themes: { register: vi.fn(), select: vi.fn(), fontSize: vi.fn() },
    hooks: { content: { register: vi.fn() } },
    on: vi.fn((event: string, cb: (...args: unknown[]) => void) => listeners.set(event, cb)),
    off: vi.fn(),
    display: vi.fn().mockResolvedValue(undefined),
    reportLocation: vi.fn().mockResolvedValue(undefined),
    next: vi.fn().mockResolvedValue(undefined),
    getContents: vi.fn().mockReturnValue([]),
    destroy: vi.fn(),
  }
  const book = {
    ready: overrides?.ready ?? Promise.resolve(),
    renderTo: vi.fn().mockReturnValue(rendition),
    spine: {
      get: vi.fn((target: number | string) => typeof target === 'number'
        ? sections[target] : sections.find(section => section.href === target)),
      each: vi.fn((callback: (section: (typeof sections)[number]) => void) => sections.forEach(callback)),
      hooks: { content: { register: vi.fn(), deregister: vi.fn() } },
    },
    navigation: {
      toc: [{ id: 'ch2', href: 'chapter-2.xhtml', label: '第二章', subitems: [] }],
    },
    locations: {
      generate: vi.fn(overrides?.generateLocations ?? (() => Promise.resolve([]))),
      load: vi.fn(),
      save: vi.fn().mockReturnValue('["epubcfi(/6/2)"]'),
      length: vi.fn(() => 246),
      locationFromCfi: vi.fn((cfi: string): number => {
        if (cfi.includes('/6/6')) return 200
        if (cfi.includes('/6/4')) return 17
        return 0
      }),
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
  it('leaves the reader during the first layout and disposes the book only after display settles', async () => {
    const { book, rendition } = createMockBook()
    epubFactory.mockReturnValue(book)
    let finish!: () => void
    rendition.display.mockImplementation(() => new Promise<void>(resolve => { finish = resolve }))
    const engine = new EpubEngine()
    const opening = engine.open(new ArrayBuffer(8), document.createElement('div'))
    await vi.waitFor(() => expect(rendition.display).toHaveBeenCalled())
    engine.destroy()
    expect(book.destroy).not.toHaveBeenCalled()
    expect(rendition.destroy).not.toHaveBeenCalled()
    finish()
    await opening
    expect(book.destroy).toHaveBeenCalledTimes(1)
  })

  it('ends the reading anchor at the visible CFI and never falls back to the chapter body', async () => {
    const { book, rendition, listeners } = createMockBook()
    epubFactory.mockReturnValue(book)
    const doc = document.implementation.createHTMLDocument()
    doc.body.textContent = '已经读完这里。下一页的秘密'
    const range = doc.createRange()
    range.setStart(doc.body.firstChild!, '已经读完这里。'.length)
    range.collapse(true)
    const atStart = range.cloneRange()
    atStart.setStart(doc.body.firstChild!, 4)
    atStart.collapse(true)
    const contents = { document: doc, sectionIndex: 1,
      range: (cfi: string) => cfi === 'end' ? range : cfi === 'start' ? atStart : null }
    rendition.getContents.mockReturnValue([contents])
    const engine = new EpubEngine()
    const events: RelocateEvent[] = []
    engine.onRelocate(event => events.push(event))
    await engine.open(new ArrayBuffer(8), document.createElement('div'))
    const start = { cfi: 'start', index: 1, href: 'chapter-2.xhtml', displayed: { page: 1, total: 2 } }
    listeners.get('relocated')?.({ start, end: { cfi: 'end', index: 1 } })
    expect(events.at(-1)?.pageAnchorExcerpt).toBe('已经读完这里。')
    expect(engine.excerptBeforePage()).toBe('已经读完')
    listeners.get('relocated')?.({ start, end: { cfi: 'missing', index: 1 } })
    expect(events.at(-1)?.pageAnchorExcerpt).toBeUndefined()
    engine.destroy()
  })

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

  it('hydrates locations from cache and derives the TOC page from the current chapter grid', async () => {
    loadCachedLocations.mockResolvedValue({ locations: '["epubcfi(/6/2)"]' })
    let loaded = false
    const { book, listeners } = createMockBook({
      percentageFromCfi: () => (loaded ? 0.42 : -1),
    })
    book.locations.load.mockImplementation(() => {
      loaded = true
    })
    epubFactory.mockReturnValue(book)

    const engine = new EpubEngine()
    const events: RelocateEvent[] = []
    engine.onRelocate(event => events.push(event))

    await engine.open(new ArrayBuffer(8), document.createElement('div'), { cacheKey: '7:8' })
    listeners.get('relocated')?.({
      start: {
        cfi: 'epubcfi(/6/4!/4/2)', index: 1, href: 'chapter-2.xhtml', percentage: 0.2,
        displayed: { page: 2, total: 9 },
      },
    })
    await vi.waitFor(() => {
      expect(book.locations.load).toHaveBeenCalledWith('["epubcfi(/6/2)"]')
      expect(events.at(-1)).toMatchObject({ percentage: 42, page: 3, totalPages: 12 })
    })

    expect(book.locations.generate).not.toHaveBeenCalled()
    // Chapter 1 takes one estimated page, so chapter 2 starts on book page 2.
    expect(engine.getTocPageMap()).toEqual({ 'chapter-2.xhtml': 2 })
    engine.destroy()
  })

  it('advances the book page one per rendered page and re-estimates after a font reflow', async () => {
    loadCachedLocations.mockResolvedValue({
      locations: '["epubcfi(/6/2)"]',
      tocIndices: { 'chapter-2.xhtml': 17, 'chapter-2.xhtml#part2': 44 },
    })
    const { book, listeners } = createMockBook({ percentageFromCfi: () => 0.073 })
    epubFactory.mockReturnValue(book)
    const engine = new EpubEngine()
    const events: RelocateEvent[] = []
    engine.onRelocate(event => events.push(event))
    const ready = vi.fn()
    engine.onLocationsReady(ready)
    await engine.open(new ArrayBuffer(8), document.createElement('div'), { cacheKey: '7:8' })
    await vi.waitFor(() => expect(ready).toHaveBeenCalledOnce())

    const cfi = 'epubcfi(/6/4!/4/2)'
    const relocate = (page: number, total: number) => listeners.get('relocated')?.({
      start: { cfi, index: 1, href: 'chapter-2.xhtml', displayed: { page, total } },
    })
    relocate(2, 9)
    expect(events.at(-1)).toMatchObject({ page: 3, totalPages: 12, percentage: 7.3 })
    expect(engine.getTocPageMap()).toEqual({ 'chapter-2.xhtml': 2, 'chapter-2.xhtml#part2': 3 })

    relocate(3, 9)
    expect(events.at(-1)).toMatchObject({ page: 4, totalPages: 12 })

    const lookups = book.locations.locationFromCfi.mock.calls.length
    engine.setFontSize(22)
    expect(events.at(-1)).toMatchObject({ page: 4, totalPages: 12, layoutOnly: true, cfi })
    relocate(3, 12)
    // The same text now spans more displayed pages; the current page stays on it,
    // while the book total is re-estimated from the new chapter grid.
    expect(events.at(-1)).toMatchObject({ page: 4, totalPages: 16, layoutOnly: true, percentage: 7.3 })

    await engine.next()
    relocate(4, 12)
    expect(events.at(-1)).toMatchObject({ page: 5, totalPages: 16, layoutOnly: false })
    // Location lookups are cached; font changes only re-estimate the page grid.
    expect(book.locations.locationFromCfi).toHaveBeenCalledTimes(lookups)
    expect(book.locations.percentageFromCfi).toHaveBeenCalledTimes(3)
    expect(book.locations.generate).not.toHaveBeenCalled()
    expect(saveCachedLocations).not.toHaveBeenCalled()
    engine.destroy()
  })

  it('omits book page numbers when the renderer reports no page grid', async () => {
    loadCachedLocations.mockResolvedValue({
      locations: '["epubcfi(/6/2)"]',
      tocIndices: { 'chapter-2.xhtml': 17 },
    })
    const { book, listeners } = createMockBook({ percentageFromCfi: () => 1 })
    epubFactory.mockReturnValue(book)
    const engine = new EpubEngine()
    const onRelocate = vi.fn()
    engine.onRelocate(onRelocate)
    const ready = vi.fn()
    engine.onLocationsReady(ready)
    await engine.open(new ArrayBuffer(8), document.createElement('div'), { cacheKey: '7:8' })
    await vi.waitFor(() => expect(ready).toHaveBeenCalledOnce())

    listeners.get('relocated')?.({ start: {
      cfi: 'epubcfi(/6/4!/4/2)', index: 1, href: 'chapter-2.xhtml', displayed: { page: 0, total: 0 },
    } })
    const event = onRelocate.mock.calls.at(-1)![0]
    expect(event.page).toBeUndefined()
    expect(event.totalPages).toBeUndefined()
    expect(engine.getTocPageMap()).toEqual({})
    expect(book.locations.generate).not.toHaveBeenCalled()
    expect(saveCachedLocations).not.toHaveBeenCalled()
    engine.destroy()
  })

  it('rebuilds unreadable cached locations once and ignores completion after destroy', async () => {
    const pending = Promise.withResolvers<string[]>()
    const { book } = createMockBook({ generateLocations: () => pending.promise })
    loadCachedLocations.mockResolvedValue({ locations: 'not JSON' })
    book.locations.load.mockImplementation(() => { throw new SyntaxError('invalid cache') })
    epubFactory.mockReturnValue(book)
    const engine = new EpubEngine()
    const ready = vi.fn()
    engine.onLocationsReady(ready)
    await engine.open(new ArrayBuffer(8), document.createElement('div'), { cacheKey: '7:8' })
    expect(book.locations.generate).toHaveBeenCalledExactlyOnceWith(1_000)
    engine.destroy()
    pending.resolve([])
    await new Promise(resolve => setTimeout(resolve, 0))
    expect(ready).not.toHaveBeenCalled()
    expect(engine.getTocPageMap()).toEqual({})
    expect(saveCachedLocations).not.toHaveBeenCalled()
  })

  it('lets a page turn cancel a queued font reflow instead of restoring the old anchor', async () => {
    const { book, rendition, listeners } = createMockBook()
    epubFactory.mockReturnValue(book)
    const engine = new EpubEngine()
    const relocate = vi.fn()
    engine.onRelocate(relocate)
    await engine.open(new ArrayBuffer(8), document.createElement('div'))
    const start = { index: 1, href: 'chapter-2.xhtml', displayed: { page: 2, total: 9 } }
    listeners.get('relocated')?.({ start: { ...start, cfi: 'old' } })
    vi.useFakeTimers()
    try {
      engine.setFontSize(20)
      engine.setFontSize(21)
      await engine.next()
      listeners.get('relocated')?.({ start: { ...start, cfi: 'new' } })
      vi.advanceTimersToNextFrame()
      expect(rendition.display).toHaveBeenCalledOnce()
      expect(relocate).toHaveBeenLastCalledWith(expect.objectContaining({ cfi: 'new', layoutOnly: false }))
    } finally {
      vi.useRealTimers()
      engine.destroy()
    }
  })

  it('keeps every settle relocate after a font change layout-only until the reader turns a page', async () => {
    const { book, listeners } = createMockBook()
    epubFactory.mockReturnValue(book)
    const engine = new EpubEngine()
    const relocate = vi.fn()
    engine.onRelocate(relocate)
    await engine.open(new ArrayBuffer(8), document.createElement('div'))
    const start = { index: 1, href: 'chapter-2.xhtml', displayed: { page: 2, total: 9 } }
    listeners.get('relocated')?.({ start: { ...start, cfi: 'old', percentage: 0.42 } })
    vi.useFakeTimers()
    try {
      engine.setFontSize(20)
      vi.advanceTimersToNextFrame()
      // epub.js reports the page-start CFI and then a settled one a moment later.
      listeners.get('relocated')?.({ start: { ...start, cfi: 'page-start', displayed: { page: 3, total: 10 } } })
      listeners.get('relocated')?.({ start: { ...start, cfi: 'settled', displayed: { page: 3, total: 10 } } })
      const layoutEvents = relocate.mock.calls.slice(1).map(([event]) => event)
      expect(layoutEvents).toHaveLength(2)
      expect(layoutEvents.every(event => event.layoutOnly)).toBe(true)
      expect(layoutEvents.at(-1)).toMatchObject({ cfi: 'old', percentage: 42, chapterPage: 3 })
      await engine.next()
      listeners.get('relocated')?.({ start: { ...start, cfi: 'new', displayed: { page: 4, total: 10 } } })
      expect(relocate).toHaveBeenLastCalledWith(expect.objectContaining({ cfi: 'new', layoutOnly: false }))
    } finally {
      vi.useRealTimers()
      engine.destroy()
    }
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

  it('strips embedded font assets during replacements and falls back when displayError fires', async () => {
    const { book, rendition, listeners } = createMockBook()
    let capturedUrls: string[] = []
    const bookWithResources = Object.assign(book, {
      resources: {
        assets: [
          { href: 'Fonts/Songti.ttf', type: 'font/ttf' },
          { href: 'Fonts/Kaiti.otf', type: 'application/vnd.ms-opentype' },
          { href: 'Images/cover.jpg', type: 'image/jpeg' },
          { href: 'Styles/main.css', type: 'text/css' },
        ],
        urls: ['Fonts/Songti.ttf', 'Fonts/Kaiti.otf', 'Images/cover.jpg', 'Styles/main.css'],
      },
      replacements: vi.fn(async function (this: { resources: { urls: string[] } }) {
        capturedUrls = [...this.resources.urls]
        return capturedUrls
      }),
    })
    let attempts = 0
    rendition.display.mockImplementation(() => {
      attempts++
      if (attempts === 1) {
        // Simulate epubjs swallowing manager.display rejection into displayError without rejecting display().
        queueMicrotask(() => listeners.get('displayError')?.(new Error('broken initial cfi')))
        return new Promise<void>(() => undefined)
      }
      return Promise.resolve()
    })
    epubFactory.mockReturnValue(bookWithResources)

    const engine = new EpubEngine()
    await engine.open(new ArrayBuffer(16), document.createElement('div'), {
      initialCfi: 'epubcfi(/6/999)',
      timeoutMs: 2_000,
    })

    await bookWithResources.replacements()
    expect(capturedUrls).toEqual(['Images/cover.jpg', 'Styles/main.css'])
    expect(rendition.display).toHaveBeenCalledTimes(2)
    expect(rendition.display).toHaveBeenNthCalledWith(1, 'epubcfi(/6/999)')
    expect(rendition.display).toHaveBeenNthCalledWith(2, undefined)
    engine.destroy()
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

describe('computeSelectionAnchorRect', () => {
  it('anchors horizontally to the first line while spanning vertical lines in the same column', () => {
    const mockRange = {
      getClientRects: () => [
        { left: 100, right: 320, top: 120, bottom: 144, width: 220, height: 24 },
        { left: 100, right: 280, top: 152, bottom: 176, width: 180, height: 24 },
      ],
      getBoundingClientRect: () => ({ left: 100, right: 320, top: 120, bottom: 176, width: 220, height: 56 }),
    } as unknown as Range

    expect(computeSelectionAnchorRect(mockRange)).toEqual({
      left: 100,
      top: 120,
      width: 220,
      height: 56,
    })
  })

  it('ignores rects from the adjacent spread column so the popover stays on the selection start column', () => {
    const mockRange = {
      getClientRects: () => [
        { left: 80, right: 340, top: 520, bottom: 544, width: 260, height: 24 },
        { left: 520, right: 760, top: 60, bottom: 84, width: 240, height: 24 },
      ],
      getBoundingClientRect: () => ({ left: 80, right: 760, top: 60, bottom: 544, width: 680, height: 484 }),
    } as unknown as Range

    expect(computeSelectionAnchorRect(mockRange)).toEqual({
      left: 80,
      top: 520,
      width: 260,
      height: 24,
    })
  })
})
