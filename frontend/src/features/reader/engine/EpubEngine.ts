import ePub, { type Book, type Contents, type Location, type NavItem, type Rendition } from 'epubjs'

import { loadCachedLocations, saveCachedLocations } from './locationsCache'
import { indexToc, locationIndex } from './tocLocations'

export type ReaderTheme = 'paper' | 'antique' | 'night'
export type HighlightColor = 'YELLOW' | 'BLUE' | 'GREEN' | 'RED'

export interface OpenOptions {
  initialCfi?: string | null
  initialSpine?: number | null
  cacheKey?: string
  timeoutMs?: number
  onStage?: (stage: 'opening' | 'rendering') => void
}

const DEFAULT_OPEN_TIMEOUT_MS = 20_000
const FONT_ASSET_PATTERN = /\.(?:ttf|otf|woff2?|eot)(?:$|[?#])/i

export const HIGHLIGHT_COLORS: Record<HighlightColor, string> = {
  YELLOW: 'rgba(232, 190, 74, 0.36)',
  BLUE: 'rgba(94, 146, 198, 0.30)',
  GREEN: 'rgba(95, 168, 118, 0.30)',
  RED: 'rgba(212, 106, 98, 0.30)',
}

export interface RelocateEvent {
  cfi: string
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
  private baseIndex: number | undefined
  private baseTotal = 0
  private tocIndices: Record<string, number> = {}
  private reflowFrame: number | undefined
  private reflowing = false
  private progressSuppressed = false
  private destroyed = false
  private theme: ReaderTheme = 'paper'
  private fontPx = 18

  async open(
    source: string | ArrayBuffer,
    container: HTMLElement,
    initialOrOptions?: string | null | OpenOptions,
  ): Promise<void> {
    if (this.book) this.destroy()
    this.destroyed = false
    this.lastLocation = null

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
        this.registerContentDocument(document)
      })
      rendition.on('relocated', this.handleRelocated)
      rendition.on('selected', this.handleSelected)

      options.onStage?.('rendering')
      const initialTarget = this.resolveInitialTarget(book, options)
      await this.displayInitialPage(book, rendition, initialTarget, timeoutMs)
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

  getToc(): TocItem[] {
    return mapToc(this.book?.navigation.toc ?? [])
  }

  getTocPageMap(): Record<string, number> {
    const pages: Record<string, number> = Object.create(null)
    if (!this.baseTotal) return pages
    const scale = this.pageScale()
    for (const href in this.tocIndices) {
      pages[href] = scale.pageAt(this.tocIndices[href])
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
    // epub.js emits relocated more than once while a font reflow settles. Keep
    // marking those events as layout-only until the reader navigates again.
    this.progressSuppressed = Boolean(this.rendition && this.lastLocation)
    if (this.lastLocation && this.baseIndex !== undefined) {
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
    this.baseIndex = undefined
    this.baseTotal = 0
    this.tocIndices = {}
    this.locationsReadyCallbacks.clear()
    this.relocateCallbacks.clear()
    this.selectCallbacks.clear()
    this.contentPointerCallbacks.clear()
    this.highlightedRanges.clear()
    for (const document of this.contentDocuments) {
      document.removeEventListener('keydown', this.handleContentKeydown, true)
      document.removeEventListener('pointerdown', this.handleContentPointerDown, true)
    }
    this.contentDocuments.clear()
    window.removeEventListener('keydown', this.handleWindowKeydown, true)
    if (this.rendition) {
      this.rendition.off('relocated', this.handleRelocated)
      this.rendition.off('selected', this.handleSelected)
      this.rendition.destroy()
    }
    this.book?.destroy()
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

  // Only the displayed page grid scales. Progress and all anchors stay on the original locations.
  private pageScale() {
    const scale = (this.fontPx / 18) ** 1.35
    const totalPages = Math.max(1, Math.round(this.baseTotal * scale))
    const pageAt = (index: number) => index > 0 && index === this.baseTotal - 1
      ? totalPages
      : Math.min(totalPages, Math.round(index * scale) + 1)
    return { totalPages, pageAt }
  }

  private publishLocation(position: RelocateEvent, layoutOnly = false): void {
    if (this.baseTotal && this.book && !layoutOnly) {
      this.baseIndex = locationIndex(this.book, position.cfi)
      const fraction = this.book.locations.percentageFromCfi(position.cfi)
      if (Number.isFinite(fraction) && fraction >= 0) {
        position = { ...position, percentage: Math.min(100, Math.round(fraction * 10_000) / 100) }
      }
    }
    this.lastLocation = position
    const event = { ...position, layoutOnly }
    if (this.baseIndex !== undefined) {
      const { pageAt, totalPages } = this.pageScale()
      event.page = pageAt(this.baseIndex)
      event.totalPages = totalPages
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
      this.publishLocation({ ...anchor, ...chapter }, true)
      return
    }
    if (!sameSpine) this.progressSuppressed = false
    this.cancelReflow()
    const pageAnchorExcerpt = this.extractPageAnchorExcerpt(cfi)
    this.publishLocation({
      cfi,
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

  private extractPageAnchorExcerpt(startCfi: string): string | undefined {
    try {
      const contentsList = (this.rendition?.getContents() as unknown as Contents[] | undefined) ?? []
      if (!Array.isArray(contentsList) || contentsList.length === 0) return undefined
      for (const contents of contentsList) {
        try {
          const doc = contents.document
          if (!doc?.body) continue
          const range = contents.range(startCfi)
          if (range) {
            const after = doc.createRange()
            after.selectNodeContents(doc.body)
            after.setStart(range.startContainer, range.startOffset)
            const normalized = normalizeExcerpt(after.toString(), 220)
            if (normalized) return normalized
          }
        } catch {
          // Fall back to visible body excerpt below.
        }
      }
      const fallbackText = contentsList[0]?.document?.body?.textContent ?? ''
      return normalizeExcerpt(fallbackText, 220)
    } catch {
      return undefined
    }
  }

  private readonly handleContentKeydown = (event: KeyboardEvent): void => {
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
    if (document.querySelector('dialog[open]')) return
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

function normalizeExcerpt(text: string, maxLength: number): string | undefined {
  const collapsed = text.replace(/\s+/g, ' ').trim()
  if (!collapsed) return undefined
  return collapsed.length > maxLength ? collapsed.slice(0, maxLength) : collapsed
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
