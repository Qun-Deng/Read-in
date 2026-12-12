import { expect, test } from '@playwright/test'

const sse = (events: [string, unknown][]) =>
  events.map(([name, data]) => `event:${name}\ndata:${JSON.stringify(data)}\n\n`).join('')

const citations = [
  { label: 'N1', type: 'NOTE', refId: 11, bookId: 1, bookTitle: '夜航西飞', chapterTitle: '第三章', excerpt: '独自飞行，是一种孤独而又完整的体验', cfi: 'epubcfi(/6/8)', spineIndex: null },
  { label: 'R1', type: 'REFLECTION', refId: 5, bookId: 2, bookTitle: '看不见的城市', chapterTitle: '第二章', excerpt: '每座城市都藏着一个孤独的旅人', cfi: null, spineIndex: 2 },
]
const answer = '你这周读得不多，但划线都围绕着**孤独**[N1]，札记里也写到了[R1]。我起草了一份更轻松的计划，请在下方确认。'

test('asks 伴读助手 about the library and confirms a plan change', async ({ page, isMobile }, info) => {
  await page.addInitScript(() => sessionStorage.setItem('readin.auth.token', 'test-jwt'))
  let asked: Record<string, unknown> | null = null
  let streamQuery = ''
  const decisions: string[] = []
  let sessions: unknown[] = []
  await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
    const url = new URL(route.request().url())
    const path = url.pathname.replace(/^\/api/, '')
    const ok = (data: unknown) => route.fulfill({ json: { code: 200, message: 'ok', data } })
    if (path === '/auth/me') return ok({ userId: 7, username: 'reader' })
    if (path === '/assistant/sessions') return ok(sessions)
    if (path === '/agent/mcp/status') return ok([])
    if (path === '/agent/stream') {
      asked = route.request().postDataJSON()
      streamQuery = url.search
      sessions = [{ id: 9, preview: asked!.question, questionCount: 1, createdAt: '', updatedAt: '' }]
      return route.fulfill({
        contentType: 'text/event-stream',
        body: sse([
          ['meta', { sessionId: 9, requestId: asked!.requestId, scopeLevel: 'LIBRARY', spoilerGuard: false }],
          ['step', { node: 'tool:search_notes_and_reflections', label: '个人笔记', summary: '查阅划线与札记', durationMs: 18 }],
          ['step', { node: 'tool:propose_plan_adjustment', label: '生成建议', summary: '生成计划调整建议', durationMs: 12 }],
          ['context', { scopeLevel: 'LIBRARY', spoilerGuard: false, toolCalls: 2, decisionRounds: 1, evidence: 2, hydratedEvidence: 2 }],
          ['token', { text: answer.slice(0, 20) }],
          ['token', { text: answer.slice(20) }],
          ['done', { sessionId: 9, requestId: asked!.requestId, scopeLevel: 'LIBRARY', spoilerGuard: false, content: answer, citations, actions: [{ type: 'PLAN_PROPOSAL', proposalId: 42, summary: '把每日阅读从 30 分钟调到 20 分钟，周末补读。', payload: {} }] }],
        ]),
      })
    }
    if (path === '/plans/proposals/42/confirm') {
      decisions.push('confirm')
      return ok({ id: 2, version: 2, status: 'ACTIVE', startDate: '2026-12-07', endDate: '2026-12-31', dailyMinutes: 20, sourceProposalId: 42, createdAt: '', updatedAt: '', items: [] })
    }
    return ok(null)
  })

  await page.goto('/assistant')
  await expect(page.getByRole('heading', { name: '伴读助手', level: 1 })).toBeVisible()
  const nav = page.getByRole('navigation').first()
  await expect(nav.getByRole('link')).toHaveText([/仪表盘/, /伴读助手/, /我的书架/, /阅读进程/])
  await expect(page.getByTestId('assistant-welcome')).toBeVisible()

  await expect(page.getByRole('radiogroup', { name: '对话模式' })).toHaveCount(0)
  await page.getByRole('button', { name: '最近有点忙，帮我把阅读计划放慢一点' }).click()
  const reply = page.getByTestId('assistant-answer-completed')
  await expect(reply).toContainText('划线都围绕着孤独')
  await expect(reply.locator('strong')).toHaveText('孤独')
  await expect(reply).not.toContainText('**')
  await expect(reply.getByTestId('assistant-mode-badge')).toHaveCount(0)
  const trace = reply.getByTestId('assistant-steps')
  await expect(trace).toContainText('已检索 2 步 · 2 条依据')
  await trace.getByTestId('agent-trace-toggle').click()
  await expect(trace.getByTestId('agent-trace-timeline')).toContainText('查阅划线与札记')
  await expect(trace.getByTestId('agent-trace-timeline')).toContainText('生成计划调整建议')
  expect(asked).toMatchObject({
    question: '最近有点忙，帮我把阅读计划放慢一点',
    scope: { level: 'LIBRARY', spoilerGuard: false },
  })
  expect(asked).not.toHaveProperty('intentHint')
  expect(asked!.sessionId).toBeUndefined()
  expect(streamQuery).toMatch(/^\?tz=/)
  await expect(page).toHaveURL(/\/assistant\?session=9$/)

  await expect(reply.getByRole('button', { name: '依据 N1：夜航西飞' })).toBeVisible()
  const sources = reply.getByRole('list', { name: '回答依据' })
  await expect(sources.getByRole('link').first()).toHaveAttribute('href', '/read/1?cfi=epubcfi(/6/8)')
  await expect(sources.getByRole('link').nth(1)).toHaveAttribute('href', '/books/2?tab=reflections')
  if (isMobile) {
    await expect(page.getByRole('combobox', { name: '历史对话' })).toHaveValue('9')
  } else {
    await expect(page.getByRole('link', { name: '最近有点忙，帮我把阅读计划放慢一点' })).toHaveAttribute('aria-current', 'page')
    await page.getByTestId('assistant-sidebar-collapse').click()
    await expect(page.getByTestId('assistant-sidebar')).toBeHidden()
    await page.getByTestId('assistant-sidebar-expand').click()
    await expect(page.getByTestId('assistant-sidebar')).toBeVisible()
  }

  const proposal = page.getByTestId('assistant-plan-proposal')
  await expect(proposal).toContainText('把每日阅读从 30 分钟调到 20 分钟')
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
  await page.screenshot({ path: info.outputPath('assistant.png'), fullPage: true })
  await proposal.getByRole('button', { name: '采用调整' }).click()
  await expect(proposal).toContainText('已采用，新的计划已生效。')
  expect(decisions).toEqual(['confirm'])
})
