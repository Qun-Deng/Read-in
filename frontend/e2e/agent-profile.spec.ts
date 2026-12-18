import { expect, test } from '@playwright/test'

test('manages preferences in settings and creates an active reading plan', async ({ page }, info) => {
  await page.addInitScript(() => sessionStorage.setItem('readin.auth.token', 'test-jwt'))
  // Never let an unmocked settings call reach the developer's running backend.
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    throw new Error('Missing profile fixture: ' + new URL(route.request().url()).pathname)
  })

  let profile = {
    version: 1,
    updatedAt: '2026-12-07T08:00:00Z',
    explicitPreferences: [{
      id: 1,
      type: 'TOPIC',
      value: '社会议题',
      stance: 'LIKE',
      origin: 'EXPLICIT',
      confidence: null,
      statement: null,
      status: 'ACTIVE',
      evidence: [],
      lastObservedAt: null,
      createdAt: '2026-12-01T08:00:00Z',
      updatedAt: '2026-12-01T08:00:00Z',
    }],
    inferredFacets: [{
      id: 2,
      type: 'READING_WINDOW',
      value: '21:00-23:00',
      stance: 'NEUTRAL',
      origin: 'INFERRED',
      confidence: 0.82,
      statement: '你最近更常在晚间集中阅读，并愿意沿着一个主题继续深入。',
      status: 'ACTIVE',
      evidence: [{
        type: 'READING_SESSION',
        sourceId: 9,
        bookId: 7,
        label: '12 月 6 日晚间阅读',
      }],
      lastObservedAt: '2026-12-06T13:15:00Z',
      createdAt: '2026-12-06T13:15:00Z',
      updatedAt: '2026-12-06T13:15:00Z',
    }],
  }
  const planItem = {
    id: 17,
    bookId: 7,
    bookTitle: '窗边的时间',
    scheduledDate: '2026-12-07',
    startSpineIndex: 2,
    startChunkIndex: 4,
    endSpineIndex: 2,
    endChunkIndex: 9,
    plannedMinutes: 20,
    position: 1,
    status: 'PLANNED',
  }
  const activePlan = {
    id: 5,
    version: 1,
    status: 'ACTIVE',
    startDate: '2026-12-07',
    endDate: '2026-12-13',
    dailyMinutes: 20,
    sourceProposalId: 11,
    createdAt: '2026-12-07T08:00:00Z',
    updatedAt: '2026-12-07T08:00:00Z',
    items: [planItem],
  }
  const proposal = {
    id: 11,
    requestId: 'request-id',
    kind: 'INITIAL',
    status: 'PENDING',
    basePlanId: null,
    basePlanVersion: null,
    input: {
      startDate: '2026-12-07',
      days: 7,
      dailyMinutes: 20,
      selectedBookIds: [8],
    },
    draft: {
      startDate: '2026-12-07',
      endDate: '2026-12-13',
      dailyMinutes: 20,
      estimatedCharsPerMinute: 500,
      estimated: true,
      overCapacity: true,
      intensity: 'BALANCED',
      rankedBookIds: [7, 8],
      items: [{
        bookId: 7,
        bookTitle: '窗边的时间',
        scheduledDate: '2026-12-07',
        startSpineIndex: 2,
        startChunkIndex: 4,
        endSpineIndex: 2,
        endChunkIndex: 9,
        plannedMinutes: 20,
        position: 1,
      }],
      diff: null,
    },
    explanation: null,
    expiresAt: new Date(Date.now() + 30 * 60_000).toISOString(),
    confirmedAt: null,
    createdAt: new Date().toISOString(),
  }
  let planRequest: Record<string, unknown> | null = null
  let preferenceRequest: Record<string, unknown> | null = null
  let currentPlan: typeof activePlan | null = null
  const scrollContentTop = () => page.locator('main > section').evaluate(element => element.scrollTo({ top: 0 }))

  await page.route('**/api/auth/me', route => route.fulfill({
    json: { code: 200, message: 'ok', data: { userId: 7, username: 'reader' } },
  }))
  await page.route('**/api/settings/deepseek', route => route.fulfill({
    json: { code: 200, message: 'ok', data: { enabled: false, model: 'deepseek-flash', keySuffix: null } },
  }))
  await page.route(/\/api\/ai\/usage\/summary(?:\?.*)?$/, route => route.fulfill({
    json: {
      code: 200,
      message: 'ok',
      data: {
        windowDays: 30,
        totalCalls: 4,
        successCalls: 4,
        failedCalls: 0,
        budgetBlockedCalls: 0,
        fallbackCalls: 0,
        promptTokens: 1600,
        completionTokens: 420,
        totalTokens: 2020,
        totalCostUsd: 0.0005,
        actualUsageCalls: 4,
        estimatedUsageCalls: 0,
        unknownUsageCalls: 0,
        avgLatencyMs: 520,
        avgFirstTokenMs: 140,
        byPhase: [{ key: 'ANSWER', calls: 4, totalTokens: 2020, totalCostUsd: 0.0005, avgLatencyMs: 520 }],
        byModel: [{ key: 'gpt-4o-mini', calls: 4, totalTokens: 2020, totalCostUsd: 0.0005, avgLatencyMs: 520 }],
        byTaskKind: [{ key: 'EXPLAIN_SELECTION', calls: 4, totalTokens: 2020, totalCostUsd: 0.0005, avgLatencyMs: 520 }],
      },
    },
  }))
  await page.route('**/api/ai/budget', route => route.fulfill({
    json: {
      code: 200,
      message: 'ok',
      data: {
        enabled: false,
        byokExempt: true,
        userUsingByok: false,
        softDegraded: false,
        dailyTokensUsed: 2020,
        dailyTokenLimit: 200000,
        dailyCostUsdUsed: 0.0005,
        dailyCostUsdLimit: 2.0,
        monthlyCostUsdUsed: 0.0005,
        monthlyCostUsdLimit: 20.0,
        perRunTokenLimit: 30000,
        perRunCostUsdLimit: 0.25,
      },
    },
  }))
  await page.route('**/api/ai/gateway/status', route => route.fulfill({
    json: {
      code: 200,
      message: 'ok',
      data: {
        routingEnabled: false,
        budgetEnabled: false,
        streamUsageEnabled: true,
        userUsingByok: false,
        providers: ['system'],
        routes: {},
        circuitBreakers: { llm: 'CLOSED' },
      },
    },
  }))
  await page.route(url => url.pathname === '/api/memories', route => route.fulfill({
    json: { code: 200, message: 'ok', data: [] },
  }))
  await page.route('**/api/memory/brief', route => route.fulfill({
    json: {
      code: 200,
      message: 'ok',
      data: {
        version: 1,
        contentMd: '## 显式偏好（最高优先级）\n- 偏爱社会议题',
        tokenCount: 32,
        userEditedAt: null,
        updatedAt: '2026-12-07T08:00:00Z',
      },
    },
  }))
  await page.route('**/api/profile', route => route.fulfill({
    json: { code: 200, message: 'ok', data: profile },
  }))
  await page.route('**/api/profile/preferences', async (route) => {
    const body = route.request().postDataJSON()
    preferenceRequest = body
    const facet = {
      id: 3,
      type: body.type,
      value: body.value,
      stance: body.stance,
      origin: 'EXPLICIT',
      confidence: null,
      statement: null,
      status: 'ACTIVE',
      evidence: [],
      lastObservedAt: null,
      createdAt: new Date().toISOString(),
      updatedAt: new Date().toISOString(),
    }
    profile = {
      ...profile,
      version: 2,
      explicitPreferences: [facet, ...profile.explicitPreferences],
      updatedAt: new Date().toISOString(),
    }
    await route.fulfill({ json: { code: 200, message: 'ok', data: facet } })
  })
  await page.route(/\/api\/books(?:\?.*)?$/, route => route.fulfill({
    json: {
      code: 200,
      message: 'ok',
      data: {
        records: [
          {
            id: 7,
            title: '窗边的时间',
            fileName: 'time.epub',
            fileSize: 1000,
            status: 'READING',
            createdAt: '2026-12-07T08:00:00Z',
          },
          {
            id: 8,
            title: '雨声的方法',
            fileName: 'rain.epub',
            fileSize: 1000,
            status: 'UNREAD',
            createdAt: '2026-12-07T08:00:00Z',
          },
        ],
        page: 1,
        size: 100,
        total: 2,
        pages: 1,
      },
    },
  }))
  await page.route('**/api/plans/book-limit', route => route.fulfill({ json: { code: 200, data: 10 } }))
  await page.route('**/api/plans/active', route => route.fulfill({
    json: { code: 200, message: 'ok', data: currentPlan },
  }))
  await page.route('**/api/plans/proposals', async (route) => {
    planRequest = route.request().postDataJSON()
    await route.fulfill({ json: { code: 200, message: 'ok', data: proposal } })
  })
  await page.route('**/api/plans/proposals/11/confirm', (route) => {
    currentPlan = activePlan
    return route.fulfill({ json: { code: 200, message: 'ok', data: activePlan } })
  })

  // The legacy profile URL lands on the preferences section of settings.
  await page.goto('/profile')
  await expect(page).toHaveURL(/\/settings#preferences$/)
  await expect(page.getByRole('heading', { name: '个人设置', level: 1 })).toBeVisible()
  await expect(page.getByRole('heading', { name: '阅读偏好' })).toBeVisible()
  await expect(page.getByText('你最近更常在晚间集中阅读')).toBeVisible()

  await page.getByRole('button', { name: '新增偏好' }).click()
  await page.getByPlaceholder('例如：社会议题').fill('城市生活')
  await page.getByRole('button', { name: '保存偏好' }).click()
  await expect(page.getByText('偏好已添加')).toBeVisible()
  expect(preferenceRequest).toEqual({ type: 'TOPIC', value: '城市生活', stance: 'LIKE' })
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
  await scrollContentTop()
  await page.screenshot({ path: info.outputPath('profile.png'), scale: 'css' })

  await page.goto('/profile?tab=plan')
  await expect(page).toHaveURL(/\/progress$/)
  await expect(page.getByRole('heading', { name: '阅读进程', level: 1 })).toBeVisible()
  await expect(page.getByRole('tab', { name: '阅读计划', selected: true })).toBeVisible()
  await expect(page.getByRole('heading', { name: '还没有进行中的阅读计划' })).toBeVisible()
  await page.getByRole('button', { name: '生成计划' }).click()
  await page.getByRole('checkbox').check()
  await page.getByRole('button', { name: '生成计划提案' }).click()
  await expect(page.getByRole('heading', { name: '初始计划提案' })).toBeVisible()
  expect(planRequest).toEqual(expect.objectContaining({
    requestId: expect.any(String),
    days: 7,
    dailyMinutes: 20,
    selectedBookIds: [8],
  }))
  expect(planRequest).not.toHaveProperty('userId')
  await scrollContentTop()
  await page.screenshot({ path: info.outputPath('proposal.png'), scale: 'css' })
  await page.getByRole('button', { name: '确认并启用' }).click()
  await expect(page.getByRole('heading', { name: '当前阅读计划' })).toBeVisible()
  await expect(page.getByText('阅读计划已启用')).toBeVisible()
  await expect(page.getByRole('combobox', { name: '计划项状态' })).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
  await scrollContentTop()
  await page.screenshot({ path: info.outputPath('active-plan.png'), scale: 'css' })
  await page.goto('/settings')
  await expect(page.getByRole('heading', { name: 'AI 用量与预算' })).toBeVisible()
  await expect(page.getByText('2,020', { exact: true })).toBeVisible()
  await expect(page.getByText('城市生活')).toBeVisible()
})
