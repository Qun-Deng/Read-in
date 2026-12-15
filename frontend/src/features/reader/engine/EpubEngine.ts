import ePub, { type Book, type Contents, type Location, type NavItem, type Rendition } from 'epubjs'

import { loadCachedLocations, saveCachedLocations } from './locationsCache'
import { indexToc, locationIndex } from './tocLocations'
import { searchBook } from './bookSearch'

export type ReaderTheme = 'paper' | 'antique' | 'night'
export type HighlightColor = 'YELLOW' | 'BLUE' | 'GREEN' | 'RED' | 'PURPLE' | 'GRAY'

export interface OpenOptions {
  initialCfi?: string | null
  initialSpine?: number | null
  cacheKey?: string
  timeoutMs?: number
  onStage?: (stage: 'opening' | 'rendering') => void
}

const DEFAULT_OPEN_TIMEOUT_MS = 20_000
const FONT_ASSET_PATTERN = /\.(?:ttf|otf|woff2?|eot)(?:$|[?#])/i
// epub.js locations use a fixed character step; they are progress anchors, not screen pages.
const LOCATION_CHARS = 1_000

interface ChapterRange {
  spineIndex: number
  start: number
  span: number
}

interface PageMetrics {
  page: number
  totalPages: number
  prefixes: Map<number, number>
  counts: Map<number, number>
}

export const HIGHLIGHT_COLORS: Record<HighlightColor, string> = {
  YELLOW: 'rgba(232, 190, 74, 0.36)',
  BLUE: 'rgba(94, 146, 198, 0.30)',
  GREEN: 'rgba(95, 168, 118, 0.30)',
  RED: 'rgba(212, 106, 98, 0.30)',
  PURPLE: 'rgba(161, 128, 207, 0.32)',
  GRAY: 'rgba(150, 155, 161, 0.32)',
}

export interface RelocateEvent {
  cfi: string
  visibleEnd?: string
  percentage: number
  page?: number
  totalPages?: number
  chapterPage?: number
  chapterTotalPages?: number
  layoutOnly?: boolean
  spineIndex: number
  chapterTitle: string
  chapterFraction?: number
  pageAnchorExcerpt?: string
}

export interface TocItem {
  id: string
  href: string
  label: string
  children: TocItem[]
}

export interface SelectionEvent {
  cfiRange: string
  quoteText: string
  chapterTitle: string
  beforeContext?: string
  afterContext?: string
  x: number
  y: number
  width: number
  height: number
}

type RelocateCallback = (event: RelocateEvent) => void
type SelectCallback = (event: SelectionEvent) => void
type ContentPointerCallback = () => void

export class EpubEngine {
  private book: Book | null = null
  private rendition: Rendition | null = null
  private relocateCallbacks = new Set<RelocateCallback>()
  private locationsReadyCallbacks = new Set<() => void>()
  private selectCallbacks = new Set<SelectCallback>()
  private contentPointerCallbacks = new Set<ContentPointerCallback>()
  private contentDocuments = new Set<Document>()
  private highlightedRanges = new Set<string>()
  private lastLocation: RelocateEvent | null = null
  private baseTotal = 0
  private tocIndices: Record<string, number> = {}
  private chapterRanges: ChapterRange[] = []
  private layoutCharsPerPage: number | undefined
  private reflowFrame: number | undefined
  private reflowing = false
  private progressSuppressed = false
  private destroyed = false
  private renderingFirstPage: Book | null = null
  private theme: ReaderTheme = 'paper'
  private fontPx = 18
  private lineHeight = 1.9
  onEscape?: () => void
  private searchMark?: string
  onFind?: () => void

  async open(
    source: string | ArrayBuffer,
    container: HTMLElement,
    initialOrOptions?: string | null | OpenOptions,
  ): Promise<void> {
    if (this.book) this.destroy()
    this.destroyed = false
    this.lastLocation = null
    this.chapterRanges = []
    this.layoutCharsPerPage = undefined

    const options: OpenOptions = typeof initialOrOptions === 'string' || initialOrOptions == null
      ? { initialCfi: initialOrOptions }
      : initialOrOptions
    const timeoutMs = options.timeoutMs ?? DEFAULT_OPEN_TIMEOUT_MS

    const book = source instanceof ArrayBuffer
      ? ePub(source)
      : source.startsWith('blob:')
        ? ePub(source, { openAs: 'epub' })
        : ePub(source)
    this.book = book
    hardenEpubBook(book)

    try {
      options.onStage?.('opening')
      await withTimeout(waitForBookReady(book), timeoutMs, '打开电子书超时，请重试')
      if (this.destroyed || this.book !== book) return

      const rendition = book.renderTo(container, {
        width: '100%',
        height: '100%',
        flow: 'paginated',
        spread: 'auto',
        minSpreadWidth: 960,
        // epubjs IframeView supports srcdoc at runtime (avoids document.write/about:blank onload races).
        method: 'srcdoc',
        allowScriptedContent: false,
      } as Parameters<Book['renderTo']>[1])
      this.rendition = rendition
      this.registerThemes(rendition)
      rendition.hooks.content.register(({ document }: Contents) => {
        if (this.book === book) this.registerContentDocument(document)
      })
      rendition.on('relocated', this.handleRelocated)
      rendition.on('selected', this.handleSelected)

      options.onStage?.('rendering')
      const initialTarget = this.resolveInitialTarget(book, options)
      // epub.js queues attachment before display. Destroying its manager before
      // the scroll container exists throws and prevents Vue from leaving the reader.
      this.renderingFirstPage = book
      try {
        await this.displayInitialPage(book, rendition, initialTarget, timeoutMs)
      } finally {
        if (this.renderingFirstPage === book) this.renderingFirstPage = null
        if (this.book !== book) book.destroy()
      }
      if (this.destroyed || this.book !== book) return

      const contents = rendition.getContents()
      const currentContents = Array.isArray(contents) ? contents : [contents]
      for (const content of currentContents) {
        if (content?.document) this.registerContentDocument(content.document)
      }
      window.addEventListener('keydown', this.handleWindowKeydown, true)
      this.applyReaderStyles()
      void this.hydrateLocations(book, options.cacheKey)
    } catch (error) {
      if (this.book === book) this.destroy()
      throw error
    }
  }

  async next(): Promise<void> {
    this.cancelReflow()
    this.progressSuppressed = false
    await this.rendition?.next()
  }

  async prev(): Promise<void> {
    this.cancelReflow()
    this.progressSuppressed = false
    await this.rendition?.prev()
  }

  async goTo(target: string): Promise<void> {
    this.cancelReflow()
    this.progressSuppressed = false
    await this.rendition?.display(target)
  }

  async goToSpine(spineIndex: number): Promise<void> {
    if (!Number.isInteger(spineIndex) || spineIndex < 1) return
    const section = this.book?.spine.get(spineIndex - 1)
    if (section?.href) {
      await this.goTo(section.href)
    }
  }

  search(query: string, limit: RelocateEvent | null, signal: AbortSignal) {
    if (!this.book) throw new Error('书籍尚未打开')
    const toc = this.getToc()
    return searchBook(this.book, query, limit, signal, href => findTocByHref(toc, href)?.label ?? '')
  }

  clearSearchMark() {
    if (this.searchMark) this.rendition?.annotations.remove(this.searchMark, 'underline')
    this.searchMark = undefined
  }

  async previewChapter(spine: number) {
    const href = this.book?.spine.get(spine - 1)?.href
    if (!href || spine < 1) throw new Error('章节无法定位')
    return this.previewAt(href, false, spine)
  }

  async previewAt(cfi: string, mark: boolean, expectedSpine?: number | null) {
    const rendition = this.rendition
    if (!rendition) throw new Error('书籍尚未打开')
    this.cancelReflow()
    this.progressSuppressed = false
    this.clearSearchMark()
    await displayWithGuard(rendition, cfi, DEFAULT_OPEN_TIMEOUT_MS)
    // epub.js schedules its relocated event one animation frame after display().
    await rendition.reportLocation()
    await new Promise(requestAnimationFrame)
    if (this.rendition !== rendition || !this.lastLocation) throw new Error('定位失败')
    if (expectedSpine && this.lastLocation.spineIndex !== expectedSpine) throw new Error('章节不匹配')
    if (cfi.startsWith('epubcfi(') && !rendition.getRange(cfi)) throw new Error('原文位置已失效')
    if (mark) {
      rendition.annotations.underline(cfi, {}, undefined, 'readin-search-hit', {
        stroke: '#c97a16', 'stroke-width': '3', 'stroke-opacity': '1',
      })
      this.searchMark = cfi
    }
    return this.lastLocation
  }

  async locateExcerpt(spineIndex: number, excerpt: string): Promise<string | null> {
    const book = this.book
    const section = book?.spine.get(spineIndex - 1)
    const query = excerpt.trim().replace(/…$/, '')
    if (!book || !section || !query) return null
    try {
      await section.load(book.load.bind(book))
      if (this.book !== book || this.destroyed) return null
      // epub.js returns {cfi, excerpt} hits, not the Element[] declared by its types.
      const hits = section.find(query) as unknown as { cfi: string }[]
      return hits.length === 1 ? hits[0]!.cfi : null
    } catch {
      return null
    }
  }

  // Only a reader who asks for a recap needs the text before the page, not its visible end.
  excerptBeforePage(): string | undefined {
    const here = this.lastLocation
    return here ? this.extractPageAnchorExcerpt(here.cfi, here.spineIndex - 1, true) : undefined
  }

  getToc(): TocItem[] {
    return mapToc(this.book?.navigation.toc ?? [])
  }

  getTocPageMap(): Record<string, number> {
    const pages: Record<string, number> = Object.create(null)
    const metrics = this.pageMetrics()
    if (!metrics) return pages
    for (const href in this.tocIndices) {
      const index = this.tocIndices[href]
      const range = this.chapterRanges.find(item => index >= item.start && index < item.start + item.span)
        ?? (index < this.chapterRanges[0].start ? this.chapterRanges[0] : this.chapterRanges[this.chapterRanges.length - 1])
      const prefix = metrics.prefixes.get(range.spineIndex) ?? 0
      const count = metrics.counts.get(range.spineIndex) ?? 1
      const fraction = range.span > 1
        ? Math.min(1, Math.max(0, (index - range.start) / range.span))
        : 0
      pages[href] = Math.max(1, Math.min(
        metrics.totalPages,
        prefix + 1 + Math.round(fraction * Math.max(0, count - 1)),
      ))
    }
    return pages
  }

  onLocationsReady(callback: () => void): () => void {
    this.locationsReadyCallbacks.add(callback)
    if (this.baseTotal) callback()
    return () => this.locationsReadyCallbacks.delete(callback)
  }

  setFontSize(px: number): void {
    const next = Math.min(22, Math.max(14, px))
    if (this.fontPx === next) return
    this.fontPx = next
    this.rendition?.themes.fontSize(`${next}px`)
    this.reflow()
  }

  setLineHeight(value: number) {
    this.lineHeight = value
    this.rendition?.themes.override('line-height', String(value), true)
    this.reflow()
  }

  resizePage() {
    if (!this.rendition || !this.lastLocation) return
    this.progressSuppressed = true
    this.layoutCharsPerPage = undefined
    // epub.js accepts percentage sizes and a CFI at runtime; keep the stage fluid.
    const rendition = this.rendition as Rendition & { resize(w: string, h: string, cfi: string): void }
    rendition.resize('100%', '100%', this.lastLocation.cfi)
  }

  private reflow() {
    // epub.js emits relocated more than once while a font reflow settles. Keep
    // marking those events as layout-only until the reader navigates again.
    this.progressSuppressed = Boolean(this.rendition && this.lastLocation)
    // Page counts scale with the rendered layout; the reflow relocate below
    // recomputes the baseline once epub.js reports the new chapter grid.
    if (this.lastLocation && this.chapterRanges.length) {
      this.publishLocation(this.lastLocation, true)
    }
    // The physical page grid settles after CSS reflow. Re-anchor once per frame
    // without treating the new page's leading edge as forward/backward reading.
    const rendition = this.rendition
    const anchor = this.lastLocation
    if (!rendition || !anchor?.chapterPage) return
    this.cancelReflow()
    this.reflowing = true
    this.reflowFrame = requestAnimationFrame(() => {
      this.reflowFrame = undefined
      const refresh = anchor.chapterPage === 1 ? rendition.reportLocation() : rendition.display(anchor.cfi)
      void refresh.catch(() => { this.reflowing = false })
    })
  }

  private cancelReflow(): void {
    if (this.reflowFrame !== undefined) cancelAnimationFrame(this.reflowFrame)
    this.reflowFrame = undefined
    this.reflowing = false
  }

  setTheme(theme: ReaderTheme): void {
    this.theme = theme
    this.rendition?.themes.select(theme)
  }

  onRelocate(callback: RelocateCallback): () => void {
    this.relocateCallbacks.add(callback)
    return () => this.relocateCallbacks.delete(callback)
  }

  onSelect(callback: SelectCallback): () => void {
    this.selectCallbacks.add(callback)
    return () => this.selectCallbacks.delete(callback)
  }

  onContentPointerDown(callback: ContentPointerCallback): () => void {
    this.contentPointerCallbacks.add(callback)
    return () => this.contentPointerCallbacks.delete(callback)
  }

  clearSelection(): void {
    for (const document of this.contentDocuments) {
      document.defaultView?.getSelection()?.removeAllRanges()
    }
  }

  /**
   * Draws a highlight and returns whether it could be anchored. A stale or malformed CFI must not
   * prevent the book from opening, so anchoring failures are reported instead of thrown.
   * Visual styling lives in highlights.css; the fill attribute is only a fallback.
   */
  addHighlight(
    cfiRange: string,
    color: HighlightColor,
    onClick?: (event: MouseEvent) => void,
  ): boolean {
    if (!this.rendition) return false
    this.removeHighlight(cfiRange)
    try {
      this.rendition.annotations.highlight(
        cfiRange,
        { color },
        (event: MouseEvent) => onClick?.(event),
        `readin-highlight-${color.toLowerCase()}`,
        {
          fill: HIGHLIGHT_COLORS[color],
          'fill-opacity': '1',
        },
      )
    } catch (error) {
      this.rendition.annotations.remove(cfiRange, 'highlight')
      console.warn('Skipped a highlight that no longer matches the book', cfiRange, error)
      return false
    }
    this.highlightedRanges.add(cfiRange)
    return true
  }

  removeHighlight(cfiRange: string): void {
    if (!this.rendition || !this.highlightedRanges.has(cfiRange)) return
    this.rendition.annotations.remove(cfiRange, 'highlight')
    this.highlightedRanges.delete(cfiRange)
  }

  destroy(): void {
    this.destroyed = true
    this.cancelReflow()
    this.progressSuppressed = false
    this.lastLocation = null
    this.chapterRanges = []
    this.layoutCharsPerPage = undefined
    this.baseTotal = 0
    this.tocIndices = {}
    this.locationsReadyCallbacks.clear()
    this.relocateCallbacks.clear()
    this.selectCallbacks.clear()
    this.contentPointerCallbacks.clear()
    this.highlightedRanges.clear()
    this.searchMark = undefined
    for (const document of this.contentDocuments) {
      document.removeEventListener('keydown', this.handleContentKeydown, true)
      document.removeEventListener('pointerdown', this.handleContentPointerDown, true)
    }
    this.contentDocuments.clear()
    window.removeEventListener('keydown', this.handleWindowKeydown, true)
    if (this.rendition) {
      this.rendition.off('relocated', this.handleRelocated)
      this.rendition.off('selected', this.handleSelected)
    }
    // Book.destroy() also disposes its rendition.
    if (this.book !== this.renderingFirstPage) this.book?.destroy()
    this.rendition = null
    this.book = null
  }

  private resolveInitialTarget(book: Book, options: OpenOptions): string | undefined {
    if (options.initialCfi) return options.initialCfi
    if (options.initialSpine && Number.isInteger(options.initialSpine) && options.initialSpine >= 1) {
      const section = book.spine.get(options.initialSpine - 1)
      if (section?.href) return section.href
    }
    return undefined
  }

  private async displayInitialPage(
    book: Book,
    rendition: Rendition,
    initialTarget: string | undefined,
    timeoutMs: number,
  ): Promise<void> {
    const candidates: Array<string | undefined> = initialTarget ? [initialTarget, undefined] : [undefined]
    // If cover/spine 0 is malformed in an EPUB, fall back to the next couple of spine sections.
    for (let index = 1; index <= 2; index++) {
      const section = book.spine?.get?.(index)
      if (section?.href && !candidates.includes(section.href)) {
        candidates.push(section.href)
      }
    }

    let lastError: unknown
    for (const target of candidates) {
      if (this.destroyed || this.book !== book) return
      try {
        await displayWithGuard(rendition, target, timeoutMs)
        return
      } catch (error) {
        lastError = error
        if (this.destroyed || this.book !== book) return
      }
    }
    throw lastError instanceof Error ? lastError : new Error('渲染书页失败，请重试')
  }

  private async hydrateLocations(book: Book, cacheKey?: string): Promise<void> {
    const isCurrent = () => !this.destroyed && this.book === book
    try {
      let cached = cacheKey ? await loadCachedLocations(cacheKey) : null
      if (!isCurrent()) return
      if (cached) {
        try {
          book.locations.load(cached.locations)
          if (!book.locations.length()) cached = null
        } catch {
          cached = null
        }
      }
      const tocIndices = cached?.tocIndices ?? await indexToc(book, this.getToc(), !cached, isCurrent)
      if (!isCurrent()) return
      this.baseTotal = book.locations.length()
      if (!this.baseTotal) return
      this.chapterRanges = this.buildChapterRanges(book)
      this.tocIndices = tocIndices
      if (cacheKey && !cached?.tocIndices) {
        const locations = cached?.locations ?? book.locations.save()
        if (locations) void saveCachedLocations(cacheKey, { locations, tocIndices })
      }
      if (this.lastLocation) this.publishLocation(this.lastLocation)
      for (const callback of this.locationsReadyCallbacks) callback()
    } catch (error) {
      if (isCurrent()) {
        console.warn('Background EPUB location generation failed', error)
      }
    }
  }

  // Book pages use the exact page index epub.js reports for the current chapter,
  // plus estimated pages for the other chapters at the current layout. The raw
  // locations index advances every 1,000 characters (several screens), so using it
  // directly makes the page number appear stuck.
  private pageMetrics(): PageMetrics | null {
    const location = this.lastLocation
    if (!location?.chapterPage || !location.chapterTotalPages || !this.chapterRanges.length) return null
    const currentIndex = location.spineIndex - 1
    const currentRange = this.chapterRanges.find(range => range.spineIndex === currentIndex)
    if (!currentRange) return null
    if (!this.layoutCharsPerPage) {
      const baseline = (currentRange.span * LOCATION_CHARS) / location.chapterTotalPages
      if (!Number.isFinite(baseline) || baseline <= 0) return null
      this.layoutCharsPerPage = baseline
    }
    const charsPerPage = this.layoutCharsPerPage
    const prefixes = new Map<number, number>()
    const counts = new Map<number, number>()
    let totalPages = 0
    for (const range of this.chapterRanges) {
      const pages = range.spineIndex === currentIndex
        ? location.chapterTotalPages
        : Math.max(1, Math.round((range.span * LOCATION_CHARS) / charsPerPage))
      prefixes.set(range.spineIndex, totalPages)
      counts.set(range.spineIndex, pages)
      totalPages += pages
    }
    const prefix = prefixes.get(currentIndex) ?? 0
    const page = Math.max(1, Math.min(totalPages, prefix + location.chapterPage))
    return { page, totalPages, prefixes, counts }
  }

  private buildChapterRanges(book: Book): ChapterRange[] {
    const starts: Array<{ spineIndex: number; start: number }> = []
    book.spine.each((section: { linear?: boolean, cfiBase?: string, index: number }) => {
      if (section.linear === false || !section.cfiBase) return
      const index = locationIndex(book, `epubcfi(${section.cfiBase}!/4)`)
      starts.push({ spineIndex: section.index, start: index ?? -1 })
    })
    let previous = 0
    for (const item of starts) {
      if (item.start < previous) item.start = previous
      previous = item.start
    }
    return starts.map((item, position) => {
      const next = starts[position + 1]?.start ?? this.baseTotal
      return {
        spineIndex: item.spineIndex,
        start: item.start,
        span: Math.max(1, next - item.start),
      }
    })
  }

  private publishLocation(position: RelocateEvent, layoutOnly = false): void {
    if (this.baseTotal && this.book && !layoutOnly) {
      const fraction = this.book.locations.percentageFromCfi(position.cfi)
      if (Number.isFinite(fraction) && fraction >= 0) {
        position = { ...position, percentage: Math.min(100, Math.round(fraction * 10_000) / 100) }
      }
    }
    this.lastLocation = position
    const event = { ...position, layoutOnly }
    const metrics = this.baseTotal ? this.pageMetrics() : null
    if (metrics) {
      event.page = metrics.page
      event.totalPages = metrics.totalPages
    }
    for (const callback of this.relocateCallbacks) callback(event)
  }

  private readonly handleRelocated = (location: Location): void => {
    const cfi = location.start?.cfi
    if (!cfi) return
    const percentage = (location.start.percentage || 0) * 100
    const displayed = location.start.displayed
    const validChapter = displayed && displayed.page > 0 && displayed.page <= displayed.total
    const chapter = validChapter ? {
      chapterPage: displayed.page,
      chapterTotalPages: displayed.total,
      chapterFraction: Math.round((displayed.page / displayed.total) * 1000) / 1000,
    } : {}
    const anchor = this.lastLocation
    const sameSpine = anchor?.spineIndex === location.start.index + 1
    if ((this.reflowing || this.progressSuppressed) && anchor && sameSpine) {
      if (this.reflowFrame === undefined) this.reflowing = false
      // A font reflow changes the page grid; rebase the chapter estimate on it.
      if (this.progressSuppressed) this.layoutCharsPerPage = undefined
      this.publishLocation({ ...anchor, ...chapter }, true)
      return
    }
    if (!sameSpine) this.progressSuppressed = false
    this.cancelReflow()
    const end = location.end?.index === location.start.index ? location.end.cfi : undefined
    const pageAnchorExcerpt = this.extractPageAnchorExcerpt(end || cfi, location.start.index)
    this.publishLocation({
      cfi,
      visibleEnd: end,
      spineIndex: location.start.index + 1,
      chapterTitle: findTocByHref(this.getToc(), location.start.href)?.label ?? '',
      percentage: Math.min(100, Math.max(0, Math.round(percentage * 100) / 100)),
      ...chapter,
      ...(pageAnchorExcerpt ? { pageAnchorExcerpt } : {}),
    })
  }

  private readonly handleSelected = (cfiRange: string, contents: Contents): void => {
    const selection = contents.window.getSelection()
    const selectedRange = selection && selection.rangeCount > 0 && !selection.isCollapsed
      ? selection.getRangeAt(0)
      : null
    const range = selectedRange ?? contents.range(cfiRange)
    const quoteText = range.toString().replace(/\u00A0/g, ' ').trim()
    if (!quoteText) return
    const resolvedCfiRange = selectedRange ? contents.cfiFromRange(range) : cfiRange
    const { beforeContext, afterContext } = extractSurroundingContext(contents.document, range)

    const selectionRect = computeSelectionAnchorRect(range)
    const frameElement = contents.document.defaultView?.frameElement
    const frameRect = frameElement instanceof Element ? frameElement.getBoundingClientRect() : null
    const event: SelectionEvent = {
      cfiRange: resolvedCfiRange,
      quoteText,
      chapterTitle: this.chapterTitleFor(contents),
      ...(beforeContext ? { beforeContext } : {}),
      ...(afterContext ? { afterContext } : {}),
      x: (frameRect?.left ?? 0) + selectionRect.left,
      y: (frameRect?.top ?? 0) + selectionRect.top,
      width: selectionRect.width,
      height: selectionRect.height,
    }
    for (const callback of this.selectCallbacks) callback(event)
  }

  private extractPageAnchorExcerpt(cfi: string, index: number, before = false): string | undefined {
    try {
      const contentsList = (this.rendition?.getContents() as unknown as Contents[] | undefined) ?? []
      if (!Array.isArray(contentsList) || contentsList.length === 0) return undefined
      for (const contents of contentsList) {
        try {
          const doc = contents.document
          if (!doc?.body || contents.sectionIndex !== index) continue
          const range = contents.range(cfi)
          if (range) {
            const prefix = doc.createRange()
            prefix.selectNodeContents(doc.body)
            if (before) prefix.setEnd(range.startContainer, range.startOffset)
            else prefix.setEnd(range.endContainer, range.endOffset)
            const normalized = prefix.toString().replace(/\s+/g, ' ').trim().slice(-220)
            if (normalized) return normalized
          }
        } catch {
          // Never substitute unpaginated chapter text for an unresolved page.
        }
      }
      return undefined
    } catch {
      return undefined
    }
  }

  private readonly handleContentKeydown = (event: KeyboardEvent): void => {
    if (event.key === 'Escape') this.onEscape?.()
    if (this.handleFind(event)) return
    const target = event.target as HTMLElement | null
    if (target?.matches('input, textarea, select, button, a')) return
    if (event.key === 'ArrowLeft') {
      event.preventDefault()
      void this.prev()
    } else if (event.key === 'ArrowRight') {
      event.preventDefault()
      void this.next()
    }
  }

  private readonly handleContentPointerDown = (event: PointerEvent): void => {
    // Only primary-button taps/drags inside the book page dismiss the open selection toolbar.
    if (event.button !== 0) return
    for (const callback of this.contentPointerCallbacks) callback()
  }

  private readonly handleWindowKeydown = (event: KeyboardEvent): void => {
    if (document.querySelector('dialog[open], [role="dialog"]')) return
    if (event.key === 'Escape') this.onEscape?.()
    if (document.querySelector('#reader-toc-tab')) return
    if (this.handleFind(event)) return
    const target = event.target as HTMLElement | null
    if (target?.matches('input, textarea, select')) return
    if (event.key === 'ArrowLeft') {
      event.preventDefault()
      void this.prev()
    } else if (event.key === 'ArrowRight') {
      event.preventDefault()
      void this.next()
    }
  }

  private handleFind(event: KeyboardEvent) {
    if (!this.onFind || !(event.ctrlKey || event.metaKey) || event.key.toLowerCase() !== 'f'
        || (event.target as HTMLElement)?.closest?.('input, textarea, select, [contenteditable]')) return false
    event.preventDefault()
    this.onFind()
    return true
  }

  private registerContentDocument(document: Document): void {
    if (this.contentDocuments.has(document)) return
    this.contentDocuments.add(document)
    document.addEventListener('keydown', this.handleContentKeydown, true)
    document.addEventListener('pointerdown', this.handleContentPointerDown, true)
  }

  private chapterTitleFor(contents: Contents): string {
    const spineHref = this.book?.spine.get(contents.sectionIndex)?.href ?? ''
    const matching = findTocByHref(this.getToc(), spineHref)
    return matching?.label || contents.document.title.trim() || '未知章节'
  }

  private registerThemes(rendition: Rendition): void {
    if (this.lineHeight !== 1.9) rendition.themes.override('line-height', String(this.lineHeight), true)
    rendition.themes.register('paper', themeStyles('#FCFBF9', '#2C2A28', '#1A1918', 'rgba(232, 190, 74, 0.34)', 'inherit'))
    rendition.themes.register('antique', themeStyles('#F3F1EC', '#2C2A28', '#1A1918', 'rgba(218, 174, 62, 0.36)', 'inherit'))
    rendition.themes.register('night', themeStyles('#18181B', '#E8E4DB', '#F3F1EC', 'rgba(184, 137, 74, 0.42)', '#FCFBF9'))
    rendition.themes.select(this.theme)
  }

  private applyReaderStyles(): void {
    this.rendition?.themes.fontSize(`${this.fontPx}px`)
    this.rendition?.themes.select(this.theme)
  }
}

export interface SelectionAnchorRect {
  left: number
  top: number
  width: number
  height: number
}

/**
 * Computes a tight anchor box for the selection popover.
 * Using `getClientRects()` avoids spanning across both pages in two-column spread mode and anchors
 * horizontally to the first line of the selection while preserving the column's full vertical height.
 */
export function computeSelectionAnchorRect(range: Range): SelectionAnchorRect {
  const rawRects = typeof range.getClientRects === 'function'
    ? Array.from(range.getClientRects())
    : []
  const visible = rawRects.filter((rect) => rect.width > 0.5 && rect.height > 0.5)
  if (visible.length === 0) {
    const fallback = range.getBoundingClientRect()
    return {
      left: fallback.left,
      top: fallback.top,
      width: fallback.width,
      height: fallback.height,
    }
  }
  const first = visible[0]!
  // Keep rects belonging to the same visual column as the selection start (prevents cross-spread jumps).
  const columnGapThreshold = 80
  let colMinLeft = first.left
  let colMaxRight = first.right
  let minTop = first.top
  let maxBottom = first.bottom
  for (let i = 1; i < visible.length; i++) {
    const rect = visible[i]!
    const horizontallyNear = rect.left <= colMaxRight + columnGapThreshold
      && rect.right >= colMinLeft - columnGapThreshold
    if (!horizontallyNear) continue
    colMinLeft = Math.min(colMinLeft, rect.left)
    colMaxRight = Math.max(colMaxRight, rect.right)
    minTop = Math.min(minTop, rect.top)
    maxBottom = Math.max(maxBottom, rect.bottom)
  }
  return {
    left: first.left,
    top: minTop,
    width: first.width,
    height: Math.max(first.height, maxBottom - minTop),
  }
}

function themeStyles(
  background: string,
  foreground: string,
  heading: string,
  selectionBg: string,
  selectionColor: string,
) {
  return {
    body: {
      background,
      color: foreground,
      'line-height': '1.9',
      'font-family': '"Newsreader Variable", "Noto Serif SC", "Songti SC", serif',
      padding: '0 3%',
      '-webkit-font-smoothing': 'antialiased',
      'user-select': 'text',
    },
    p: { 'margin-bottom': '1.1em' },
    'h1, h2, h3': { color: heading },
    a: { color: foreground },
    '::selection': {
      background: selectionBg,
      color: selectionColor,
    },
  }
}

function mapToc(items: NavItem[]): TocItem[] {
  return items.map((item) => ({
    id: item.id,
    href: item.href,
    label: item.label.trim() || '未命名章节',
    children: mapToc(item.subitems ?? []),
  }))
}

function findTocByHref(items: TocItem[], href: string): TocItem | null {
  const normalized = normalizeHref(href)
  for (const item of items) {
    const itemHref = normalizeHref(item.href)
    if (itemHref === normalized || normalized.endsWith(`/${itemHref}`) || itemHref.endsWith(`/${normalized}`)) {
      return item
    }
    const nested = findTocByHref(item.children, href)
    if (nested) return nested
  }
  return null
}

function normalizeHref(href: string): string {
  return href.split('#')[0]?.replace(/^\.?\//, '') ?? ''
}

function withTimeout<T>(promise: Promise<T>, timeoutMs: number, message: string): Promise<T> {
  if (timeoutMs <= 0) return promise
  return new Promise<T>((resolve, reject) => {
    const timer = globalThis.setTimeout(() => reject(new Error(message)), timeoutMs)
    promise.then(
      (value) => {
        globalThis.clearTimeout(timer)
        resolve(value)
      },
      (error) => {
        globalThis.clearTimeout(timer)
        reject(error)
      },
    )
  })
}

interface MutableBook {
  ready: Promise<unknown>
  on?: (event: string, listener: (...args: unknown[]) => void) => void
  off?: (event: string, listener: (...args: unknown[]) => void) => void
  archive?: {
    zip?: {
      file: (path: string) => { name: string; async: (type: string) => Promise<unknown> } | null
      files?: Record<string, { name: string; async: (type: string) => Promise<unknown> }>
    }
    getBlob?: (url: string, mimeType?: string) => Promise<Blob> | undefined
    getText?: (url: string, encoding?: string) => Promise<string> | undefined
    getBase64?: (url: string, mimeType?: string) => Promise<string> | undefined
  }
  resources?: {
    assets?: Array<{ href?: string; type?: string }>
    urls?: string[]
  }
  replacements?: () => Promise<unknown>
  loadNavigation?: (...args: unknown[]) => Promise<unknown>
  navigation?: { toc: NavItem[] }
  opening?: { resolve: (value: unknown) => void }
}

/**
 * Patches well-known epubjs hang points on real-world Chinese EPUBs:
 * 1) Avoids eager JSZip decompression of multi-MB embedded font files (.ttf/.otf/.woff) before first paint.
 * 2) Guards Archive path decoding against literal '%' URIError and case/slash mismatches.
 * 3) Ensures broken CSS or malformed toc.ncx never leaves book.ready / book.opened unresolved.
 */
function hardenEpubBook(rawBook: Book): void {
  const book = rawBook as unknown as MutableBook

  if (book.archive && typeof book.archive.getText === 'function') {
    const archive = book.archive
    const baseGetText = book.archive.getText
    const resolveZipEntry = (url: string) => {
      const zip = archive.zip
      if (!zip) return null
      const stripped = url.startsWith('/') ? url.slice(1) : url
      const candidates = new Set<string>()
      try {
        candidates.add(decodeURIComponent(stripped))
      } catch {
        // Filenames with literal '%' would otherwise throw URIError and stall book.opened forever.
      }
      candidates.add(stripped)
      candidates.add(stripped.replace(/^\/+/, ''))
      for (const candidate of candidates) {
        const direct = zip.file(candidate)
        if (direct) return direct
      }
      if (zip.files) {
        const lowerTargets = new Set([...candidates].map((c) => c.toLowerCase()))
        for (const [name, entry] of Object.entries(zip.files)) {
          if (lowerTargets.has(name.toLowerCase())) return entry
        }
      }
      return null
    }

    const originalGetText = baseGetText.bind(archive)
    archive.getText = (url: string, encoding?: string) => {
      try {
        const direct = originalGetText(url, encoding)
        if (direct) return direct
      } catch {
        // Fall through to tolerant lookup.
      }
      const entry = resolveZipEntry(url)
      return entry ? (entry.async('string') as Promise<string>) : undefined
    }

    if (typeof archive.getBlob === 'function') {
      const originalGetBlob = archive.getBlob.bind(archive)
      archive.getBlob = (url: string, mimeType?: string) => {
        try {
          const direct = originalGetBlob(url, mimeType)
          if (direct) return direct
        } catch {
          // Fall through to tolerant lookup.
        }
        const entry = resolveZipEntry(url)
        if (!entry) return undefined
        return (entry.async('uint8array') as Promise<Uint8Array>).then(
          (bytes) => new Blob([bytes as BlobPart], { type: mimeType || 'application/octet-stream' }),
        )
      }
    }

    if (typeof archive.getBase64 === 'function') {
      const originalGetBase64 = archive.getBase64.bind(archive)
      archive.getBase64 = (url: string, mimeType?: string) => {
        try {
          const direct = originalGetBase64(url, mimeType)
          if (direct) return direct
        } catch {
          // Fall through to tolerant lookup.
        }
        const entry = resolveZipEntry(url)
        if (!entry) return undefined
        return (entry.async('base64') as Promise<string>).then(
          (data) => `data:${mimeType || 'application/octet-stream'};base64,${data}`,
        )
      }
    }
  }

  if (typeof book.loadNavigation === 'function') {
    const originalLoadNavigation = book.loadNavigation.bind(book)
    book.loadNavigation = (...args: unknown[]) =>
      Promise.resolve()
        .then(() => originalLoadNavigation(...args))
        .catch((error) => {
          console.warn('EPUB navigation failed to load, continuing without TOC', error)
          book.navigation = { toc: [] }
          return book.navigation
        })
  }

  if (typeof book.replacements === 'function') {
    const originalReplacements = book.replacements.bind(book)
    book.replacements = () => {
      if (book.resources?.assets && book.resources?.urls) {
        const keptAssets = book.resources.assets.filter((item) => !isFontAsset(item.href, item.type))
        if (keptAssets.length !== book.resources.assets.length) {
          book.resources.assets = keptAssets
          book.resources.urls = keptAssets
            .map((item) => item.href)
            .filter((href): href is string => typeof href === 'string')
        }
      }
      return Promise.resolve()
        .then(() => originalReplacements())
        .catch((error) => {
          console.warn('EPUB resource replacement failed, continuing with raw resources', error)
          return []
        })
    }
  }
}

function isFontAsset(href?: string, mimeType?: string): boolean {
  if (mimeType && (mimeType.startsWith('font/') || mimeType.includes('font') || mimeType.includes('opentype'))) {
    return true
  }
  return Boolean(href && FONT_ASSET_PATTERN.test(href))
}

function waitForBookReady(rawBook: Book): Promise<unknown> {
  const book = rawBook as unknown as MutableBook
  if (typeof book.on !== 'function' || typeof book.off !== 'function') {
    return book.ready
  }
  return new Promise((resolve, reject) => {
    const onOpenFailed = (err: unknown) => {
      book.off?.('openFailed', onOpenFailed)
      reject(err instanceof Error ? err : new Error('电子书文件解析失败，请检查文件是否完整'))
    }
    book.on?.('openFailed', onOpenFailed)
    book.ready.then(
      (value) => {
        book.off?.('openFailed', onOpenFailed)
        resolve(value)
      },
      (error) => {
        book.off?.('openFailed', onOpenFailed)
        reject(error)
      },
    )
  })
}

function displayWithGuard(rendition: Rendition, target: string | undefined, timeoutMs: number): Promise<unknown> {
  const guarded = new Promise((resolve, reject) => {
    const onDisplayError = (err: unknown) => {
      rendition.off('displayError', onDisplayError)
      reject(err instanceof Error ? err : new Error('渲染书页失败'))
    }
    rendition.on('displayError', onDisplayError)
    rendition.display(target).then(
      (value) => {
        rendition.off('displayError', onDisplayError)
        resolve(value)
      },
      (error) => {
        rendition.off('displayError', onDisplayError)
        reject(error)
      },
    )
  })
  return withTimeout(guarded, timeoutMs, '渲染书页超时，请重试')
}

function extractSurroundingContext(
  doc: Document | null | undefined,
  range: Range,
): { beforeContext?: string; afterContext?: string } {
  if (!doc?.body) return {}
  try {
    const beforeRange = doc.createRange()
    beforeRange.selectNodeContents(doc.body)
    beforeRange.setEnd(range.startContainer, range.startOffset)
    const rawBefore = beforeRange.toString().replace(/\s+/g, ' ').trim()
    const beforeContext = rawBefore
      ? (rawBefore.length > 300 ? rawBefore.slice(-300) : rawBefore)
      : undefined

    const afterRange = doc.createRange()
    afterRange.selectNodeContents(doc.body)
    afterRange.setStart(range.endContainer, range.endOffset)
    const rawAfter = afterRange.toString().replace(/\s+/g, ' ').trim()
    const afterContext = rawAfter
      ? (rawAfter.length > 200 ? rawAfter.slice(0, 200) : rawAfter)
      : undefined

    return { beforeContext, afterContext }
  } catch {
    return {}
  }
}
