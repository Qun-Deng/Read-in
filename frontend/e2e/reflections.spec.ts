import { expect, test } from '@playwright/test'

test('writes and lists 读后札记 within the current book', async ({ page }, info) => {
  await page.addInitScript(() => sessionStorage.setItem('readin.auth.token', 'test-jwt'))
  const reflections: Record<string, unknown>[] = [{
    id: 1, bookId: 2, bookTitle: '三体', spineIndex: 3, chapterTitle: '第三章 射手与农场主',
    content: '宇宙的尺度让人谦卑。', createdAt: '2026-12-05T08:00:00Z', updatedAt: '2026-12-05T08:00:00Z',
  }]
  let created: Record<string, unknown> | null = null

  await page.route(url => url.pathname.startsWith('/api/'), async (route) => {
    const url = new URL(route.request().url())
    const path = url.pathname.replace(/^\/api/, '')
    const ok = (data: unknown) => route.fulfill({ json: { code: 200, message: 'ok', data } })
    if (path === '/auth/me') return ok({ userId: 7, username: 'reader' })
    if (path === '/books/1') return ok({ id: 1, title: '夜航西飞', author: null, fileName: 'a.epub', fileSize: 1, status: 'READING', createdAt: '' })
    if (path === '/books/1/notes') return ok({ records: [], page: 1, size: 100, total: 0, pages: 0 })
    if (path === '/reflections') {
      expect(url.searchParams.get('bookId')).toBe('1')
      const records = reflections.filter((r) => r.bookId === 1)
      return ok({ records, page: 1, size: 20, total: records.length, pages: 1 })
    }
    if (path === '/books/1/reflections') {
      created = route.request().postDataJSON()
      const saved = { id: 2, bookId: 1, bookTitle: '夜航西飞', ...created, createdAt: '2026-12-07T08:00:00Z', updatedAt: '2026-12-07T08:00:00Z' }
      reflections.unshift(saved)
      return ok(saved)
    }
    return ok(null)
  })

  await page.goto('/books/1')
  await page.getByRole('tab', { name: '读后札记' }).click()
  await expect(page).toHaveURL(/\/books\/1\?tab=reflections$/)
  await expect(page.getByText('还没有为这本书写札记')).toBeVisible()
  await expect(page.getByText('宇宙的尺度让人谦卑。')).toHaveCount(0)

  await page.getByRole('button', { name: '写全书札记' }).click()
  await page.getByLabel('札记内容').fill('读完夜航西飞，像是在风里飞了一夜。')
  await page.getByRole('button', { name: '保存' }).click()
  await expect(page.getByText('读完夜航西飞，像是在风里飞了一夜。')).toBeVisible()
  expect(created).toEqual({ spineIndex: null, chapterTitle: null, content: '读完夜航西飞，像是在风里飞了一夜。' })

  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
  await page.screenshot({ path: info.outputPath('reflections.png') })
})
