import { expect, test } from '@playwright/test'
import { zipSync, strToU8 } from 'fflate'

test('registers, uploads an EPUB, updates status, and deletes it', async ({ page }) => {
  const username = `web_${Date.now().toString(36)}`

  await page.goto('/login')
  await page.getByRole('tab', { name: '注册' }).click()
  await page.getByLabel('用户名').fill(username)
  await page.getByLabel('昵称').fill('端到端读者')
  await page.getByLabel('密码').fill('password123')
  await page.getByRole('button', { name: '创建账号' }).click()

  await expect(page.getByRole('heading', { name: /今天读点什么/ })).toBeVisible()
  await expect(page.getByRole('heading', { name: '书架还是空的' })).toBeVisible()

  await page.getByRole('button', { name: '上传 EPUB' }).click()
  await page.locator('input[type="file"]').setInputFiles({
    name: 'E2E 阅读测试.epub',
    mimeType: 'application/epub+zip',
    buffer: minimalEpub('E2E 阅读测试'),
  })
  await page.getByRole('button', { name: '上传', exact: true }).click()

  await expect(page.getByText('书籍已上传，正在解析')).toBeVisible()
  await expect(page.getByRole('heading', { name: 'E2E 阅读测试' })).toBeVisible()
  await expect(page.getByText('排队中')).toBeVisible()

  await page.getByRole('combobox', { name: /书籍阅读状态/ }).selectOption('READING')
  await expect(page.getByText('阅读状态已更新')).toBeVisible()
  await expect(page.getByRole('combobox', { name: /书籍阅读状态/ })).toHaveValue('READING')

  await page.getByTitle('删除书籍').click()
  await page.getByRole('button', { name: '删除', exact: true }).click()
  await expect(page.getByText('书籍已删除')).toBeVisible()
  await expect(page.getByRole('heading', { name: '书架还是空的' })).toBeVisible()
})

function minimalEpub(title: string): Buffer {
  const container = `<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>`
  const opf = `<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:title>${title}</dc:title>
  </metadata>
</package>`
  return Buffer.from(
    zipSync(
      {
        mimetype: [strToU8('application/epub+zip'), { level: 0 }],
        'META-INF/container.xml': strToU8(container),
        'OEBPS/content.opf': strToU8(opf),
      },
      { level: 6 },
    ),
  )
}
