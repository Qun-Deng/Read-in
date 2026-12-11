export type MarkdownInline =
  | { type: 'text'; text: string }
  | { type: 'strong'; children: MarkdownInline[] }
  | { type: 'em'; children: MarkdownInline[] }
  | { type: 'del'; children: MarkdownInline[] }
  | { type: 'code'; text: string }
  | { type: 'link'; text: string; href: string }
  | { type: 'citation'; label: string }
  | { type: 'break' }

export type MarkdownBlock =
  | { type: 'heading'; level: 1 | 2 | 3 | 4; children: MarkdownInline[] }
  | { type: 'paragraph'; children: MarkdownInline[] }
  | { type: 'list'; ordered: boolean; start: number; items: MarkdownInline[][] }
  | { type: 'blockquote'; blocks: MarkdownBlock[] }
  | { type: 'code'; lang: string; content: string }
  | { type: 'table'; headers: MarkdownInline[][]; rows: MarkdownInline[][][] }
  | { type: 'hr' }

const HEADING_RE = /^(#{1,6})\s+(.+?)\s*#*\s*$/
const HR_RE = /^(?:[-*_]\s*){3,}$/
const UNORDERED_ITEM_RE = /^\s*[-*+•]\s+(.*)$/
const ORDERED_ITEM_RE = /^\s*(\d+)\.\s+(.*)$/
const FENCE_RE = /^```([\w+-]*)\s*$/
const BLOCKQUOTE_RE = /^>\s?(.*)$/
const TABLE_SEP_RE = /^\s*\|?(?:\s*:?-{3,}:?\s*\|)+\s*:?-{3,}:?\s*\|?\s*$/
const CITATION_RE = /^\[([CNR][1-9]\d{0,3})]/
const LINK_RE = /^\[([^\]\n]+)\]\((https?:\/\/[^\s)]+)\)/

function isBlockStarter(line: string, nextLine?: string): boolean {
  const trimmed = line.trim()
  if (!trimmed) return true
  if (FENCE_RE.test(trimmed)) return true
  if (HEADING_RE.test(trimmed)) return true
  if (HR_RE.test(trimmed)) return true
  if (BLOCKQUOTE_RE.test(trimmed)) return true
  if (UNORDERED_ITEM_RE.test(line)) return true
  if (ORDERED_ITEM_RE.test(line)) return true
  if (nextLine !== undefined && isTableStart(line, nextLine)) return true
  return false
}

function isTableStart(line: string, nextLine: string): boolean {
  return line.includes('|') && TABLE_SEP_RE.test(nextLine)
}

function splitTableRow(line: string): string[] {
  let trimmed = line.trim()
  if (trimmed.startsWith('|')) trimmed = trimmed.slice(1)
  if (trimmed.endsWith('|')) trimmed = trimmed.slice(0, -1)
  return trimmed.split('|').map((cell) => cell.trim())
}

/** Parses Markdown text into a safe, CJK-friendly AST without producing raw HTML. */
export function parseMarkdown(source: string): MarkdownBlock[] {
  if (!source) return []
  const lines = source.replace(/\r\n?/g, '\n').split('\n')
  const blocks: MarkdownBlock[] = []
  let i = 0

  while (i < lines.length) {
    const line = lines[i]!
    const trimmed = line.trim()

    if (!trimmed) {
      i++
      continue
    }

    // Fenced code block
    const fence = FENCE_RE.exec(trimmed)
    if (fence) {
      const lang = fence[1] ?? ''
      const codeLines: string[] = []
      i++
      while (i < lines.length && !FENCE_RE.test(lines[i]!.trim())) {
        codeLines.push(lines[i]!)
        i++
      }
      if (i < lines.length) i++ // consume closing fence
      blocks.push({ type: 'code', lang, content: codeLines.join('\n') })
      continue
    }

    // Heading
    const heading = HEADING_RE.exec(trimmed)
    if (heading) {
      const level = Math.min(heading[1]!.length, 4) as 1 | 2 | 3 | 4
      blocks.push({ type: 'heading', level, children: parseInline(heading[2]!) })
      i++
      continue
    }

    // Horizontal rule
    if (HR_RE.test(trimmed)) {
      blocks.push({ type: 'hr' })
      i++
      continue
    }

    // Blockquote
    if (BLOCKQUOTE_RE.test(trimmed)) {
      const quoteLines: string[] = []
      while (i < lines.length) {
        const current = lines[i]!.trim()
        const match = BLOCKQUOTE_RE.exec(current)
        if (!match) break
        quoteLines.push(match[1]!)
        i++
      }
      blocks.push({ type: 'blockquote', blocks: parseMarkdown(quoteLines.join('\n')) })
      continue
    }

    // Table
    if (i + 1 < lines.length && isTableStart(line, lines[i + 1]!)) {
      const headers = splitTableRow(line).map((cell) => parseInline(cell))
      i += 2 // skip header + separator
      const rows: MarkdownInline[][][] = []
      while (i < lines.length) {
        const rowLine = lines[i]!.trim()
        if (!rowLine || !rowLine.includes('|')) break
        const cells = splitTableRow(rowLine)
        // Normalize cell count to header count
        while (cells.length < headers.length) cells.push('')
        rows.push(cells.slice(0, headers.length).map((cell) => parseInline(cell)))
        i++
      }
      blocks.push({ type: 'table', headers, rows })
      continue
    }

    // Unordered list
    if (UNORDERED_ITEM_RE.test(line)) {
      const items: MarkdownInline[][] = []
      while (i < lines.length) {
        const match = UNORDERED_ITEM_RE.exec(lines[i]!)
        if (!match) break
        const itemLines = [match[1]!]
        i++
        while (i < lines.length && lines[i]!.trim() && !isBlockStarter(lines[i]!, lines[i + 1])) {
          itemLines.push(lines[i]!.trim())
          i++
        }
        items.push(parseInlineLines(itemLines))
      }
      blocks.push({ type: 'list', ordered: false, start: 1, items })
      continue
    }

    // Ordered list
    const orderedFirst = ORDERED_ITEM_RE.exec(line)
    if (orderedFirst) {
      const start = Number(orderedFirst[1]) || 1
      const items: MarkdownInline[][] = []
      while (i < lines.length) {
        const match = ORDERED_ITEM_RE.exec(lines[i]!)
        if (!match) break
        const itemLines = [match[2]!]
        i++
        while (i < lines.length && lines[i]!.trim() && !isBlockStarter(lines[i]!, lines[i + 1])) {
          itemLines.push(lines[i]!.trim())
          i++
        }
        items.push(parseInlineLines(itemLines))
      }
      blocks.push({ type: 'list', ordered: true, start, items })
      continue
    }

    // Paragraph (consume consecutive non-block-starter lines)
    const paraLines: string[] = [line]
    i++
    while (i < lines.length && !isBlockStarter(lines[i]!, lines[i + 1])) {
      paraLines.push(lines[i]!)
      i++
    }
    blocks.push({ type: 'paragraph', children: parseInlineLines(paraLines) })
  }

  return blocks
}

function parseInlineLines(lines: string[]): MarkdownInline[] {
  const result: MarkdownInline[] = []
  lines.forEach((line, index) => {
    if (index > 0) result.push({ type: 'break' })
    result.push(...parseInline(line))
  })
  return result
}

function findClosingDelimiter(text: string, from: number, delimiter: string): number {
  let cursor = from
  while (cursor < text.length) {
    const idx = text.indexOf(delimiter, cursor)
    if (idx === -1) return -1
    // Skip escaped delimiter
    if (idx > 0 && text[idx - 1] === '\\') {
      cursor = idx + delimiter.length
      continue
    }
    return idx
  }
  return -1
}

export function parseInline(text: string, depth = 0): MarkdownInline[] {
  if (!text) return []
  if (depth > 6) return [{ type: 'text', text }]

  const nodes: MarkdownInline[] = []
  let buffer = ''
  let i = 0

  const flush = () => {
    if (buffer) {
      nodes.push({ type: 'text', text: buffer })
      buffer = ''
    }
  }

  while (i < text.length) {
    const ch = text[i]!

    // Escaped markdown punctuation
    if (ch === '\\' && i + 1 < text.length && '*_`~[]()\\'.includes(text[i + 1]!)) {
      buffer += text[i + 1]!
      i += 2
      continue
    }

    // Inline code `...`
    if (ch === '`') {
      const close = text.indexOf('`', i + 1)
      if (close > i + 1) {
        flush()
        nodes.push({ type: 'code', text: text.slice(i + 1, close) })
        i = close + 1
        continue
      }
    }

    // Citation marker [N1] / [R2] / [C3]
    if (ch === '[') {
      const cite = CITATION_RE.exec(text.slice(i))
      if (cite) {
        flush()
        nodes.push({ type: 'citation', label: cite[1]! })
        i += cite[0].length
        continue
      }

      // Safe http/https link [label](url)
      const link = LINK_RE.exec(text.slice(i))
      if (link) {
        flush()
        nodes.push({ type: 'link', text: link[1]!, href: link[2]! })
        i += link[0].length
        continue
      }
    }

    // Strong: **...** or __...__ (CJK-friendly, also supports ** 标题 ** with inner spaces)
    if ((ch === '*' && text[i + 1] === '*') || (ch === '_' && text[i + 1] === '_')) {
      const delim = text.slice(i, i + 2)
      const close = findClosingDelimiter(text, i + 2, delim)
      if (close > i + 2) {
        const inner = text.slice(i + 2, close).trim()
        if (inner.length > 0) {
          flush()
          nodes.push({ type: 'strong', children: parseInline(inner, depth + 1) })
          i = close + 2
          continue
        }
      }
    }

    // Strikethrough: ~~...~~
    if (ch === '~' && text[i + 1] === '~') {
      const close = findClosingDelimiter(text, i + 2, '~~')
      if (close > i + 2) {
        const inner = text.slice(i + 2, close).trim()
        if (inner.length > 0) {
          flush()
          nodes.push({ type: 'del', children: parseInline(inner, depth + 1) })
          i = close + 2
          continue
        }
      }
    }

    // Emphasis: *...* (single asterisk, not followed by whitespace or another asterisk)
    if (ch === '*' && text[i + 1] !== '*' && text[i + 1] !== ' ') {
      const close = findClosingDelimiter(text, i + 1, '*')
      if (close > i + 1 && text[close - 1] !== ' ' && text[close + 1] !== '*') {
        const inner = text.slice(i + 1, close)
        if (inner.trim().length > 0) {
          flush()
          nodes.push({ type: 'em', children: parseInline(inner, depth + 1) })
          i = close + 1
          continue
        }
      }
    }

    buffer += ch
    i++
  }

  flush()
  return nodes
}
