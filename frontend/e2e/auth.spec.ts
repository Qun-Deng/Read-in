import { expect, test } from '@playwright/test'

test('renders the animated authentication visual sample on desktop', async ({ page, isMobile }) => {
  test.skip(isMobile, 'This stage is intentionally desktop-only.')
  await page.goto('/login')

  await expect(page.getByRole('heading', { name: '重新回到书页之间' })).toBeVisible()
  await expect(page.getByLabel('经典阅读名言')).toBeAttached()
  await expect(page.getByRole('tab', { name: '登录' })).toHaveAttribute('aria-selected', 'true')

  const track = page.getByTestId('quote-track').first()
  const firstTransform = await track.evaluate((element) => getComputedStyle(element).transform)
  await page.waitForTimeout(1_100)
  const secondTransform = await track.evaluate((element) => getComputedStyle(element).transform)
  expect(secondTransform).not.toBe(firstTransform)

  await page.getByTestId('quote-column').first().hover()
  await expect.poll(() => track.evaluate((element) => getComputedStyle(element).animationPlayState))
    .toBe('paused')

  await page.getByRole('tab', { name: '注册' }).click()
  await expect(page.getByRole('heading', { name: '留一处安静给自己' })).toBeVisible()
  await expect(page.getByLabel('昵称')).toBeVisible()
})
