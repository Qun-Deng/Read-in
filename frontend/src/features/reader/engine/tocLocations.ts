import type { Book } from 'epubjs'
import type { TocItem } from './EpubEngine'

type Section = ReturnType<Book['spine']['get']>

export function locationIndex(book: Book, cfi: string): number | undefined {
  // epub.js 0.3 declares DOM Location, but returns a zero-based number or -1.
  const index = book.locations.locationFromCfi(cfi) as unknown as number
  return Number.isInteger(index) && index >= 0 && index < book.locations.length() ? index : undefined
}

function resolveSection(book: Book, path: string): Section | undefined {
  if (!path) return
  const section = book.spine.get(path)
  if (section) return section
  const nav = book.packaging?.navPath || book.packaging?.ncxPath || ''
  const relative = new URL(path, new URL(nav, 'https://epub.invalid/')).pathname.slice(1)
  return book.spine.get(relative)
}

// A single spine document may contain many TOC targets. Capture fragments while
// epub.js walks the book, before Locations.process unloads each document.
export async function indexToc(
  book: Book,
  items: TocItem[],
  generate: boolean,
  isCurrent: () => boolean,
): Promise<Record<string, number>> {
  const targets = new Map<Section, Map<string, string>>()
  const cfis = new Map<string, string>()
  function visit(nodes: TocItem[]): void {
    for (const item of nodes) {
      try {
        const [path, fragment] = item.href.split('#')
        const section = resolveSection(book, path)
        if (section?.cfiBase && section.linear !== false) {
          if (fragment) {
            if (!targets.has(section)) targets.set(section, new Map())
            targets.get(section)!.set(item.href, decodeURIComponent(fragment))
          } else {
            cfis.set(item.href, `epubcfi(${section.cfiBase}!/4)`)
          }
        }
      } catch {
        // An invalid TOC link should not suppress its children or break pagination.
      }
      visit(item.children)
    }
  }
  visit(items)

  function capture(doc: Document, section: Section): void {
    const fragments = targets.get(section)
    if (!fragments) return
    for (const [href, id] of fragments) {
      try {
        const anchor = doc.getElementById(id)
        if (anchor) cfis.set(href, section.cfiFromElement(anchor))
      } catch {
        // A broken fragment must not interrupt generation for other sections.
      }
    }
    targets.delete(section)
  }
  for (const section of targets.keys()) {
    if (section.document) capture(section.document, section)
  }
  if (generate) {
    const hook = book.spine.hooks?.content
    hook?.register(capture)
    try {
      await book.locations.generate(1_000)
    } finally {
      hook?.deregister(capture)
    }
  } else {
    // Upgrade a legacy cache without regenerating locations or touching the rendered view.
    for (const section of targets.keys()) {
      if (!isCurrent()) return {}
      try {
        const doc = await book.load(section.url)
        if (isCurrent()) capture(doc as Document, section)
      } catch {
        // Leave unresolved fragment pages blank.
      }
    }
  }

  const indices: Record<string, number> = Object.create(null)
  if (!isCurrent()) return indices
  for (const [href, cfi] of cfis) {
    try {
      const index = locationIndex(book, cfi)
      if (index !== undefined) indices[href] = index
    } catch {
      // Some EPUBs contain IDs that cannot be represented as a CFI.
    }
  }
  return indices
}
