import { expect, test, type Page } from '@playwright/test'

test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => sessionStorage.setItem('readin.auth.token', 'test-jwt'))
  await page.route('**/api/auth/me', route => route.fulfill({
    json: { code: 200, data: { userId: 7, username: 'reader', nickname: '读者' } },
  }))
})

const week = {
  startDate: '2026-11-30', endDate: '2026-12-06', totalSeconds: 9900, totalSessions: 165, activeDays: 5,
  daily: [1800, 0, 1200, 600, 2700, 0, 3600].map((totalSeconds, i) => ({
    date: i ? '2026-12-0' + i : '2026-11-30', totalSeconds,
  })).filter(item => item.totalSeconds),
  books: [
    { bookId: 7, title: '时间的秩序', totalSeconds: 5400 },
    { bookId: 8, title: '看不见的城市', totalSeconds: 2700 },
    { bookId: 9, title: '漫长的告别', totalSeconds: 1800 },
  ],
  hours: [{ hour: 9, totalSeconds: 2400 }, { hour: 20, totalSeconds: 3900 }, { hour: 21, totalSeconds: 3600 }],
}

async function stats(page: Page) {
  await page.clock.setFixedTime(new Date(2026, 11, 6, 12))
  await page.route('**/api/reading/stats/**', route => {
    const url = new URL(route.request().url())
    const day = url.searchParams.get('date')
    let data: unknown = { totalSeconds: 9900, todaySeconds: 3600, totalSessions: 165 }
    if (url.pathname.endsWith('/heatmap')) data = week.daily
    if (url.pathname.endsWith('/patterns')) {
      data = url.searchParams.get('period') === 'WEEK' ? week : {
        ...week, startDate: day, endDate: day, totalSeconds: 3600, activeDays: 1,
        books: [{ bookId: 7, title: '时间的秩序', totalSeconds: 3600 }],
        hours: [{ hour: 21, totalSeconds: 3600 }],
      }
    }
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/stats')
}

async function checkWidth(page: Page) {
  expect(await page.evaluate(() => Array.from(document.querySelectorAll('html, main, main > section, [aria-labelledby="patterns-heading"]'))
    .every(el => el.scrollWidth <= el.clientWidth + 1))).toBe(true)
}

test('shows the local week and drills down to a single reading hour', async ({ page }, info) => {
  await stats(page)
  await expect(page.getByText('阅读 5 天')).toBeVisible()
  await expect(page.getByText('2026.11.30 至 2026.12.06')).toBeVisible()
  await expect(page.getByRole('button', { name: '下一周' })).toBeDisabled()
  await expect(page.getByRole('link', { name: '时间的秩序' })).toHaveAttribute('href', '/read/7')
  await checkWidth(page)
  await page.screenshot({ path: info.outputPath('week.png'), scale: 'css' })
  await page.getByRole('button', { name: '2026-12-06 · 1 小时' }).click()
  await page.getByRole('button', { name: '21:00 · 1 小时' }).click()
  await expect(page.getByText('21 点 · 1 小时')).toBeVisible()
  await checkWidth(page)
})

test('only generates on demand and retries a busy review without leaking it into another day', async ({ page }, info) => {
  const requests: unknown[] = []
  const reflection = '这个星期，你在夜晚读得最久。《时间的秩序》里，哪一段改变了你对时间的感受？'
  await page.route('**/api/reading/reviews', async route => {
    requests.push(route.request().postDataJSON())
    if (requests.length === 1) return route.fulfill({ status: 409, json: { code: 409 } })
    await route.fulfill({ json: { code: 200, data: { patterns: week, reflection } } })
  })
  await stats(page)
  const generate = page.getByRole('button', { name: '生成周回顾' })
  await expect(generate).toBeVisible()
  expect(requests).toHaveLength(0)
  await generate.click()
  await expect(page.getByRole('alert')).toContainText('正在生成')
  await page.getByRole('button', { name: '重试周回顾' }).click()
  const result = page.getByText(reflection)
  await expect(result).toBeVisible()
  expect(requests).toEqual(Array(2).fill({ period: 'WEEK', date: week.startDate }))
  await result.scrollIntoViewIfNeeded()
  await checkWidth(page)
  await page.screenshot({ path: info.outputPath('reflection.png'), scale: 'css' })
  await page.getByRole('button', { name: '按日' }).click()
  await expect(page.getByRole('button', { name: '生成日回顾' })).toBeVisible()
  await expect(result).toHaveCount(0)
  expect(requests).toHaveLength(2)
})

test('does not show stale reflections after a date change or generate for an empty period', async ({ page }) => {
  await stats(page)
  const delayed = Promise.withResolvers<void>()
  await page.route('**/api/reading/reviews', async route => {
    await delayed.promise
    await route.fulfill({ json: { code: 200, data: { patterns: week, reflection: '迟到的周回顾' } } })
  })
  await page.getByRole('button', { name: '生成周回顾' }).click()
  await expect(page.getByRole('button', { name: '正在生成周回顾' })).toBeDisabled()
  await page.getByRole('button', { name: '按日' }).click()
  await expect(page.getByText('生成日回顾')).toBeVisible()
  const response = page.waitForResponse('**/api/reading/reviews')
  delayed.resolve()
  await response
  await expect(page.getByText('迟到的周回顾')).toHaveCount(0)

  await page.route('**/api/reading/stats/patterns**', route => route.fulfill({
    json: {
      code: 200,
      data: { ...week, totalSeconds: 0, activeDays: 0, daily: [], hours: [], books: [] },
    },
  }))
  await page.getByRole('button', { name: '前一天' }).click()
  await expect(page.getByText('这段时间暂无阅读记录')).toBeVisible()
  await expect(page.getByText('生成日回顾')).toHaveCount(0)
})

test('keeps legacy reading time without claiming a peak hour', async ({ page }) => {
  await stats(page)
  await page.route('**/api/reading/stats/patterns**', route => route.fulfill({
    json: { code: 200, data: { ...week, hours: [] } },
  }))
  await page.getByRole('button', { name: '按日' }).click()
  await expect(page.getByText('暂无本地时段记录')).toBeVisible()
  await expect(page.getByText(/阅读高峰/)).toHaveCount(0)
  await expect(page.getByText('生成日回顾')).toBeVisible()
})
