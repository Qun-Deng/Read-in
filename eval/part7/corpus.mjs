import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { createRequire } from 'node:module'
import { readFileSync, readdirSync, statSync, writeFileSync, mkdirSync } from 'node:fs'
import { join, posix } from 'node:path'
import { homedir } from 'node:os'

const require = createRequire(new URL('../../frontend/package.json', import.meta.url))
export const manifest = JSON.parse(readFileSync(new URL('manifest.json', import.meta.url)))
export const readers = JSON.parse(readFileSync(new URL('readers.json', import.meta.url)))
export const home = join(process.env.LOCALAPPDATA || join(homedir(), '.local', 'share'), 'Read-in', manifest.version)
export const sha = bytes => createHash('sha256').update(bytes).digest('hex')

export function verify(book, bytes) {
  assert.equal(bytes.length, book.bytes, book.id + ': size mismatch')
  assert.equal(sha(bytes), book.sha256, book.id + ': SHA-256 mismatch')
}

// Never identify an edition by its filename or OPF title.
function locate(book, source) {
  const pinned = join(home, book.id + '.epub')
  if (!source) return readFileSync(pinned)
  for (const name of readdirSync(source)) {
    if (!/\.epub$/i.test(name)) continue
    const file = join(source, name)
    const stat = statSync(file)
    if (!stat.isFile() || stat.size !== book.bytes) continue
    const bytes = readFileSync(file)
    if (sha(bytes) === book.sha256) return bytes
  }
  throw new Error(book.id + ': exact edition not found')
}

function makeCfi(doc, base, node, start, end, spineIndex) {
  const EpubCFI = require('epubjs/lib/epubcfi').default
  const range = doc.createRange()
  range.setStart(node, start)
  range.setEnd(node, end)
  const value = new EpubCFI(range, base).toString()
  const parsed = new EpubCFI(value)
  // Use epub.js's DOM walker: jsdom XPath scans every sibling in long single-file books.
  doc.evaluate = undefined
  const back = parsed.toRange(doc)
  assert.equal(parsed.spinePos + 1, spineIndex)
  assert.ok(back && back.startContainer === node && back.startOffset === start &&
    back.endContainer === node && back.endOffset === end, 'CFI round-trip failed: ' + spineIndex)
  return value
}

async function mapBook(book, bytes, window) {
  const zip = await require('jszip').loadAsync(bytes, { checkCRC32: true })
  const EpubCFI = require('epubjs/lib/epubcfi').default
  const parser = new window.DOMParser()
  const xml = async path => {
    const mime = /\.html?$/i.test(path) ? 'text/html' : 'application/xml'
    const doc = parser.parseFromString(await zip.file(path).async('string'), mime)
    assert.ok(!doc.querySelector('parsererror'), book.id + ': invalid XML: ' + path)
    return doc
  }
  const opfPath = (await xml('META-INF/container.xml')).querySelector('rootfile').getAttribute('full-path')
  const opf = await xml(opfPath)
  const spine = opf.querySelector('spine')
  const pkgIndex = Array.from(spine.parentNode.children).indexOf(spine)
  const resolve = (from, href) => posix.normalize(posix.join(posix.dirname(from), decodeURIComponent(href)))
  const items = new Map(Array.from(opf.querySelectorAll('manifest > item'), el =>
    [el.id, resolve(opfPath, el.getAttribute('href'))]))
  const sections = Array.from(spine.querySelectorAll('itemref'), (el, i) => ({
    index: i + 1, path: items.get(el.getAttribute('idref')),
    base: new EpubCFI().generateChapterComponent(pkgIndex, i, el.getAttribute('id')),
  }))
  assert.equal(sections.length, book.spines)
  const ncxPath = items.get(spine.getAttribute('toc'))
  const ncx = await xml(ncxPath)
  const toc = Array.from(ncx.getElementsByTagNameNS('*', 'navPoint'), el => {
    const [path, fragment] = el.getElementsByTagNameNS('*', 'content')[0].getAttribute('src').split('#')
    const section = sections.find(s => s.path === resolve(ncxPath, path))
    assert.ok(section, book.id + ': NCX target not in spine')
    return { index: section.index, fragment, label: el.getElementsByTagNameNS('*', 'text')[0].textContent.trim() }
  })
  assert.equal(toc.length, book.toc)
  // Use eligible paragraph text, not ZIP bytes or the number of XHTML files, as the position scale.
  const paragraphs = []
  let total = 0
  for (const s of sections) {
    if (!book.bodyRanges.some(([lo, hi]) => s.index >= lo && s.index <= hi)) continue
    const doc = await xml(s.path)
    const first = book.firstBodyId && doc.getElementById(book.firstBodyId)
    if (book.firstBodyId) assert.ok(first, book.id + ': missing first body heading')
    const walker = doc.createTreeWalker(doc.documentElement, window.NodeFilter.SHOW_TEXT)
    let ordinal = 0
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      ordinal++
      if (first && !(first.compareDocumentPosition(node) & window.Node.DOCUMENT_POSITION_FOLLOWING)) continue
      if (!node.parentElement.closest('p,li,blockquote,pre') || node.parentElement.closest('script,style,nav')) continue
      const length = node.data.trim().length
      if (length < 16) continue
      total += length
      paragraphs.push({ section: s, ordinal, total })
    }
  }
  assert.ok(paragraphs.length > 100, book.id + ': not enough text positions')
  const positions = {}
  for (const [username, profile] of Object.entries(readers)) {
    const percent = profile.books[book.id]
    if (!percent) continue
    const last = paragraphs.findIndex(p => p.total >= Math.ceil(total * percent / 100))
    const notes = []
    let cached, doc, walker, ordinal, node
    // Keep highlights strictly before the page boundary; never seed private text in held-out books.
    const count = book.split === 'holdout' ? 0 : Math.min(last, 20)
    for (let j = 0; j <= count; j++) {
      const p = paragraphs[Math.floor((j + 1) * last / (count + 1))]
      const s = p.section
      if (cached !== s) {
        doc = await xml(s.path)
        walker = doc.createTreeWalker(doc.documentElement, window.NodeFilter.SHOW_TEXT)
        cached = s
        ordinal = 0
      }
      while (ordinal < p.ordinal) { node = walker.nextNode(); ordinal++ }
      if (j === count) {
        const end = node.data.trimEnd().length
        positions[username] = { percent, spine: s.index, ordinal, offset: end,
          cfi: makeCfi(doc, s.base, node, end, end, s.index), notes }
      } else {
        const start = node.data.length - node.data.trimStart().length
        const quote = Array.from(node.data.trim()).slice(0, 36).join('')
        notes.push({ spine: s.index, quote, cfi: makeCfi(doc, s.base, node, start, start + quote.length, s.index) })
      }
    }
  }
  return { id: book.id, sha256: book.sha256, sections, toc, positions }
}

export async function prepare(source) {
  const { JSDOM } = require('jsdom')
  const { window } = new JSDOM('')
  mkdirSync(home, { recursive: true, mode: 0o700 })
  try {
    for (const book of manifest.books) {
      const bytes = locate(book, source)
      verify(book, bytes)
      const mapping = JSON.stringify(await mapBook(book, bytes, window))
      const hash = sha(mapping)
      if (book.mapSha256) assert.equal(hash, book.mapSha256, book.id + ': mapping drift')
      if (source) writeFileSync(join(home, book.id + '.epub'), bytes, { mode: 0o600 })
      writeFileSync(join(home, book.id + '.json'), mapping, { mode: 0o600 })
      console.log(book.id, 'verified', book.spines, book.toc, hash)
    }
  } finally { window.close() }
}
