import { expect, test } from '@playwright/test'

const emptyHome = {
  continueReading: [],
  rhythm: { todaySeconds: 0, weekSeconds: 0, activeDaysThisWeek: 0, streakDays: 0 },
  counts: { books: 0, notes: 0, reflections: 0, concepts: 0, links: 0 },
  recentNotes: [],
  latestReflection: null,
  topConcepts: [],
  linksThisWeek: 0,
}

async function mockEmptyHome(page: import('@playwright/test').Page): Promise<void> {
  await page.route('**/api/home**', (route) => route.fulfill({ json: { code: 200, data: emptyHome } }))
  await page.route('**/api/plans/active', (route) => route.fulfill({ json: { code: 200, data: null } }))
}

const key = 'readin.auth.token'
const user = { userId: 7, username: 'reader', nickname: 'Reader' }
const loginResponse = { ...user, token: 'test-jwt' }

test.beforeEach(async ({ isMobile }) => {
  test.skip(isMobile, 'This stage is intentionally desktop-only.')
})

test('validates, registers, and presents failed login inline without duplicate requests', async ({ page }, testInfo) => {
  let requests = 0
  let release!: () => void
  const waiting = new Promise<void>((resolve) => { release = resolve })
  await page.route('**/api/auth/register', async (route) => {
    requests++
    expect(route.request().postDataJSON()).toEqual({ username: 'reader', password: 'secret123', nickname: 'Reader' })
    await waiting
    await route.fulfill({ json: { code: 200, message: 'ok', data: null } })
  })
  await page.route('**/api/auth/login', async (route) => {
    expect(route.request().headers().authorization).toBeUndefined()
    await route.fulfill({ status: 401, json: { code: 401, message: '用户名或密码错误', data: null } })
  })
  await page.goto('/login')
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('用户名')
  await page.getByRole('tab', { name: '注册' }).click()
  await page.getByPlaceholder('用户名', { exact: true }).fill('reader')
  await page.getByPlaceholder('密码', { exact: true }).fill('secret123')
  await page.getByPlaceholder('昵称（可选）').fill('Reader')
  await page.getByRole('button', { name: '创建账号' }).click()
  await expect(page.getByRole('button', { name: '提交中' })).toBeDisabled()
  await expect(page.getByRole('tab', { name: '登录' })).toBeDisabled()
  await page.locator('form').dispatchEvent('submit')
  await expect.poll(() => requests).toBe(1)
  release()
  await expect(page.getByRole('status')).toHaveText('账号已创建，请登录')
  await page.getByPlaceholder('密码', { exact: true }).fill('incorrect')
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page.getByRole('alert')).toHaveText('用户名或密码错误')
  await expect(page).toHaveURL(/\/login$/)
  await page.screenshot({ path: testInfo.outputPath('login-error.png') })
})

for (const remember of [false, true]) {
  test(`persists a ${remember ? 'remembered' : 'tab-only'} login, restores it and signs out`, async ({ page }, testInfo) => {
    const browserErrors: string[] = []
    page.on('pageerror', (error) => browserErrors.push(error.message))
    let meRequests = 0
    await page.route('**/api/auth/login', (route) => route.fulfill({ json: { code: 200, data: loginResponse } }))
    await page.route('**/api/auth/me', async (route) => {
      meRequests++
      expect(route.request().headers().authorization).toBe('Bearer test-jwt')
      await route.fulfill({ json: { code: 200, data: user } })
    })
    await page.route('**/api/books**', (route) => route.fulfill({
      json: { code: 200, data: { records: [], page: 1, size: 10, total: 0, pages: 0 } },
    }))
    await mockEmptyHome(page)
    await page.goto('/')
    await expect(page).toHaveURL(/\/login$/)
    await page.getByPlaceholder('用户名', { exact: true }).fill('reader')
    await page.getByPlaceholder('密码', { exact: true }).fill('secret123')
    await page.getByRole('checkbox', { name: '保持登录' }).setChecked(remember)
    await page.getByRole('button', { name: '登录', exact: true }).click()
    await expect(page.getByRole('heading', { name: '仪表盘' })).toBeVisible()
    expect(await page.evaluate((key) => [localStorage.getItem(key), sessionStorage.getItem(key)], key))
      .toEqual(remember ? ['test-jwt', null] : [null, 'test-jwt'])
    await page.reload()
    await expect(page.getByRole('heading', { name: '仪表盘' })).toBeVisible()
    expect(meRequests).toBe(1)
    await page.goto('/login')
    await expect(page).toHaveURL(/\/$/)
    await expect(page.getByTestId('home-welcome')).toBeVisible()
    await page.screenshot({ path: testInfo.outputPath('home-empty.png') })
    await page.getByRole('link', { name: '个人设置' }).click()
    await page.getByRole('button', { name: '退出登录' }).click()
    await expect(page).toHaveURL(/\/login$/)
    expect(await page.evaluate((key) => [localStorage.getItem(key), sessionStorage.getItem(key)], key)).toEqual([null, null])
    await page.goBack()
    await expect(page).toHaveURL(/\/login$/)
    expect(browserErrors).toEqual([])
  })
}

test('clears an expired token without a redirect loop', async ({ page }) => {
  await page.addInitScript((key) => localStorage.setItem(key, 'expired'), key)
  let requests = 0
  await page.route('**/api/auth/me', async (route) => {
    requests++
    await route.fulfill({ status: 401, json: { code: 401, message: 'Unauthorized' } })
  })
  await page.goto('/')
  await expect(page).toHaveURL(/\/login$/)
  await expect(page.getByRole('button', { name: '登录', exact: true })).toBeVisible()
  expect(requests).toBe(1)
  expect(await page.evaluate((key) => localStorage.getItem(key), key)).toBeNull()
})

test('preserves a valid token through an outage and retries restoration', async ({ page }) => {
  await page.addInitScript((key) => sessionStorage.setItem(key, 'test-jwt'), key)
  let requests = 0
  await page.route('**/api/auth/me', async (route) => {
    requests++
    if (requests === 1) {
      await route.fulfill({ status: 503, json: { code: 503, message: 'Unavailable' } })
    } else {
      await route.fulfill({ json: { code: 200, data: user } })
    }
  })
  await page.route('**/api/books**', (route) => route.fulfill({
    json: { code: 200, data: { records: [], page: 1, size: 10, total: 0, pages: 0 } },
  }))
  await mockEmptyHome(page)
  await page.goto('/')
  await expect(page.getByRole('heading', { name: '连接暂时中断' })).toBeVisible()
  expect(await page.evaluate((key) => sessionStorage.getItem(key), key)).toBe('test-jwt')
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await expect(page.getByTestId('home-welcome')).toBeVisible()
  expect(requests).toBe(2)
})

test('registers and logs in against the local backend', async ({ page }) => {
  test.skip(!process.env.AUTH_SMOKE_USER, 'Enable only with a disposable local test account.')
  const username = process.env.AUTH_SMOKE_USER!
  await page.goto('/login')
  await page.getByRole('tab', { name: '注册' }).click()
  await page.getByPlaceholder('用户名', { exact: true }).fill(username)
  await page.getByPlaceholder('密码', { exact: true }).fill('Smoke-password-42')
  await page.getByRole('button', { name: '创建账号' }).click()
  await expect(page.getByRole('status')).toHaveText('账号已创建，请登录')
  await page.getByRole('tab', { name: '注册' }).click()
  await page.getByPlaceholder('密码', { exact: true }).fill('Smoke-password-42')
  await page.getByRole('button', { name: '创建账号' }).click()
  await expect(page.getByRole('alert')).toHaveText('Username already exists')
  await page.getByRole('tab', { name: '登录' }).click()
  await page.getByPlaceholder('密码', { exact: true }).fill('wrong-password')
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page.getByRole('alert')).toHaveText('用户名或密码错误')
  await page.getByPlaceholder('密码', { exact: true }).fill('Smoke-password-42')
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page.getByRole('heading', { name: '仪表盘' })).toBeVisible()
  await expect(page.getByText('书桌还空着')).toBeVisible()
  await page.reload()
  await expect(page.getByRole('heading', { name: '仪表盘' })).toBeVisible()
  await page.getByRole('link', { name: '个人设置' }).click()
  await page.getByRole('button', { name: '退出登录' }).click()
  await expect(page).toHaveURL(/\/login$/)
})
