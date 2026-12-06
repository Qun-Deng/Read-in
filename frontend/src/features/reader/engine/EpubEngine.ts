import ePub, { type Book, type Contents, type Location, type NavItem, type Rendition } from 'epubjs'

export type ReaderTheme = 'paper' | 'antique' | 'night'

export interface RelocateEvent {
  cfi: string
  percentage: number
}

export interface TocItem {
  id: string
  href: string
  label: string
  children: TocItem[]
}

type RelocateCallback = (event: RelocateEvent) => void

export class EpubEngine {
  private book: Book | null = null
  private rendition: Rendition | null = null
  private relocateCallbacks = new Set<RelocateCallback>()
  private contentDocuments = new Set<Document>()
  private theme: ReaderTheme = 'paper'
  private fontPx = 18

  async open(url: string, container: HTMLElement, initialCfi?: string | null): Promise<void> {
    this.destroy()
    const book = ePub(url)
    this.book = book
    await book.ready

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

    try {
      await rendition.display(initialCfi || undefined)
    } catch {
      await rendition.display()
    }
    const contents = rendition.getContents()
    const currentContents = Array.isArray(contents) ? contents : [contents]
    for (const content of currentContents) this.registerContentDocument(content.document)
    window.addEventListener('keydown', this.handleWindowKeydown, true)
    await book.locations.generate(1_000)
    this.applyReaderStyles()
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

  destroy(): void {
    this.relocateCallbacks.clear()
    for (const document of this.contentDocuments) {
      document.removeEventListener('keydown', this.handleContentKeydown, true)
    }
    this.contentDocuments.clear()
    window.removeEventListener('keydown', this.handleWindowKeydown, true)
    if (this.rendition) {
      this.rendition.off('relocated', this.handleRelocated)
      this.rendition.destroy()
    }
    this.book?.destroy()
    this.rendition = null
    this.book = null
  }

  private readonly handleRelocated = (location: Location): void => {
    const cfi = location.start?.cfi
    if (!cfi) return
    const generated = this.book?.locations?.percentageFromCfi(cfi) ?? -1
    const percentage = Number.isFinite(generated) && generated >= 0
      ? generated * 100
      : (location.start.percentage || 0) * 100
    const event = {
      cfi,
      percentage: Math.min(100, Math.max(0, Math.round(percentage * 100) / 100)),
    }
    for (const callback of this.relocateCallbacks) callback(event)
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

  private readonly handleWindowKeydown = (event: KeyboardEvent): void => {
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
