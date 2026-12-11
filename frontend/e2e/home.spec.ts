import { expect, test } from '@playwright/test'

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

test('shows the 仪表盘 and leads into reading', async ({ page }, info) => {
  await page.addInitScript(() => sessionStorage.setItem('readin.auth.token', 'test-jwt'))
  let homeQuery = ''
  await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
    const url = new URL(route.request().url())
    const path = url.pathname.replace(/^\/api/, '')
    const ok = (data: unknown) => route.fulfill({ json: { code: 200, message: 'ok', data } })
    if (path === '/auth/me') return ok({ userId: 7, username: 'reader' })
    if (path === '/home') {
      homeQuery = url.search
      return ok(home)
    }
    if (path === '/plans/active') return ok({ id: 1, version: 1, status: 'ACTIVE', startDate: '2026-12-01', endDate: '2026-12-31', dailyMinutes: 30, sourceProposalId: 1, createdAt: '', updatedAt: '', items: [] })
    return ok(null)
  })

  await page.goto('/')
  await expect(page.getByRole('heading', { name: '仪表盘', level: 1 })).toBeVisible()
  await expect(page.getByText('已连续阅读 4 天')).toBeVisible()
  expect(homeQuery).toMatch(/^\?tz=/)
  await expect(page.getByRole('link', { name: '仪表盘' }).first()).toHaveAttribute('aria-current', 'page')

  await expect(page.getByTestId('home-continue-link')).toHaveText(/继续阅读/)
  await expect(page.getByRole('progressbar', { name: '夜航西飞 阅读进度' })).toHaveAttribute('aria-valuenow', '65')
  await expect(page.getByText('未开始')).toBeVisible()
  const rhythm = page.getByTestId('home-rhythm')
  await expect(rhythm).toContainText('25 分')
  await expect(rhythm).toContainText('计划每日 30 分')
  await expect(rhythm).toContainText('5 / 7')
  await expect(page.getByText('独自飞行，是一种孤独而又完整的体验。')).toBeVisible()
  await expect(page.getByText('读到这里，觉得飞行和阅读一样')).toBeVisible()
  await expect(page.getByTestId('home-graph')).toContainText('本周新发现 2 处书与书之间的呼应')
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
  await page.screenshot({ path: info.outputPath('home.png'), fullPage: true })

  await page.getByRole('link', { name: '打开互文图谱' }).click()
  await expect(page).toHaveURL(/\/progress\?tab=graph$/)
  await page.goBack()
  await page.getByRole('link', { name: '我的书架' }).first().click()
  await expect(page).toHaveURL(/\/books$/)
})
