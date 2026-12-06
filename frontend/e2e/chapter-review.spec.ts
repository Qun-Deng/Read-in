import { expect, test, type Page } from '@playwright/test'

async function openChapter(page: Page, status = 'READY') {
  await page.addInitScript(() => sessionStorage.setItem('readin.auth.token', 'test-jwt'))
  await page.route('**/api/auth/me', route => route.fulfill({
    json: { code: 200, data: { userId: 7, username: 'reader' } },
  }))
  await page.route('**/api/books/7**', route => {
    const path = new URL(route.request().url()).pathname
    const responses: Record<string, unknown> = {
      '/api/books/7': { id: 7, title: '窗边的时间' },
      '/api/books/7/url': { url: 'http://127.0.0.1:5173/fixture/book.opf' },
      '/api/books/7/parse-status': { status },
      '/api/books/7/notes': { records: [] },
    }
    return route.fulfill({ json: { code: 200, data: responses[path] ?? null } })
  })
  // Exercise epub.js with an unpacked, two-spine EPUB rather than mocking its relocation event.
  await page.route('**/fixture/book.opf', route => route.fulfill({
    contentType: 'application/oebps-package+xml',
    body: `<?xml version="1.0"?>
      <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
        <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
          <dc:identifier id="uid">test-book</dc:identifier><dc:title>窗边的时间</dc:title><dc:language>zh</dc:language>
        </metadata>
        <manifest>
          <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
          <item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>
          <item id="b" href="b.xhtml" media-type="application/xhtml+xml"/>
        </manifest>
        <spine><itemref idref="a"/><itemref idref="b"/></spine>
      </package>`,
  }))
  await page.route('**/fixture/*.xhtml', route => {
    const file = route.request().url().split('/').pop()
    const body = file === 'nav.xhtml'
      ? '<nav epub:type="toc"><ol><li><a href="a.xhtml">序</a></li><li><a href="b.xhtml">第二章 雨声</a></li></ol></nav>'
      : file === 'a.xhtml' ? '<h1>序</h1><p>清晨，车站的钟响了。</p>'
        : '<h1>第二章 雨声</h1><p>我把钟收进抽屉，改用窗外的雨声计时。</p>'
    return route.fulfill({
      contentType: 'application/xhtml+xml',
      body: `<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>时间</title></head><body>${body}</body></html>`,
    })
  })
  await page.goto('/read/7?spine=2')
  await page.getByRole('button', { name: 'AI 伴读' }).click({ timeout: 12000 })
  await expect(page.getByRole('dialog')).toContainText('第二章 雨声')
}

test('reviews the displayed chapter and links only verified excerpts', async ({ page }, info) => {
  await openChapter(page)
  const requestBodies: unknown[] = []
  await page.route('**/api/books/7/chat/stream', route => {
    const body = route.request().postDataJSON()
    requestBodies.push(body)
    const result = {
      requestId: body.requestId, sessionId: 33,
      answer: '把钟收进抽屉后，雨声成了新的刻度。[C1] 你觉得这段时间过得更快，还是更慢？',
      citations: [{ label: 'C1', chunkId: 93, chapterTitle: '第二章 雨声', spineIndex: 2, chunkIndex: 4,
        excerpt: '我把钟收进抽屉，改用窗外的雨声计时。' }],
    }
    return route.fulfill({
      contentType: 'text/event-stream',
      body: 'event:token\ndata:{"text":"把钟"}\n\nevent:done\ndata:' + JSON.stringify(result) + '\n\n',
    })
  })
  const dialog = page.getByRole('dialog')
  await dialog.getByLabel('我的想法').fill('为什么把钟收起来？')
  await dialog.getByRole('button', { name: '回顾整章' }).click()
  await expect(dialog.getByRole('blockquote')).toContainText('雨声计时')
  expect(requestBodies).toEqual([{ question: '为什么把钟收起来？', reviewSpineIndex: 2, requestId: expect.any(String) }])
  expect(await dialog.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true)
  await page.screenshot({ path: info.outputPath('chapter.png'), scale: 'css' })
  await dialog.getByText('回到本章开头').click()
  await expect(dialog).toHaveCount(0)
})

test('does not offer generation for an unready index', async ({ page }) => {
  await openChapter(page, 'INDEXING')
  await expect(page.getByRole('dialog')).toContainText('书籍解析中')
  await expect(page.getByText('回顾整章')).toHaveCount(0)
  await page.keyboard.press('Escape')
  await expect(page.getByRole('dialog')).toHaveCount(0)
})
