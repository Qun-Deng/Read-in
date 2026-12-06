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

test('stops a live stream on request or drawer close', async ({ page }) => {
  // A buffered route.fulfill cannot keep a response open after the first token.
  await page.addInitScript(() => {
    const original = window.fetch
    window.fetch = async (input, init) => {
      if (!(input instanceof Request) || !input.url.endsWith('/chat/stream')) return original(input, init)
      const data = new ReadableStream({
        start(controller) {
          controller.enqueue(new TextEncoder().encode('event:token\ndata:{"text":"尚未完成"}\n\n'))
          input.signal.addEventListener('abort', () => {
            const root = document.documentElement
            root.dataset.aborts = String(Number(root.dataset.aborts ?? 0) + 1)
            controller.error(input.signal.reason)
          }, { once: true })
        },
      })
      return new Response(data, { headers: { 'Content-Type': 'text/event-stream' } })
    }
  })
  await openChapter(page)
  const dialog = page.getByRole('dialog')
  await dialog.getByText('回顾整章').click()
  await expect(dialog.getByText('尚未完成')).toBeVisible()
  await dialog.getByText('停止生成').click()
  await expect(page.locator('html')).toHaveAttribute('data-aborts', '1')
  await expect(dialog.getByText('尚未完成')).toHaveCount(0)
  await dialog.getByText('重试').click()
  await expect(dialog.getByText('尚未完成')).toBeVisible()
  await dialog.getByRole('button', { name: '关闭章节回顾' }).click()
  await expect(page.locator('html')).toHaveAttribute('data-aborts', '2')
})

test('reuses a timed-out request and never links a different spine', async ({ page }) => {
  await openChapter(page)
  const ids: string[] = []
  await page.route('**/api/books/7/chat/stream', route => {
    const { requestId } = route.request().postDataJSON()
    ids.push(requestId)
    const done = {
      requestId,
      sessionId: 5,
      answer: '已完成',
      citations: [{
        label: 'C2',
        chapterTitle: '另一章',
        spineIndex: 3,
        excerpt: '未读内容',
        chunkId: 99,
        chunkIndex: 10,
      }],
    }
    return route.fulfill({
      contentType: 'text/event-stream',
      body: ids.length === 1
        ? 'event:error\ndata:{"code":504,"message":"timeout"}\n\n'
        : 'event:done\ndata:' + JSON.stringify(done) + '\n\n',
    })
  })
  const dialog = page.getByRole('dialog')
  await dialog.getByText('回顾整章').click()
  await expect(dialog.getByRole('alert')).toContainText('生成超时')
  await dialog.getByRole('button', { name: '重试' }).click()
  await expect(dialog.getByText('已完成')).toBeVisible()
  expect(ids).toEqual([expect.any(String), ids[0]])
  await expect(dialog.getByText('未读内容')).toHaveCount(0)
  await expect(dialog.getByText('回到本章开头')).toHaveCount(0)
  await dialog.getByLabel('我的想法').fill('换一个问题')
  await dialog.getByText('回顾整章').click()
  await expect.poll(() => ids.length).toBe(3)
  expect(ids[2]).not.toBe(ids[0])
})
