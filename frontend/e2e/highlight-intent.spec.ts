import { expect, test } from '@playwright/test'
import { readFileSync } from 'node:fs'

const epub = readFileSync('public/night-library.epub')

test('creates a purple excerpt and restores a gray context highlight after editing', async ({ page }) => {
  await page.addInitScript(() => sessionStorage.setItem('readin.auth.token', 'test-jwt'))
  let note: { color: string, quoteText: string } | undefined
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    const ok = (data: unknown) => route.fulfill({ json: { code: 200, data } })
    if (path === '/api/auth/me') return ok({ userId: 7, username: 'reader' })
    if (path === '/api/books/7') return ok({ id: 7, title: '夜的图书馆', fileName: 'night.epub', fileSize: epub.length })
    if (path === '/api/books/7/file') return route.fulfill({ contentType: 'application/epub+zip', body: epub })
    if (path === '/api/books/7/parse-status') return ok({ status: 'READY' })
    if (path === '/api/books/7/notes' && request.method() === 'GET') {
      return ok({ records: note ? [note] : [], total: note ? 1 : 0, pages: 1 })
    }
    if (path === '/api/books/7/notes' || path === '/api/notes/17') {
      note = { ...note, ...request.postDataJSON(), id: 17, bookId: 7, updatedAt: new Date().toISOString() }
      return ok(note)
    }
    return ok(path.includes('links') ? [] : null)
  })
  await page.goto('/read/7')
  const paragraph = page.frameLocator('iframe').first().locator('p').first()
  await expect(paragraph).toBeVisible()
  await paragraph.evaluate(el => {
    const range = el.ownerDocument.createRange()
    range.setStart(el.firstChild!, 0)
    range.setEnd(el.firstChild!, 7)
    const selection = el.ownerDocument.getSelection()!
    selection.removeAllRanges()
    selection.addRange(range)
  })
  const toolbar = page.getByRole('dialog', { name: '划线与批注' })
  await expect(toolbar.getByRole('button', { name: /高亮$/ })).toHaveCount(6)
  await toolbar.getByRole('button', { name: '佳句摘抄高亮' }).click()
  const mark = page.locator('.readin-highlight-purple rect').first()
  await expect(mark).toBeVisible()
  expect(note?.color).toBe('PURPLE')
  await mark.click({ force: true })
  const editor = page.getByRole('dialog', { name: '编辑划线笔记' })
  await editor.getByRole('button', { name: '辅助理解' }).click()
  await editor.getByRole('button', { name: '保存', exact: true }).click()
  await expect(page.locator('.readin-highlight-gray rect').first()).toBeVisible()
  expect(note?.color).toBe('GRAY')
  await page.reload()
  await expect(page.locator('.readin-highlight-gray rect').first()).toBeVisible()
  await expect(page.locator('.readin-highlight-purple rect')).toHaveCount(0)
})
