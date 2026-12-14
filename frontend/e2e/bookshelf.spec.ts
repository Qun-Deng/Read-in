import { expect, test } from '@playwright/test'

const tokenKey = 'readin.auth.token'
const user = { userId: 7, username: 'reader', nickname: 'Reader' }
const books = [
  {
    id: 1,
    title: '夜航西飞',
    author: '柏瑞尔·马卡姆',
    fileName: '夜航西飞.epub',
    fileSize: 2_400_000,
    status: 'READING',
    createdAt: '2026-12-06T08:00:00Z',
  },
  {
    id: 2,
    title: '三体',
    author: '刘慈欣',
    fileName: '三体.epub',
    fileSize: 3_100_000,
    status: 'UNREAD',
    createdAt: '2026-12-05T08:00:00Z',
  },
]

async function authenticate(page: import('@playwright/test').Page): Promise<void> {
  await page.addInitScript((key) => sessionStorage.setItem(key, 'test-jwt'), tokenKey)
  await page.route('**/api/auth/me', (route) => route.fulfill({ json: { code: 200, data: user } }))
}

test('renders the editorial bookshelf and sends search, status and paging queries', async ({ page }, testInfo) => {
  await authenticate(page)
  const queries: URLSearchParams[] = []
  await page.route('**/api/books**', async (route) => {
    expect(route.request().headers().authorization).toBe('Bearer test-jwt')
    const url = new URL(route.request().url())
    if (url.pathname === '/api/books/1') {
      await route.fulfill({
        json: {
          code: 200,
          data: { id: 1, title: books[0]!.title, fileName: books[0]!.fileName },
        },
      })
      return
    }
    if (url.pathname === '/api/books/1/file') {
      await route.fulfill({ status: 404, json: { code: 404, message: 'Book file not found' } })
      return
    }
    if (url.pathname === '/api/books/1/parse-status') {
      await route.fulfill({
        json: {
          code: 200,
          data: { id: 1, bookId: 1, status: 'FAILED', totalChunks: 0, attemptCount: 1 },
        },
      })
      return
    }
    if (url.pathname === '/api/books/1/notes') {
      await route.fulfill({ json: { code: 200, data: { records: [] } } })
      return
    }
    queries.push(url.searchParams)
    const pageNumber = Number(url.searchParams.get('page') || '1')
    const keyword = url.searchParams.get('keyword')
    const status = url.searchParams.get('status')
    const records = keyword
      ? [books[1]]
      : status
        ? [books[0]]
        : pageNumber === 2
          ? [books[1]]
          : books
    await route.fulfill({
      json: {
        code: 200,
        message: 'ok',
        data: {
          records,
          page: pageNumber,
          size: 10,
          total: keyword || status ? 1 : 12,
          pages: keyword || status ? 1 : 2,
        },
      },
    })
  })

  await page.goto('/books')
  await expect(page.getByRole('heading', { name: '我的书架' })).toBeVisible()
  await expect(page.getByRole('heading', { name: '夜航西飞' })).toBeVisible()
  await expect(page.getByText('柏瑞尔·马卡姆')).toBeVisible()
  await expect(page.getByText('2.3 MB')).toBeVisible()
  await expect(page.getByText('共 12 本')).toBeVisible()
  const nav = page.getByRole('navigation', { name: '主导航' })
  for (const label of ['我的书架', '阅读进程']) {
    await expect(nav.getByText(label, { exact: true })).toBeVisible()
  }
  expect(queries[0]?.get('page')).toBe('1')
  expect(queries[0]?.get('size')).toBe('10')

  await expect(page.getByRole('link', { name: '阅读《夜航西飞》' })).toHaveAttribute('href', '/read/1')
  const firstBook = page.getByRole('link', { name: '查看《夜航西飞》' })
  await expect(firstBook).toHaveAttribute('href', '/books/1')
  await firstBook.click()
  await expect(page).toHaveURL(/\/books\/1$/)
  await expect(page.getByRole('heading', { name: '夜航西飞', level: 1 })).toBeVisible()
  await expect(page.getByRole('tab', { name: /划线批注/, selected: true })).toBeVisible()
  await page.getByRole('link', { name: /开始阅读|继续阅读/ }).click()
  await expect(page).toHaveURL(/\/read\/1$/)
  await expect(page.getByRole('heading', { name: '夜航西飞' })).toBeVisible()
  await page.goBack()
  await page.goBack()
  await expect(page.getByRole('heading', { name: '我的书架' })).toBeVisible()

  await page.getByRole('button', { name: '下一页' }).click()
  await expect.poll(() => queries.at(-1)?.get('page')).toBe('2')
  await page.getByRole('button', { name: '上一页' }).click()
  await expect(page.getByRole('button', { name: '1', exact: true })).toHaveAttribute('aria-current', 'page')

  await page.getByPlaceholder('搜索书名').fill('三体')
  await expect.poll(() => queries.at(-1)?.get('keyword')).toBe('三体')
  await expect(page.getByRole('heading', { name: '三体' })).toBeVisible()
  await page.getByRole('button', { name: '清除搜索' }).click()
  await expect(page.getByPlaceholder('搜索书名')).toHaveValue('')
  await expect(page.getByRole('heading', { name: '夜航西飞' })).toBeVisible()

  await page.getByRole('button', { name: '在读', exact: true }).click()
  await expect.poll(() => queries.at(-1)?.get('status')).toBe('READING')
  expect(queries.at(-1)?.get('page')).toBe('1')
  await expect(page.getByRole('button', { name: '在读', exact: true })).toHaveAttribute('aria-pressed', 'true')
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(await page.evaluate(() => window.innerWidth))

  await page.screenshot({ path: testInfo.outputPath('bookshelf.png') })
})

test('returns from reading with the shelf filters, pagination and inner scroll intact', async ({ page }) => {
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.stack ?? error.message))
  await authenticate(page)
  await page.setViewportSize({ width: 1024, height: 720 })
  await page.route('**/api/books**', route => {
    const url = new URL(route.request().url())
    const ok = (data: unknown) => route.fulfill({ json: { code: 200, data } })
    if (url.pathname === '/api/books') {
      const part = Number(url.searchParams.get('page'))
      const records = Array.from({ length: 10 }, (_, i) => ({ ...books[0], title: '阅读 ' + part + '-' + i, id: part * 10 + i }))
      return ok({ records, total: 20, pages: 2, page: part, size: 10 })
    }
    if (url.pathname.endsWith('/file')) return route.fulfill({ path: 'public/night-library.epub' })
    if (url.pathname.endsWith('/notes')) return ok({ records: [] })
    if (url.pathname.endsWith('/parse-status')) return ok({ status: 'READY' })
    if (url.pathname === '/api/books/29') return ok({ id: 29, title: '阅读 2-9' })
    return ok(null)
  })
  await page.goto('/books')
  await page.getByRole('searchbox').fill('阅读')
  await page.waitForRequest(req => new URL(req.url()).searchParams.get('keyword') === '阅读')
  await page.getByRole('button', { name: '在读', exact: true }).click()
  await page.getByRole('button', { name: '下一页' }).click()
  const link = page.getByRole('link', { name: '阅读《阅读 2-9》' })
  await link.scrollIntoViewIfNeeded()
  const scroll = () => page.locator('[data-shell-scroll]').evaluate(el => el.scrollTop)
  const offset = await scroll()
  expect(offset).toBeGreaterThan(0)
  await link.click()
  await expect(page.getByRole('button', { name: '伴读助手', exact: true })).toBeEnabled()
  await page.getByRole('button', { name: '返回书架' }).click()
  await expect(page.getByRole('searchbox')).toHaveValue('阅读')
  await expect(page.getByRole('button', { name: '在读', exact: true })).toHaveAttribute('aria-pressed', 'true')
  await expect(link).toBeVisible()
  await expect.poll(scroll).toBe(offset)
  // A second entry can use the cached book while the new iframe is still being laid out.
  await link.click()
  await page.getByRole('button', { name: '返回书架' }).click()
  await expect(page).toHaveURL(/\/books$/)
  expect(errors).toEqual([])
  await expect(link).toBeVisible()
})

test('shows a quiet empty state without inventing book data', async ({ page }) => {
  await authenticate(page)
  await page.route('**/api/books**', (route) => route.fulfill({
    json: { code: 200, data: { records: [], page: 1, size: 10, total: 0, pages: 0 } },
  }))

  await page.goto('/books')
  await expect(page.getByText('书架还是空的')).toBeVisible()
  await expect(page.getByText('共 0 本')).toBeVisible()
  await expect(page.getByRole('navigation', { name: '书架分页' })).toHaveCount(0)
})

test('uploads, updates and confirms deletion of a book', async ({ page }, testInfo) => {
  await authenticate(page)
  let currentBooks = [books[0]]
  await page.route('**/api/books**', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    const method = request.method()

    if (url.pathname.endsWith('/upload')) {
      expect(request.headers()['content-type']).toContain('multipart/form-data')
      expect(request.postDataBuffer()?.toString('utf8')).toContain('新书.epub')
      await new Promise((resolve) => setTimeout(resolve, 350))
      const uploaded = {
        id: 3,
        title: '新书',
        author: null,
        fileName: '新书.epub',
        fileSize: 2_048,
        status: 'UNREAD',
        createdAt: '2026-12-06T09:00:00Z',
      }
      currentBooks = [uploaded, ...currentBooks]
      await route.fulfill({ json: { code: 200, data: uploaded } })
      return
    }

    const statusMatch = url.pathname.match(/\/api\/books\/(\d+)\/status$/)
    if (statusMatch) {
      const id = Number(statusMatch[1])
      const status = request.postDataJSON().status
      const updated = { ...currentBooks.find((book) => book.id === id)!, status }
      currentBooks = currentBooks.map((book) => book.id === id ? updated : book)
      await route.fulfill({ json: { code: 200, data: updated } })
      return
    }

    const deleteMatch = url.pathname.match(/\/api\/books\/(\d+)$/)
    if (method === 'DELETE' && deleteMatch) {
      const id = Number(deleteMatch[1])
      currentBooks = currentBooks.filter((book) => book.id !== id)
      await route.fulfill({ json: { code: 200, data: null } })
      return
    }

    await route.fulfill({
      json: {
        code: 200,
        data: {
          records: currentBooks,
          page: 1,
          size: 10,
          total: currentBooks.length,
          pages: currentBooks.length > 0 ? 1 : 0,
        },
      },
    })
  })

  await page.goto('/books')
  await expect(page.getByRole('heading', { name: '夜航西飞' })).toBeVisible()
  const chooserPromise = page.waitForEvent('filechooser')
  await page.getByRole('button', { name: '上传书籍', exact: true }).click()
  const chooser = await chooserPromise
  await chooser.setFiles({
    name: '新书.epub',
    mimeType: 'application/epub+zip',
    buffer: Buffer.from([0x50, 0x4b, 0x03, 0x04]),
  })
  await expect(page.getByRole('button', { name: /上传中/ })).toBeVisible()
  await expect(page.getByRole('heading', { name: '新书' })).toBeVisible()
  await expect(page.getByText('已上传《新书》')).toBeVisible()

  const statusTrigger = page.getByRole('button', { name: '更改《新书》的阅读状态' })
  await statusTrigger.click()
  await page.getByRole('menuitemradio', { name: '已读' }).click()
  await expect(statusTrigger).toContainText('已读')

  await statusTrigger.click()
  await page.getByRole('menuitem', { name: '删除' }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog).toBeVisible()
  await expect(dialog).toContainText('《新书》')
  await page.waitForTimeout(220)
  await page.screenshot({ path: testInfo.outputPath('delete-confirm.png') })
  await dialog.getByRole('button', { name: '取消' }).click()
  await expect(dialog).toHaveCount(0)
  await expect(page.getByRole('heading', { name: '新书' })).toBeVisible()

  await statusTrigger.click()
  await page.getByRole('menuitem', { name: '删除' }).click()
  await page.getByRole('dialog').getByRole('button', { name: '删除' }).click()
  await expect(page.getByRole('heading', { name: '新书' })).toHaveCount(0)
  await expect(page.getByText('已删除《新书》')).toBeVisible()
})
