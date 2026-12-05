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

  await page.getByRole('link', { name: '打开' }).click()
  await expect(page).toHaveURL(/\/read\/\d+$/)
  await expect(page.getByLabel('EPUB 阅读区域')).toBeVisible()
  await expect(page.frameLocator('iframe').getByText('Chapter One')).toBeVisible()
  const progressSaved = page.waitForResponse(
    (response) => response.url().includes('/progress') && response.request().method() === 'PUT',
  )
  await page.getByRole('button', { name: '下一页' }).click()
  await expect(page.getByText(/已读 \d+%/)).not.toHaveText('已读 0%')
  await progressSaved
  await page.getByRole('button', { name: '阅读设置' }).click()
  await page.getByRole('button', { name: '夜间' }).click()
  await expect.poll(() => page.evaluate(() => localStorage.getItem('readin.reader.preferences')))
    .toContain('"theme":"night"')
  const sessionSaved = page.waitForResponse(
    (response) => response.url().includes('/sessions') && response.request().method() === 'POST',
  )
  await page.getByRole('button', { name: '返回书架' }).click()
  await sessionSaved
  await expect(page.getByRole('heading', { name: 'E2E 阅读测试' })).toBeVisible()
  await expect(page.getByText(/[1-9]\d*%/).first()).toBeVisible()

  await page.getByRole('combobox', { name: /书籍阅读状态/ }).selectOption('FINISHED')
  await expect(page.getByText('阅读状态已更新')).toBeVisible()
  await expect(page.getByRole('combobox', { name: /书籍阅读状态/ })).toHaveValue('FINISHED')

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
  <manifest>
    <item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine>
    <itemref idref="chapter"/>
  </spine>
</package>`
  const body = 'Reader integration text. '.repeat(220)
  const chapter = `<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml">
  <head><title>Chapter One</title></head>
  <body><h1>Chapter One</h1><p>${body}</p></body>
</html>`
  return Buffer.from(
    zipSync(
      {
        mimetype: [strToU8('application/epub+zip'), { level: 0 }],
        'META-INF/container.xml': strToU8(container),
        'OEBPS/content.opf': strToU8(opf),
        'OEBPS/chapter.xhtml': strToU8(chapter),
      },
      { level: 6 },
    ),
  )
}
