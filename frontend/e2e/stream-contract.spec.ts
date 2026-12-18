import { expect, test } from '@playwright/test'
import { readFileSync } from 'node:fs'

const epub = readFileSync('public/night-library.epub')
const event = (name: string, data: unknown) => 'event:' + name + '\r\ndata:' + JSON.stringify(data) + '\r\n\r\n'

test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => sessionStorage.setItem('readin.auth.token', 'test-jwt'))
  const responses: Record<string, unknown> = {
    '/api/auth/me': { userId: 7, username: 'reader' },
    '/api/books/7': { id: 7, title: '夜读', fileName: 'night-library.epub', fileSize: epub.length },
    '/api/books/7/parse-status': { status: 'READY' },
    '/api/books/7/notes': { records: [] },
    '/api/books/7/chat/sessions': [],
    '/api/agent/mcp/status': [],
  }
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/books/7/file') return route.fulfill({ contentType: 'application/epub+zip', body: epub })
    return route.fulfill({ json: { code: 200, data: responses[path] ?? null } })
  })
  await page.goto('/read/7')
  await page.getByRole('button', { name: '伴读助手' }).click()
})

for (const expired of [false, true]) {
  test(expired ? '409 keeps the ID and only explicit regeneration after 410 replaces it'
    : 'lost done replays one saved answer with the same ID and scope', async ({ page }) => {
    const requests: { requestId: string, sessionId?: number, scope: unknown }[] = []
    await page.route('**/api/agent/stream**', route => {
      const request = route.request().postDataJSON()
      requests.push(request)
      const meta = { requestId: request.requestId, sessionId: 42, scopeLevel: 'READ_SO_FAR', spoilerGuard: true }
      let body = event('meta', meta)
      if (requests.length === 1) {
        body += event('step', { node: 'search', summary: '查证', label: '检索' })
          + event('context', { evidence: 1 }) + event('token', { text: '中断前的片段' })
      } else if (expired && requests.length < 4) {
        body = event('error', { code: requests.length === 2 ? 409 : 410, message: 'ended' })
      } else {
        body += event('done', { ...meta, content: '已保存的回答', citations: [],
          actions: [{ type: 'DRAFT_REFLECTION', summary: '夜读札记', payload: { bookId: 7, content: '夜读' } }],
          actionReceipts: { 0: { type: 'DRAFT_REFLECTION', resourceId: 9, message: '读后札记已保存' } },
        })
      }
      return route.fulfill({ contentType: 'text/event-stream', body })
    })
    const drawer = page.getByRole('dialog')
    await drawer.getByPlaceholder('向这本书提问').fill('这里发生了什么？')
    const click = (name: string) => drawer.getByRole('button', { name, exact: true }).click()
    await click('发送')
    await expect(drawer.getByText('中断前的片段')).toBeVisible()
    await click('重试')
    if (expired) {
      await expect(drawer.getByText(/这次提问状态已变化/)).toBeVisible()
      await click('重试')
      await expect(drawer.getByText(/上次生成已结束/)).toBeVisible()
      expect(requests).toHaveLength(3)
      await click('重新生成')
    }
    await expect(drawer.getByText('已保存的回答')).toHaveCount(1)
    await expect(drawer.getByTestId('book-agent-proposal-confirmed')).toHaveText('读后札记已保存')
    await expect(drawer.getByTestId('book-agent-proposal-confirm')).toHaveCount(0)
    await expect(drawer.getByText('中断前的片段')).toHaveCount(0)
    expect(requests).toHaveLength(expired ? 4 : 2)
    for (const retry of requests.slice(1)) {
      expect(retry).toEqual({ ...requests[0], sessionId: 42, requestId: retry.requestId })
    }
    const ids = requests.map(r => r.requestId)
    expect(ids.slice(0, expired ? 3 : 2)).toEqual(Array(expired ? 3 : 2).fill(ids[0]))
    if (expired) expect(ids.at(-1)).not.toBe(ids[0])
  })
}

test('chapter review retries the original chapter request and renders answer, not content', async ({ page }) => {
  const requests: unknown[] = []
  await page.route('**/api/books/7/chat/stream', route => {
    const request = route.request().postDataJSON()
    requests.push(request)
    const answer = { sessionId: 3, requestId: request.requestId, answer: '已校验的章节回答', citations: [] }
    return route.fulfill({ contentType: 'text/event-stream', body: requests.length === 1
      ? event('error', { code: 504, message: 'timeout' })
      : event('meta', answer) + event('token', { text: '部分答案' }) + event('done', answer) })
  })
  const drawer = page.getByRole('dialog')
  await drawer.getByRole('tab', { name: '本章回顾' }).click()
  await drawer.getByText('回顾整章').click()
  await expect(drawer.getByRole('alert')).toContainText('生成超时')
  await drawer.getByRole('button', { name: '重试' }).click()
  await expect(drawer.getByText('已校验的章节回答')).toBeVisible()
  expect(requests).toEqual([expect.objectContaining({ reviewSpineIndex: expect.any(Number) }), requests[0]])
})
