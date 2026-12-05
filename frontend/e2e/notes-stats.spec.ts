import { expect, test } from '@playwright/test'

import { minimalEpub } from './fixtures'

test('browses notes and reading statistics from real backend data', async ({ page }) => {
  const username = `notes_web_${Date.now().toString(36).slice(-8)}`

  await page.goto('/login')
  await page.getByRole('tab', { name: '注册' }).click()
  await page.getByLabel('用户名').fill(username)
  await page.getByLabel('密码').fill('password123')
  await page.getByRole('button', { name: '创建账号' }).click()
  await expect(page.getByRole('heading', { name: /今天读点什么/ })).toBeVisible()

  await page.getByRole('button', { name: '上传 EPUB' }).click()
  await page.locator('input[type="file"]').setInputFiles({
    name: '知识与统计.epub',
    mimeType: 'application/epub+zip',
    buffer: minimalEpub('知识与统计', 'A note context for the knowledge center.'),
  })
  const uploadResponse = page.waitForResponse(
    (response) => response.url().endsWith('/api/books/upload') && response.request().method() === 'POST',
  )
  await page.getByRole('button', { name: '上传', exact: true }).click()
  const bookId = (await (await uploadResponse).json()).data.id as number
  await expect(page.getByRole('heading', { name: '知识与统计' })).toBeVisible()

  const token = await page.evaluate(() => localStorage.getItem('readin.auth.token'))
  expect(token).toBeTruthy()

  await page.evaluate(async ({ bookId, token }) => {
    const noteResponse = await fetch(`/api/books/${bookId}/notes`, {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${token}`,
        'Content-Type': 'application/json',
      },
      body: JSON.stringify({
        quote: 'Reading creates a private map of attention.',
        content: 'A unique insight from the integration test.',
        cfi: 'epubcfi(/6/2!/4/2/1:0)',
      }),
    })
    if (!noteResponse.ok) {
      throw new Error(`Unable to create note: ${noteResponse.status}`)
    }

    const now = new Date()
    const startedAt = new Date(now.getTime() - 120_000)
    const localDate = [
      startedAt.getFullYear(),
      String(startedAt.getMonth() + 1).padStart(2, '0'),
      String(startedAt.getDate()).padStart(2, '0'),
    ].join('-')
    const sessionResponse = await fetch(`/api/books/${bookId}/sessions`, {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${token}`,
        'Content-Type': 'application/json',
      },
      body: JSON.stringify({
        clientSessionId: crypto.randomUUID(),
        startedAt: startedAt.toISOString(),
        readDate: localDate,
        durationSeconds: 120,
      }),
    })
    if (!sessionResponse.ok) {
      throw new Error(`Unable to create session: ${sessionResponse.status}`)
    }
  }, { bookId, token })

  await page.getByRole('link', { name: '笔记' }).click()
  await expect(page.getByRole('heading', { name: '阅读笔记' })).toBeVisible()
  await expect(page.getByText('A unique insight from the integration test.')).toBeVisible()

  await page.getByLabel('搜索笔记').fill('insight')
  await expect(page.getByText('A unique insight from the integration test.')).toBeVisible()
  await page.getByTitle('编辑笔记').click()
  await page.getByLabel('笔记内容').fill('Updated insight from the integration test.')
  await page.getByRole('button', { name: '保存' }).click()
  await expect(page.getByText('Updated insight from the integration test.')).toBeVisible()

  const downloadPromise = page.waitForEvent('download')
  await page.getByRole('button', { name: '导出当前页' }).click()
  expect((await downloadPromise).suggestedFilename()).toBe('read-in-notes.md')

  await page.getByRole('link', { name: '统计' }).click()
  await expect(page.getByRole('heading', { name: '阅读统计' })).toBeVisible()
  await expect(page.locator('article').filter({ hasText: '总阅读时长' }).getByText('2 分钟')).toBeVisible()
  await expect(page.locator('article').filter({ hasText: '阅读次数' }).getByText('1 次')).toBeVisible()
  await expect(page.getByRole('heading', { name: '阅读热力图' })).toBeVisible()

  await page.evaluate(async ({ bookId, token }) => {
    await fetch(`/api/books/${bookId}`, {
      method: 'DELETE',
      headers: { Authorization: `Bearer ${token}` },
    })
  }, { bookId, token })
})
