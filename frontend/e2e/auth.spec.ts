import { expect, test } from '@playwright/test'

test('switches between login and registration', async ({ page }) => {
  await page.goto('/login')
  await expect(page.getByRole('heading', { name: '回到你的书页' })).toBeVisible()
  await page.getByRole('tab', { name: '注册' }).click()
  await expect(page.getByRole('heading', { name: '建立你的阅读空间' })).toBeVisible()
  await expect(page.getByLabel('昵称')).toBeVisible()
  await expect(page.locator('body')).not.toHaveJSProperty('scrollWidth', 0)
})
