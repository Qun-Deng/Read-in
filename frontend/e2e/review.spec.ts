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
  await page.screenshot({ path: info.outputPath('week.png') })
  await page.getByRole('button', { name: '2026-12-06 · 1 小时' }).click()
  await page.getByRole('button', { name: '21:00 · 1 小时' }).click()
  await expect(page.getByText('21 点 · 1 小时')).toBeVisible()
  await checkWidth(page)
})
