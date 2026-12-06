import { expect, test } from '@playwright/test'

test.beforeEach(async ({ page, isMobile }) => {
  test.skip(isMobile, 'This stage is intentionally desktop-only.')
  await page.goto('/login')
  await page.evaluate(() => document.fonts.ready)
})

test('keeps the editorial split and form behavior across desktop sizes', async ({ page }, testInfo) => {
  for (const viewport of [{ width: 1280, height: 720 }, { width: 1536, height: 864 }, { width: 1920, height: 1080 }]) {
    await page.setViewportSize(viewport)
    const gallery = page.getByLabel('经典阅读名言')
    expect(Math.abs((await gallery.boundingBox())!.width - viewport.width * 0.58)).toBeLessThan(1)
    await expect(gallery).toHaveCSS('background-color', 'rgb(243, 241, 236)')
    await expect(page.getByLabel('登录与注册')).toHaveCSS('background-color', 'rgb(252, 251, 249)')
    await page.getByLabel('用户名', { exact: true }).fill('reader')
    const password = page.locator('input[name="password"]')
    await password.fill('sample-password')
    await page.screenshot({ path: testInfo.outputPath(`login-${viewport.width}.png`) })
    await page.getByRole('tab', { name: '注册' }).click()
    await expect(page.getByLabel('昵称（可选）')).toBeVisible()
    await expect(page.getByLabel('用户名', { exact: true })).toHaveValue('reader')
    await expect(password).toHaveValue('sample-password')
    await expect(password).toHaveAttribute('autocomplete', 'new-password')
    await page.getByRole('button', { name: '显示密码' }).click()
    await expect(password).toHaveAttribute('type', 'text')
    await page.getByRole('button', { name: '隐藏密码' }).click()
    const submit = page.getByRole('button', { name: '创建账号' })
    await expect(submit).toHaveCSS('background-color', 'rgb(26, 25, 24)')
    const bounds = (await submit.boundingBox())!
    expect(bounds.y + bounds.height).toBeLessThan(viewport.height)
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(viewport.width)
    await page.screenshot({ path: testInfo.outputPath(`register-${viewport.width}.png`) })
    await page.getByRole('tab', { name: '登录' }).click()
  }
})

test('flows horizontally in alternating directions and pauses only the hovered row', async ({ page }) => {
  const tracks = page.getByTestId('quote-track')
  const offsets = () => tracks.evaluateAll((items) => items.map((item) =>
    new DOMMatrixReadOnly(getComputedStyle(item).transform).m41))
  await expect(tracks).toHaveCount(4)
  const start = await offsets()
  for (let index = 0; index < 4; index++) {
    if (index % 2 === 0) {
      await expect.poll(async () => (await offsets())[index]).toBeLessThan(start[index]! - 2)
    } else {
      await expect.poll(async () => (await offsets())[index]).toBeGreaterThan(start[index]! + 2)
    }
  }
  const states = () => tracks.evaluateAll((items) => items.map((item) => getComputedStyle(item).animationPlayState))
  await page.getByTestId('quote-row').first().hover()
  await expect.poll(states).toEqual(['paused', 'running', 'running', 'running'])
  const paused = (await offsets())[0]
  await page.waitForTimeout(250)
  expect((await offsets())[0]).toBe(paused)
  await page.getByRole('tab', { name: '登录' }).hover()
  await expect.poll(states).toEqual(['running', 'running', 'running', 'running'])
  await page.getByTestId('quote-row').nth(1).focus()
  await expect.poll(states).toEqual(['running', 'paused', 'running', 'running'])
})

test('loops without a jump and exposes each quote only once', async ({ page }) => {
  await expect(page.getByRole('figure')).toHaveCount(12)
  const jumps = await page.getByTestId('quote-track').evaluateAll((tracks) => tracks.map((track) => {
    const animation = track.getAnimations()[0]!
    const timing = animation.effect!.getTiming()
    const boundary = Number(timing.duration) + timing.delay
    const [first, duplicate] = Array.from(track.children)
    const reverse = timing.direction === 'reverse'
    animation.pause()
    animation.currentTime = boundary - 1
    const before = (reverse ? first! : duplicate!).getBoundingClientRect().left
    animation.currentTime = boundary + 1
    const after = (reverse ? duplicate! : first!).getBoundingClientRect().left
    return Math.abs(after - before)
  }))
  for (const jump of jumps) expect(jump).toBeLessThan(1)
})

test('respects reduced motion while keeping every quote reachable', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' })
  const rows = page.getByTestId('quote-row')
  await expect(rows.first()).toHaveCSS('mask-image', 'none')
  for (const row of await rows.all()) {
    await expect(row.getByTestId('quote-track')).toHaveCSS('animation-name', 'none')
    expect(await row.evaluate((element) => element.scrollWidth > element.clientWidth)).toBe(true)
    await row.evaluate((element) => { element.scrollLeft = 300 })
    expect(await row.evaluate((element) => element.scrollLeft)).toBe(300)
  }
  await expect(page.getByRole('figure')).toHaveCount(12)
})
