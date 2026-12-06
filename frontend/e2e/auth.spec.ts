import { expect, test } from '@playwright/test'

test('renders the authentication visual sample on desktop and mobile', async ({ page }) => {
  await page.goto('/login')

  await expect(page.getByRole('heading', { name: '重新回到书页之间' })).toBeVisible()
  await expect(page.getByAltText('窗边木桌上摊开的书、眼镜与茶杯')).toBeVisible()
  await expect(page.getByRole('tab', { name: '登录' })).toHaveAttribute('aria-selected', 'true')

  await page.getByRole('tab', { name: '注册' }).click()
  await expect(page.getByRole('heading', { name: '留一处安静给自己' })).toBeVisible()
  await expect(page.getByLabel('昵称')).toBeVisible()

  const dimensions = await page.evaluate(() => ({
    viewport: document.documentElement.clientWidth,
    content: document.documentElement.scrollWidth,
  }))
  expect(dimensions.content).toBeLessThanOrEqual(dimensions.viewport)
})
