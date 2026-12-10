import ePub, { type Book, type Contents, type Location, type NavItem, type Rendition } from 'epubjs'

import { loadCachedLocations, saveCachedLocations } from './locationsCache'

export type ReaderTheme = 'paper' | 'antique' | 'night'
export type HighlightColor = 'YELLOW' | 'BLUE' | 'GREEN' | 'RED'

export interface OpenOptions {
  initialCfi?: string | null
  initialSpine?: number | null
  cacheKey?: string
  timeoutMs?: number
}

const DEFAULT_OPEN_TIMEOUT_MS = 20_000

export const HIGHLIGHT_COLORS: Record<HighlightColor, string> = {
  YELLOW: 'rgba(234, 197, 79, 0.35)',
  BLUE: 'rgba(104, 155, 208, 0.30)',
  GREEN: 'rgba(108, 178, 128, 0.30)',
  RED: 'rgba(216, 108, 108, 0.30)',
}

export interface RelocateEvent {
  cfi: string
  percentage: number
  spineIndex: number
  chapterTitle: string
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
  private selectCallbacks = new Set<SelectCallback>()
  private contentPointerCallbacks = new Set<ContentPointerCallback>()
  private contentDocuments = new Set<Document>()
  private highlightedRanges = new Set<string>()
  private lastLocation: Location | null = null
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

    try {
      await withTimeout(book.ready, timeoutMs, '打开电子书超时，请重试')
      if (this.destroyed || this.book !== book) return

      const rendition = book.renderTo(container, {
        width: '100%',
        height: '100%',
        flow: 'paginated',
        spread: 'auto',
        minSpreadWidth: 960,
        allowScriptedContent: false,
      })
      this.rendition = rendition
      this.registerThemes(rendition)
      rendition.hooks.content.register(({ document }: Contents) => {
        this.registerContentDocument(document)
      })
      rendition.on('relocated', this.handleRelocated)
      rendition.on('selected', this.handleSelected)

      const initialTarget = this.resolveInitialTarget(book, options)
      try {
        await withTimeout(rendition.display(initialTarget), timeoutMs, '渲染书页超时，请重试')
      } catch (error) {
        if (!initialTarget || this.destroyed || this.book !== book) throw error
        await withTimeout(rendition.display(), timeoutMs, '渲染书页超时，请重试')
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
    await this.rendition?.next()
  }

  async prev(): Promise<void> {
    await this.rendition?.prev()
  }

  async goTo(target: string): Promise<void> {
    await this.rendition?.display(target)
  }

  async goToSpine(spineIndex: number): Promise<void> {
    if (!Number.isInteger(spineIndex) || spineIndex < 1) return
    const section = this.book?.spine.get(spineIndex - 1)
    if (section?.href) {
      await this.rendition?.display(section.href)
    }
  }

  getToc(): TocItem[] {
    return mapToc(this.book?.navigation.toc ?? [])
  }

  setFontSize(px: number): void {
    this.fontPx = Math.min(22, Math.max(14, px))
    this.applyReaderStyles()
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
    this.lastLocation = null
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

  private async hydrateLocations(book: Book, cacheKey?: string): Promise<void> {
    try {
      if (cacheKey) {
        const cached = await loadCachedLocations(cacheKey)
        if (this.destroyed || this.book !== book) return
        if (cached) {
          book.locations.load(cached)
          if (this.lastLocation) this.handleRelocated(this.lastLocation)
          return
        }
      }
      await book.locations.generate(1_000)
      if (this.destroyed || this.book !== book) return
      if (cacheKey) {
        const serialized = book.locations.save()
        if (serialized) void saveCachedLocations(cacheKey, serialized)
      }
      if (this.lastLocation) this.handleRelocated(this.lastLocation)
    } catch (error) {
      if (!this.destroyed) {
        console.warn('Background EPUB location generation failed', error)
      }
    }
  }

  private readonly handleRelocated = (location: Location): void => {
    const cfi = location.start?.cfi
    if (!cfi) return
    this.lastLocation = location
    const generated = this.book?.locations?.percentageFromCfi(cfi) ?? -1
    const percentage = Number.isFinite(generated) && generated >= 0
      ? generated * 100
      : (location.start.percentage || 0) * 100
    const event = {
      cfi,
      spineIndex: location.start.index + 1,
      chapterTitle: findTocByHref(this.getToc(), location.start.href)?.label ?? '',
      percentage: Math.min(100, Math.max(0, Math.round(percentage * 100) / 100)),
    }
    for (const callback of this.relocateCallbacks) callback(event)
  }

  private readonly handleSelected = (cfiRange: string, contents: Contents): void => {
    const selection = contents.window.getSelection()
    const selectedRange = selection && selection.rangeCount > 0 && !selection.isCollapsed
      ? selection.getRangeAt(0)
      : null
    const range = selectedRange ?? contents.range(cfiRange)
    const quoteText = range.toString().trim()
    if (!quoteText) return
    const resolvedCfiRange = selectedRange ? contents.cfiFromRange(range) : cfiRange

    const selectionRect = range.getBoundingClientRect()
    const frameElement = contents.document.defaultView?.frameElement
    const frameRect = frameElement instanceof Element ? frameElement.getBoundingClientRect() : null
    const event: SelectionEvent = {
      cfiRange: resolvedCfiRange,
      quoteText,
      chapterTitle: this.chapterTitleFor(contents),
      x: (frameRect?.left ?? 0) + selectionRect.left,
      y: (frameRect?.top ?? 0) + selectionRect.top,
      width: selectionRect.width,
      height: selectionRect.height,
    }
    for (const callback of this.selectCallbacks) callback(event)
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

  private readonly handleContentPointerDown = (): void => {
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
    rendition.themes.register('paper', themeStyles('#FCFBF9', '#2C2A28', '#1A1918'))
    rendition.themes.register('antique', themeStyles('#F3F1EC', '#2C2A28', '#1A1918'))
    rendition.themes.register('night', themeStyles('#18181B', '#E8E4DB', '#F3F1EC'))
    rendition.themes.select(this.theme)
  }

  private applyReaderStyles(): void {
    this.rendition?.themes.fontSize(`${this.fontPx}px`)
    this.rendition?.themes.select(this.theme)
  }
}

function themeStyles(background: string, foreground: string, heading: string) {
  return {
    body: {
      background,
      color: foreground,
      'line-height': '1.9',
      'font-family': '"Newsreader Variable", "Noto Serif SC", "Songti SC", serif',
      padding: '0 3%',
    },
    p: { 'margin-bottom': '1.1em' },
    'h1, h2, h3': { color: heading },
    a: { color: foreground },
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
