import { expect, test } from '@playwright/test'

const book = { id: 7, title: '夜的图书馆', status: 'READING', fileName: 'night.epub', fileSize: 5107 }
const citation = { label: 'C1', type: 'PASSAGE', refId: 10, bookId: 7, bookTitle: book.title,
  chapterTitle: '第一章 夜间的书架', spineIndex: 1, excerpt: '只记问题，不记答案。' }
const now = '2026-12-14T10:00:00Z'
const note = { id: 101, bookId: 7, quoteText: citation.excerpt, chapterTitle: citation.chapterTitle,
  color: 'BLUE', cfiRange: 'epubcfi(/6/2!/4/2/1:0)', createdAt: now, updatedAt: now }

test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => sessionStorage.setItem('readin.auth.token', 'reader'))
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/books/7/file') return route.fulfill({ path: 'public/night-library.epub', contentType: 'application/epub+zip' })
    const data: Record<string, unknown> = {
      '/api/auth/me': { userId: 7, username: 'reader' },
      '/api/books/7': book,
      '/api/books/7/parse-status': { status: 'READY' },
      '/api/books/7/notes': { records: [], total: 0, pages: 0 },
      '/api/agent/mcp/status': [],
    }
    return route.fulfill({ json: { code: 200, data: data[path] ?? null } })
  })
})

test('finds a highlight beyond the loaded notes, recovers from a network error and clears filters', async ({ page }) => {
  let attempts = 0
  await page.route('**/api/books/7/materials?*', route => {
    if (!attempts++) return route.abort()
    const params = new URL(route.request().url()).searchParams
    const matches = !params.get('q') || note.quoteText.includes(params.get('q')!)
    return route.fulfill({ json: { code: 200, data: {
      chapters: [citation.chapterTitle], emptyBook: false,
      results: { records: matches ? [{ note, favorite: false }] : [], total: matches ? 1 : 0, pages: 1 },
    } } })
  })
  await page.goto('/books/7?tab=materials')
  await page.getByRole('button', { name: '重试' }).click()
  await expect(page.getByText(citation.excerpt)).toBeVisible()
  await page.getByRole('searchbox').fill('不存在')
  await expect(page.getByText('没有符合条件的资料')).toBeVisible()
  await page.getByRole('button', { name: '清空筛选' }).click()
  await expect(page.getByText(citation.excerpt)).toBeVisible()
})

test('edits a grounded response, retries the same save and returns to the original EPUB chapter', async ({ page }) => {
  const saves: { saveId: string; requestId: string; content: string }[] = []
  let turns = 0
  let requestId = ''
  const reflection = { id: 19, bookId: 7, bookTitle: book.title, content: '我想留下的是提问的方式。',
    spineIndex: null, chapterTitle: null, createdAt: now, updatedAt: now }
  await page.route('**/api/agent/stream**', route => {
    turns++
    requestId = route.request().postDataJSON().requestId
    const result = { sessionId: 33, requestId, scopeLevel: 'READ_SO_FAR', spoilerGuard: true,
      content: '登记簿留下的是问题。[C1]', citations: [citation], actions: [] }
    return route.fulfill({ contentType: 'text/event-stream', body: 'event:done\ndata:' + JSON.stringify(result) + '\n\n' })
  })
  await page.route('**/api/books/7/reflections/from-answer', route => {
    saves.push(route.request().postDataJSON())
    if (saves.length === 1) return route.abort()
    return route.fulfill({ json: { code: 200, data: reflection } })
  })
  await page.route('**/api/books/7/reflections/19', route => route.fulfill({ json: { code: 200, data: reflection } }))
  await page.route('**/api/reflections/19/sources', route => route.fulfill({ json: { code: 200, data: [citation] } }))
  await page.goto('/read/7')
  await page.getByRole('button', { name: '伴读助手' }).click()
  await page.getByPlaceholder('向这本书提问').fill('这本登记簿记了什么？')
  await page.getByRole('button', { name: '发送', exact: true }).click()
  await page.getByRole('button', { name: '整理成札记' }).click()
  const editor = page.getByRole('dialog', { name: '写下读后札记' })
  await expect(editor.locator('textarea')).toHaveValue('登记簿留下的是问题。[C1]')
  await editor.getByRole('button', { name: '取消' }).click()
  expect(saves).toHaveLength(0)
  await page.getByRole('button', { name: '整理成札记' }).click()
  await editor.locator('textarea').fill(reflection.content)
  const save = editor.getByRole('button', { name: '保存', exact: true })
  await save.click()
  await expect(editor.getByRole('alert')).toBeVisible()
  await save.click()
  await page.getByRole('link', { name: '查看已保存札记' }).click()
  expect(turns).toBe(1)
  expect(saves).toHaveLength(2)
  expect(saves[0]).toEqual({ saveId: expect.any(String), requestId, content: reflection.content })
  expect(saves[1]).toEqual(saves[0])
  await page.reload()
  await expect(page.getByText(reflection.content)).toBeVisible()
  await page.getByRole('button', { name: '查看来源' }).click()
  await expect(page.getByText(citation.excerpt)).toBeVisible()
  await page.getByRole('link', { name: '回看原文（章级定位）' }).click()
  await expect(page).toHaveURL(/\/read\/7\?spine=1/)
  await expect(page.frameLocator('iframe').first().locator('h1')).toHaveText(citation.chapterTitle)
})
