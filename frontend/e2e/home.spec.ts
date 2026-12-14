import { expect, test } from '@playwright/test'
import { readFile } from 'node:fs/promises'

const home = {
  continueReading: [
    { bookId: 1, title: '夜航西飞', author: '柏瑞尔·马卡姆', status: 'READING', progressPercent: 64.5, lastReadAt: '2026-12-07T08:00:00Z' },
    { bookId: 2, title: '三体', author: '刘慈欣', status: 'READING', progressPercent: 12, lastReadAt: '2026-12-05T08:00:00Z' },
    { bookId: 3, title: '看不见的城市', author: null, status: 'UNREAD', progressPercent: null, lastReadAt: null },
  ],
  rhythm: { todaySeconds: 1500, weekSeconds: 9000, activeDaysThisWeek: 5, streakDays: 4 },
  counts: { books: 3, notes: 28, reflections: 4, concepts: 17, links: 9 },
  recentNotes: [
    { id: 11, bookId: 1, bookTitle: '夜航西飞', chapterTitle: '第三章', quoteText: '独自飞行，是一种孤独而又完整的体验。', noteContent: '像极了深夜读书', cfiRange: 'epubcfi(/6/8)', color: 'YELLOW', createdAt: '2026-12-07T08:00:00Z' },
    { id: 12, bookId: 2, bookTitle: '三体', chapterTitle: null, quoteText: '给岁月以文明，而不是给文明以岁月。', noteContent: null, cfiRange: 'epubcfi(/6/4)', color: 'BLUE', createdAt: '2026-12-06T08:00:00Z' },
  ],
  latestReflection: { id: 5, bookId: 1, bookTitle: '夜航西飞', spineIndex: 3, chapterTitle: '第三章', content: '读到这里，觉得飞行和阅读一样，都是一个人的远行。', createdAt: '2026-12-07T09:00:00Z' },
  topConcepts: [
    { id: 1, name: '孤独', books: 2, mentions: 6 },
    { id: 2, name: '时间', books: 2, mentions: 4 },
    { id: 3, name: '飞行', books: 1, mentions: 3 },
  ],
  linksThisWeek: 2,
}

test('opens the real sample only on demand, then returns to the refreshed desk', async ({ page }, info) => {
  const sample = await readFile('public/night-library.epub')
  const book = { id: 9, title: '夜的图书馆', fileName: '夜的图书馆.epub', fileSize: sample.length }
  let uploads = 0
  const modelCalls: string[] = []
  await page.addInitScript(() => sessionStorage.setItem('readin.auth.token', 'test-jwt'))
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const path = new URL(route.request().url()).pathname
    const ok = (data: unknown) => route.fulfill({ json: { code: 200, data } })
    if (path === '/api/auth/me') return ok({ userId: 7, username: 'reader' })
    if (path === '/api/home') return ok({
      ...home, rhythm: { todaySeconds: 0, weekSeconds: 0, activeDaysThisWeek: 0, streakDays: 0 },
      counts: { books: uploads, notes: 0, reflections: 0, links: 0, concepts: 0 },
      continueReading: uploads ? [{ bookId: 9, title: book.title, progressPercent: null, status: 'UNREAD', parseStatus: 'INDEXING' }] : [],
      recentNotes: [], latestReflection: null, topConcepts: [], linksThisWeek: 0,
    })
    if (path === '/api/books/upload') {
      expect(route.request().postDataBuffer()?.includes(sample)).toBe(true)
      uploads++
      return ok(book)
    }
    if (path === '/api/books/9/file') return route.fulfill({ contentType: 'application/epub+zip', body: sample })
    if (path === '/api/books/9') return ok(book)
    if (path.endsWith('/parse-status')) return ok({ status: 'INDEXING' })
    if (path.endsWith('/notes')) return ok({ records: [] })
    if (path === '/api/agent/stream') modelCalls.push(path)
    return ok(null)
  })
  await page.setViewportSize({ width: 1024, height: 768 })
  await page.goto('/')
  await expect(page.getByTestId('home-welcome')).toBeVisible()
  await expect(page.getByRole('button', { name: '上传 EPUB' })).toBeVisible()
  await page.getByLabel('选择 EPUB 文件').setInputFiles({ name: 'invalid.txt', mimeType: 'text/plain', buffer: Buffer.from('no') })
  await expect(page.getByRole('alert')).toContainText('EPUB')
  expect(uploads).toBe(0)
  await page.reload()
  await expect(page.getByTestId('home-welcome')).toBeVisible()
  await page.screenshot({ path: info.outputPath('welcome.png') })
  await page.getByRole('button', { name: '打开示例书' }).click()
  await expect(page).toHaveURL(/\/read\/9$/)
  await expect(page.frameLocator('iframe').first().locator('body')).toContainText('夜班管理员林舟')
  await page.getByRole('button', { name: '返回首页' }).click()
  await expect(page.getByTestId('home-continue-link')).toContainText('开始阅读')
  await expect(page.getByText('伴读索引中，可先阅读')).toBeVisible()
  expect(uploads).toBe(1)
  expect(modelCalls).toHaveLength(0)
})

test('shows the reading desk and leads into reading', async ({ page }, info) => {
  await page.addInitScript(() => sessionStorage.setItem('readin.auth.token', 'test-jwt'))
  let homeQuery = ''
  await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
    const url = new URL(route.request().url())
    const path = url.pathname.replace(/^\/api/, '')
    const ok = (data: unknown) => route.fulfill({ json: { code: 200, message: 'ok', data } })
    if (path === '/auth/me') return ok({ userId: 7, username: 'reader' })
    if (path === '/home') {
      homeQuery = url.search
      return ok({ ...home, continueReading: [
        { ...home.continueReading[0], chapterTitle: '第七章 远方的航线', parseStatus: 'READY', spineIndex: 7,
          lastReadAt: new Date(Date.now() - 72 * 3600000).toISOString() },
        ...home.continueReading.slice(1),
      ] })
    }
    if (path === '/plans/active') return ok({ id: 1, version: 1, status: 'ACTIVE', startDate: '2026-12-01', endDate: '2026-12-31', dailyMinutes: 30, sourceProposalId: 1, createdAt: '', updatedAt: '', items: [] })
    return ok(null)
  })

  await page.goto('/')
  await expect(page.getByRole('heading', { name: '阅读首页', level: 1 })).toBeVisible()
  await expect(page.getByText('已连续阅读 4 天')).toBeVisible()
  expect(homeQuery).toMatch(/^\?tz=/)
  await expect(page.getByRole('link', { name: '首页' })).toHaveAttribute('aria-current', 'page')
  await expect(page.getByText('第七章 远方的航线')).toBeVisible()
  await expect(page.getByRole('button', { name: '回顾前文' })).toBeVisible()

  await expect(page.getByTestId('home-continue-link')).toHaveText(/继续阅读/)
  await expect(page.getByRole('progressbar', { name: '夜航西飞 阅读进度' })).toHaveAttribute('aria-valuenow', '65')
  await expect(page.getByText('未开始')).toBeVisible()
  const rhythm = page.getByTestId('home-rhythm')
  await expect(rhythm).toContainText('25 分')
  await expect(rhythm).toContainText('计划每日 30 分')
  await expect(rhythm).toContainText('5 / 7')
  await expect(page.getByText('独自飞行，是一种孤独而又完整的体验。')).toBeVisible()
  await expect(page.getByText('读到这里，觉得飞行和阅读一样')).toBeVisible()
  await expect(page.getByTestId('home-graph')).toContainText('近 7 天新增 2 处关联')
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
  await page.screenshot({ path: info.outputPath('home.png'), fullPage: true })

  await page.getByRole('link', { name: '打开互文图谱' }).click()
  await expect(page).toHaveURL(/\/progress\?tab=graph$/)
  await page.goBack()
  await page.setViewportSize({ width: 1024, height: 768 })
  await expect(page.getByRole('navigation', { name: '主导航' })).toBeVisible()
  await page.getByRole('link', { name: '我的书架' }).click()
  await expect(page).toHaveURL(/\/books$/)
})
