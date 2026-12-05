import ePub, { type Book, type Location, type NavItem, type Rendition } from 'epubjs'

import type { ReaderTheme } from '../useReaderPreferences'

export interface ReaderLocation {
  cfi: string
  percentage: number
}

export interface ReaderTocItem {
  id: string
  href: string
  label: string
  children: ReaderTocItem[]
}

export interface ReaderEngineEvents {
  onRelocated: (location: ReaderLocation) => void
}

export class EpubReaderEngine {
  private book: Book | null = null
  private rendition: Rendition | null = null
  private theme: ReaderTheme = 'paper'
  private fontSize = 100

  constructor(private readonly events: ReaderEngineEvents) {}

  async open(
    container: HTMLElement,
    data: ArrayBuffer,
    initialCfi?: string | null,
  ): Promise<ReaderTocItem[]> {
    this.destroy()
    const book = ePub(data)
    this.book = book
    await book.ready

    const rendition = book.renderTo(container, {
      width: '100%',
      height: '100%',
      flow: 'paginated',
      spread: 'auto',
      minSpreadWidth: 900,
      allowScriptedContent: false,
    })
    this.rendition = rendition
    this.registerThemes(rendition)
    rendition.on('relocated', (location: Location) => this.handleRelocated(location))

    try {
      await rendition.display(initialCfi || undefined)
    } catch {
      await rendition.display()
    }

    await book.locations.generate(1200)
    this.applyTypography()

    const current = rendition.currentLocation()
    if (current && !Array.isArray(current)) {
      this.handleRelocated({ start: current, end: current, atStart: false, atEnd: false })
    }
    return mapToc(book.navigation.toc)
  }

  async goTo(target: string): Promise<void> {
    await this.rendition?.display(target)
  }

  async next(): Promise<void> {
    await this.rendition?.next()
  }

  async previous(): Promise<void> {
    await this.rendition?.prev()
  }

  setTheme(theme: ReaderTheme): void {
    this.theme = theme
    this.rendition?.themes.select(theme)
  }

  setFontSize(fontSize: number): void {
    this.fontSize = fontSize
    this.applyTypography()
  }

  destroy(): void {
    this.rendition?.destroy()
    this.book?.destroy()
    this.rendition = null
    this.book = null
  }

  private registerThemes(rendition: Rendition): void {
    rendition.themes.register('paper', {
      body: {
        background: '#f7f3e9',
        color: '#242923',
        'line-height': '1.85',
        'padding': '0 4%',
      },
      'p': { 'margin-bottom': '1.1em' },
      'h1, h2, h3': { color: '#1e2a23' },
      'a': { color: '#9b4c2d' },
    })
    rendition.themes.register('sage', {
      body: {
        background: '#e7eee7',
        color: '#253129',
        'line-height': '1.85',
        'padding': '0 4%',
      },
      'p': { 'margin-bottom': '1.1em' },
      'h1, h2, h3': { color: '#203129' },
      'a': { color: '#486d5c' },
    })
    rendition.themes.register('night', {
      body: {
        background: '#202521',
        color: '#d8ddd5',
        'line-height': '1.85',
        'padding': '0 4%',
      },
      'p': { 'margin-bottom': '1.1em' },
      'h1, h2, h3': { color: '#f0eadf' },
      'a': { color: '#d7a071' },
    })
    this.rendition?.themes.select(this.theme)
  }

  private applyTypography(): void {
    this.rendition?.themes.select(this.theme)
    this.rendition?.themes.fontSize(`${this.fontSize}%`)
  }

  private handleRelocated(location: Location): void {
    const cfi = location.start?.cfi
    if (!cfi) {
      return
    }
    const generated = this.book?.locations?.percentageFromCfi(cfi) ?? -1
    const percentage = Number.isFinite(generated) && generated >= 0
      ? generated * 100
      : (location.start.percentage || 0) * 100
    this.events.onRelocated({
      cfi,
      percentage: Math.min(100, Math.max(0, Math.round(percentage * 100) / 100)),
    })
  }
}

function mapToc(items: NavItem[]): ReaderTocItem[] {
  return items.map((item) => ({
    id: item.id,
    href: item.href,
    label: item.label.trim() || '未命名章节',
    children: mapToc(item.subitems ?? []),
  }))
}
