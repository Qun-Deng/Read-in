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

test('renders the editorial bookshelf and sends search, status and paging queries', async ({ page, isMobile }, testInfo) => {
  test.skip(isMobile, 'This stage is intentionally desktop-only.')
  await authenticate(page)
  const queries: URLSearchParams[] = []
  await page.route('**/api/books**', async (route) => {
    expect(route.request().headers().authorization).toBe('Bearer test-jwt')
    const url = new URL(route.request().url())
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

  await page.goto('/')
  await expect(page.getByRole('heading', { name: '我的书架' })).toBeVisible()
  await expect(page.getByRole('heading', { name: '夜航西飞' })).toBeVisible()
  await expect(page.getByText('柏瑞尔·马卡姆')).toBeVisible()
  await expect(page.getByText('2.3 MB')).toBeVisible()
  await expect(page.getByText('共 12 本')).toBeVisible()
  const nav = page.getByRole('navigation', { name: '主导航' })
  for (const label of ['我的书架', '全部笔记', '阅读统计', '画像与计划']) {
    await expect(nav.getByText(label, { exact: true })).toBeVisible()
  }
  expect(queries[0]?.get('page')).toBe('1')
  expect(queries[0]?.get('size')).toBe('10')

  const firstBook = page.getByRole('link', { name: '打开《夜航西飞》' })
  await expect(firstBook).toHaveAttribute('href', '/read/1')
  await firstBook.click()
  await expect(page).toHaveURL(/\/read\/1$/)
  await expect(page.getByRole('heading', { name: '阅读器' })).toBeVisible()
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

test('shows a quiet empty state without inventing book data', async ({ page, isMobile }) => {
  test.skip(isMobile, 'This stage is intentionally desktop-only.')
  await authenticate(page)
  await page.route('**/api/books**', (route) => route.fulfill({
    json: { code: 200, data: { records: [], page: 1, size: 10, total: 0, pages: 0 } },
  }))

  await page.goto('/')
  await expect(page.getByText('书架还是空的')).toBeVisible()
  await expect(page.getByText('共 0 本')).toBeVisible()
  await expect(page.getByRole('navigation', { name: '书架分页' })).toHaveCount(0)
})
