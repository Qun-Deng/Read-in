import { EpubCFI, type Book } from 'epubjs'
import type Section from 'epubjs/types/section'
import type { RelocateEvent } from './EpubEngine'

export interface TextHit {
  cfi: string
  spineIndex: number
  title: string
  before: string
  match: string
  after: string
}

const MAX_HITS = 200

// Clip the text before matching, so neither excerpts nor hit counts expose the rest of the chapter.
function* paragraphs(doc: Document, boundary: Range | null) {
  const body = doc.querySelector('body')
  if (!body) return
  const walker = doc.createTreeWalker(body, NodeFilter.SHOW_TEXT)
  let parent: Element | null = null
  let text = ''
  let spans: { node: Text; offset: number }[] = []
  for (let node = walker.nextNode() as Text | null; node; node = walker.nextNode() as Text | null) {
    if (boundary && boundary.comparePoint(node, 0) > 0) break
    if (node.parentElement?.closest('script, style, noscript, [hidden]')) continue
    const block = node.parentElement?.closest('p, li, div, blockquote, h1, h2, h3, h4, h5, h6, td, section') ?? body
    if (block !== parent && spans.length) {
      yield { text, spans }
      text = ''
      spans = []
    }
    parent = block
    spans.push({ node, offset: text.length })
    if (boundary?.endContainer === node) {
      text += node.data.slice(0, boundary.endOffset)
      break
    }
    text += node.data
  }
  if (spans.length) yield { text, spans }
}

export async function searchBook(book: Book, query: string, limit: RelocateEvent | null,
    signal: AbortSignal, titleFor: (href: string) => string) {
  const hits: TextHit[] = []
  const sections: Section[] = []
  let incomplete = false
  const needle = query.trim()
  if (!needle) return { hits, incomplete, truncated: false }
  const pattern = new RegExp(needle.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'), 'giu')
  book.spine.each((section: Section) => {
    if (section.linear !== false && (!limit || section.index < limit.spineIndex)) sections.push(section)
  })

  for (const section of sections) {
    if (signal.aborted) break
    const spineIndex = section.index + 1
    try {
      await section.load(book.load.bind(book))
      if (signal.aborted) break
      const doc = section.document
      let boundary: Range | null = null
      if (limit && spineIndex === limit.spineIndex) {
        if (limit.visibleEnd) {
          const endpoint = new EpubCFI(limit.visibleEnd)
          if (endpoint.spinePos === section.index) boundary = endpoint.toRange(doc)
        }
        if (!boundary || !doc.querySelector('body')?.contains(boundary.endContainer)) {
          incomplete = true
          continue
        }
      }
      const title = titleFor(section.href) || '第 ' + spineIndex + ' 节'
      for (const { text, spans } of paragraphs(doc, boundary)) {
        let span = 0
        for (const match of text.matchAll(pattern)) {
          if (hits.length === MAX_HITS) return { hits, incomplete, truncated: true }
          const start = match.index!
          const end = start + match[0].length
          const range = doc.createRange()
          while (spans[span + 1] && spans[span + 1].offset <= start) span++
          range.setStart(spans[span].node, start - spans[span].offset)
          while (spans[span + 1] && spans[span + 1].offset < end) span++
          range.setEnd(spans[span].node, end - spans[span].offset)
          hits.push({
            cfi: section.cfiFromRange(range), title, spineIndex, match: match[0],
            before: (start > 32 ? '…' : '') + text.slice(Math.max(0, start - 32), start),
            after: text.slice(end, end + 38) + (end + 38 < text.length ? '…' : ''),
          })
        }
      }
    } catch {
      incomplete = true
    }
    if (section.index % 6 === 5) await new Promise(resolve => setTimeout(resolve, 0))
  }
  return { hits, incomplete, truncated: false }
}
