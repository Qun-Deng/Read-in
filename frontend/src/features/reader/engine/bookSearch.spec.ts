import type { Book } from 'epubjs'
import { expect, it, vi } from 'vitest'
import { searchBook } from './bookSearch'

function sample(html: string[]) {
  const sections = html.map((markup, index) => ({
    index, href: String(index), linear: true, load: vi.fn(),
    document: new DOMParser().parseFromString(markup, 'text/html'),
    cfiFromRange: (range: Range) => range.toString(),
  }))
  const book = { load: vi.fn(), spine: { each: sections.forEach.bind(sections) } } as unknown as Book
  return { sections, book }
}

it('matches literals across inline tags but not across paragraphs', async () => {
  const { book } = sample(['<p>甲 a.<em>B</em> 乙</p><p>a.</p><p>B</p><script>a.B</script>'])
  const result = await searchBook(book, 'a.B', null, new AbortController().signal, () => '开篇')
  expect(result.hits).toEqual([{ title: '开篇', spineIndex: 1, cfi: 'a.B', before: '甲 ', match: 'a.B', after: ' 乙' }])
})

it('skips an unanchored current chapter and never loads later ones', async () => {
  const { book, sections } = sample(['<p>前文</p>', '<p>中间</p>', '<p>后文</p>'])
  const result = await searchBook(book, '文', { cfi: 'start', percentage: 50, spineIndex: 2, chapterTitle: '中间' },
    new AbortController().signal, () => '章节')
  expect(result.incomplete).toBe(true)
  expect(result.hits).toHaveLength(1)
  expect(sections[2].load).not.toHaveBeenCalled()
})

it('bounds frequent results and respects cancellation', async () => {
  const { book } = sample(['<p>' + '字'.repeat(201) + '</p>'])
  const abort = new AbortController()
  const result = await searchBook(book, '字', null, abort.signal, () => '')
  expect(result.truncated).toBe(true)
  expect(result.hits).toHaveLength(200)
  abort.abort()
  expect((await searchBook(book, '字', null, abort.signal, () => '')).hits).toHaveLength(0)
})
