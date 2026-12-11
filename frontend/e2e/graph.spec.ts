import { expect, test } from '@playwright/test'

const note = (id: number, bookId: number, bookTitle: string, label: string) => ({
  id: `note:${id}`, type: 'NOTE', refId: id, label, bookId, bookTitle,
  chapterTitle: '第一章', cfi: `epubcfi(/6/${id})`, spineIndex: null, weight: 1,
})
const concept = (id: number, label: string, weight: number, communityId: number | null = null) => ({
  id: `concept:${id}`, type: 'CONCEPT', refId: id, label, bookId: null, bookTitle: null,
  chapterTitle: null, cfi: null, spineIndex: null, weight, communityId,
})
const book = (id: number, title: string, weight: number) => ({
  id: `book:${id}`, type: 'BOOK', refId: id, label: title, bookId: id, bookTitle: title,
  chapterTitle: null, cfi: null, spineIndex: null, weight,
})
const edge = (id: string, source: string, target: string, type: string, extra: Record<string, unknown> = {}) => ({
  id, source, target, type, relationType: null, explanation: null, linkId: null, weight: 1, ...extra,
})

const overview = {
  nodes: [book(1, '夜航西飞', 4), book(2, '三体', 3), concept(5, '孤独', 4, 101), concept(6, '飞行', 2, 101), concept(7, '宇宙', 1, 102)],
  edges: [
    edge('m1', 'book:1', 'concept:5', 'MENTIONS', { weight: 2 }),
    edge('m2', 'book:2', 'concept:5', 'MENTIONS', { weight: 2 }),
    edge('m3', 'book:1', 'concept:6', 'MENTIONS', { weight: 2 }),
    edge('m4', 'book:2', 'concept:7', 'MENTIONS'),
    edge('r1', 'book:1', 'book:2', 'RELATES', { weight: 2 }),
  ],
  truncated: false,
  pendingSources: 3,
  communities: [
    {
      id: 101, communityIndex: 0, title: '孤独 · 飞行',
      summary: '跨书串联《夜航西飞》与《三体》中关于孤独的呼应与张力。',
      conceptCount: 2, bookCount: 2, modularityScore: 0.42,
      concepts: ['孤独', '飞行'], bookTitles: ['夜航西飞', '三体'],
    },
  ],
}
const bookGraph = {
  nodes: [concept(5, '孤独', 2), note(10, 1, '夜航西飞', '独自飞越大西洋的夜'), note(11, 1, '夜航西飞', '风是唯一的同伴'), note(20, 2, '三体', '宇宙是黑暗森林')],
  edges: [
    edge('m10', 'note:10', 'concept:5', 'MENTIONS'),
    edge('m11', 'note:11', 'concept:5', 'MENTIONS'),
    edge('link:31', 'note:10', 'note:20', 'RELATES', { relationType: 'CONTRAST', explanation: '一个拥抱孤独，一个畏惧孤独', linkId: 31 }),
  ],
  truncated: false,
  pendingSources: 0,
}

test('explores 互文图谱 and a book graph, and removes a relation', async ({ page }, info) => {
  await page.addInitScript(() => sessionStorage.setItem('readin.auth.token', 'test-jwt'))
  const removed: string[] = []
  const graphQueries: string[] = []
  let rebuildCount = 0
  await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
    const url = new URL(route.request().url())
    const path = url.pathname.replace(/^\/api/, '')
    const ok = (data: unknown) => route.fulfill({ json: { code: 200, message: 'ok', data } })
    if (path === '/auth/me') return ok({ userId: 7, username: 'reader' })
    if (path === '/graph') {
      graphQueries.push(url.search)
      return ok(url.searchParams.get('bookId') === '1' ? bookGraph : overview)
    }
    if (path === '/graph/communities/rebuild' && route.request().method() === 'POST') {
      rebuildCount++
      return ok(overview.communities)
    }
    if (path === '/graph/links/31' && route.request().method() === 'DELETE') {
      removed.push(path)
      return ok(null)
    }
    if (path === '/books/1') return ok({ id: 1, title: '夜航西飞', author: '柏瑞尔·马卡姆', fileName: 'a.epub', fileSize: 1, status: 'READING', createdAt: '' })
    if (path === '/books/1/progress') return ok(null)
    if (path === '/books/1/notes') return ok({ records: [], page: 1, size: 100, total: 0, pages: 0 })
    return ok(null)
  })

  await page.goto('/echoes')
  await expect(page).toHaveURL(/\/progress\?tab=graph$/)
  await expect(page.getByRole('tab', { name: '互文图谱', selected: true })).toBeVisible()
  await expect(page.getByTestId('graph-pending')).toContainText('3 条')
  await expect(page.getByRole('img', { name: '互文图谱：2 本书，3 个概念' })).toBeVisible()
  await expect(page.getByTestId('graph-canvas').locator('canvas').first()).toBeAttached()

  await page.getByTestId('graph-communities').getByRole('button', { name: /孤独 · 飞行/ }).click()
  await expect(page.getByTestId('graph-community-detail')).toContainText('跨书串联《夜航西飞》与《三体》')
  await expect(page.getByTestId('graph-community-ask')).toHaveAttribute('href', /\/assistant\?mode=IDEA_SYNTHESIS/)
  await page.getByTestId('graph-rebuild-communities').click()
  await expect.poll(() => rebuildCount).toBe(1)
  await page.getByTestId('graph-communities').getByRole('button', { name: '全部主题' }).click()

  const detail = page.getByTestId('graph-detail')
  await detail.getByRole('button', { name: /孤独/ }).click()
  await expect(detail).toContainText('相连的 2 项')
  await detail.getByRole('button', { name: /夜航西飞/ }).click()
  await expect(detail.getByRole('link', { name: '打开本书图谱' })).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
  await page.screenshot({ path: info.outputPath('graph-overview.png') })

  await detail.getByRole('link', { name: '打开本书图谱' }).click()
  await expect(page).toHaveURL(/\/books\/1\?tab=graph$/)
  await expect(page.getByRole('tab', { name: /本书图谱/, selected: true })).toBeVisible()
  await expect.poll(() => graphQueries).toContain('?bookId=1&concepts=40')

  await detail.getByRole('button', { name: /孤独/ }).click()
  await detail.getByRole('button', { name: /独自飞越大西洋的夜/ }).click()
  await expect(detail).toContainText('彼此对照')
  await expect(detail).toContainText('一个拥抱孤独，一个畏惧孤独')
  await page.screenshot({ path: info.outputPath('graph-book.png') })
  await detail.getByRole('button', { name: '移除关联' }).click()
  await page.getByRole('dialog').getByRole('button', { name: '移除', exact: true }).click()
  await expect.poll(() => removed).toEqual(['/graph/links/31'])
  await page.getByRole('link', { name: '查看全书架图谱' }).click()
  await expect(page.getByRole('img', { name: '互文图谱：2 本书，3 个概念' })).toBeVisible()
})
