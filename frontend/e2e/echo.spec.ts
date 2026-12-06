import { expect, test } from '@playwright/test'

const tokenKey = 'readin.auth.token'
const user = { userId: 7, username: 'reader', nickname: 'Reader' }
const echo = {
  id: 11,
  status: 'PENDING',
  candidateType: 'CHUNK',
  relationType: 'COMPLEMENT',
  explanation: '两端都在讨论反馈如何推动系统学习。',
  source: {
    noteId: 21,
    chunkId: null,
    bookId: 7,
    bookTitle: 'The Reading Life',
    cfiRange: 'epubcfi(/6/4)',
    chapterTitle: '第三章',
    spineIndex: null,
    quoteText: '反馈让系统获得适应能力。',
    content: '这与组织学习有关。',
  },
  candidate: {
    noteId: null,
    chunkId: 34,
    bookId: 9,
    bookTitle: 'Organizations',
    cfiRange: null,
    chapterTitle: 'Learning',
    spineIndex: 4,
    quoteText: '组织通过持续反馈完成学习。',
    content: '组织通过持续反馈完成学习，并在下一次行动中修正路径。',
  },
  createdAt: '2026-12-06T08:00:00Z',
  savedAt: null,
  ignoredUntil: null,
}

async function authenticate(page: import('@playwright/test').Page): Promise<void> {
  await page.addInitScript((key) => sessionStorage.setItem(key, 'test-jwt'), tokenKey)
  await page.route('**/api/auth/me', (route) => (
    route.fulfill({ json: { code: 200, data: user } })
  ))
}

async function mockEchoData(page: import('@playwright/test').Page): Promise<void> {
  await page.route('**/api/books**', (route) => route.fulfill({
    json: {
      code: 200,
      data: {
        records: [{
          id: 7,
          title: 'The Reading Life',
          fileName: 'reading.epub',
          fileSize: 1000,
          status: 'READING',
          createdAt: '2026-12-06T08:00:00Z',
        }],
        page: 1,
        size: 100,
        total: 1,
        pages: 1,
      },
    },
  }))
  await page.route('**/api/echoes**', async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path.endsWith('/save')) {
      await route.fulfill({
        json: { code: 200, data: { ...echo, status: 'SAVED' } },
      })
      return
    }
    if (path.endsWith('/ignore')) {
      await route.fulfill({
        json: {
          code: 200,
          data: {
            ...echo,
            status: 'IGNORED',
            ignoredUntil: '2027-01-05T08:00:00Z',
          },
        },
      })
      return
    }
    await route.fulfill({ json: { code: 200, data: [echo] } })
  })
}

test('reviews cross-book evidence and exposes stable reader deep links', async ({
  page,
  isMobile,
}, testInfo) => {
  await authenticate(page)
  await mockEchoData(page)
  await page.goto('/echoes')

  await expect(page.getByRole('heading', { name: '跨书回声' })).toBeVisible()
  await expect(page.getByText('两端都在讨论反馈如何推动系统学习。')).toBeVisible()
  await expect(page.getByRole('link', { name: '打开原文' }))
    .toHaveAttribute('href', '/read/7?cfi=epubcfi(/6/4)')
  await expect(page.getByRole('link', { name: '打开关联位置' }))
    .toHaveAttribute('href', '/read/9?spine=4')

  if (!isMobile) {
    const sidebar = page.locator('aside').first()
    const box = await sidebar.boundingBox()
    const viewportHeight = page.viewportSize()?.height ?? 0
    expect(box?.height).toBeGreaterThanOrEqual(viewportHeight - 1)
  }
  expect(await page.evaluate(() => document.documentElement.scrollWidth))
    .toBeLessThanOrEqual(await page.evaluate(() => window.innerWidth))
  await page.screenshot({
    path: testInfo.outputPath(`echo-${isMobile ? 'mobile' : 'desktop'}.png`),
    fullPage: true,
  })
})

test('saves an echo from the review page', async ({ page }) => {
  await authenticate(page)
  await mockEchoData(page)
  await page.goto('/echoes')

  await page.getByRole('button', { name: '保存关联' }).click()

  await expect(page.getByText('已保存为跨书关联')).toBeVisible()
  await expect(page).toHaveURL(/\/echoes$/)
})
