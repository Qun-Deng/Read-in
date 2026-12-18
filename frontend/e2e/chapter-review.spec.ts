import { expect, test, type Page } from '@playwright/test'

function crc32(data: Buffer): number {
  let crc = 0xffffffff
  for (const byte of data) {
    crc ^= byte
    for (let i = 0; i < 8; i++) {
      crc = (crc >>> 1) ^ (0xedb88320 & -(crc & 1))
    }
  }
  return (crc ^ 0xffffffff) >>> 0
}

function buildStoredZip(entries: Array<{ name: string; content: string }>): Buffer {
  const locals: Buffer[] = []
  const centrals: Buffer[] = []
  let offset = 0
  for (const entry of entries) {
    const nameBuf = Buffer.from(entry.name, 'utf8')
    const dataBuf = Buffer.from(entry.content, 'utf8')
    const crc = crc32(dataBuf)

    const local = Buffer.alloc(30 + nameBuf.length)
    local.writeUInt32LE(0x04034b50, 0)
    local.writeUInt16LE(20, 4)
    local.writeUInt16LE(0, 6)
    local.writeUInt16LE(0, 8)
    local.writeUInt32LE(crc, 14)
    local.writeUInt32LE(dataBuf.length, 18)
    local.writeUInt32LE(dataBuf.length, 22)
    local.writeUInt16LE(nameBuf.length, 26)
    nameBuf.copy(local, 30)
    locals.push(local, dataBuf)

    const central = Buffer.alloc(46 + nameBuf.length)
    central.writeUInt32LE(0x02014b50, 0)
    central.writeUInt16LE(20, 4)
    central.writeUInt16LE(20, 6)
    central.writeUInt16LE(0, 8)
    central.writeUInt16LE(0, 10)
    central.writeUInt32LE(crc, 16)
    central.writeUInt32LE(dataBuf.length, 20)
    central.writeUInt32LE(dataBuf.length, 24)
    central.writeUInt16LE(nameBuf.length, 28)
    central.writeUInt32LE(offset, 42)
    nameBuf.copy(central, 46)
    centrals.push(central)

    offset += local.length + dataBuf.length
  }

  const centralDir = Buffer.concat(centrals)
  const eocd = Buffer.alloc(22)
  eocd.writeUInt32LE(0x06054b50, 0)
  eocd.writeUInt16LE(entries.length, 8)
  eocd.writeUInt16LE(entries.length, 10)
  eocd.writeUInt32LE(centralDir.length, 12)
  eocd.writeUInt32LE(offset, 16)
  return Buffer.concat([...locals, centralDir, eocd])
}

const entries = [
  { name: 'mimetype', content: 'application/epub+zip' },
  {
    name: 'META-INF/container.xml',
    content: `<?xml version="1.0"?>
      <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
        <rootfiles>
          <rootfile full-path="OEBPS/book.opf" media-type="application/oebps-package+xml"/>
        </rootfiles>
      </container>`,
  },
  {
    name: 'OEBPS/book.opf',
    content: `<?xml version="1.0"?>
      <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
        <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
          <dc:identifier id="uid">test-book</dc:identifier><dc:title>窗边的时间</dc:title><dc:language>zh</dc:language>
        </metadata>
        <manifest>
          <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
          <item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>
          <item id="b" href="b.xhtml" media-type="application/xhtml+xml"/>
        </manifest>
        <spine><itemref idref="a"/><itemref idref="b"/></spine>
      </package>`,
  },
  {
    name: 'OEBPS/nav.xhtml',
    content: '<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>目录</title></head><body><nav epub:type="toc"><ol><li><a href="a.xhtml">序</a></li><li><a href="b.xhtml">第二章 雨声</a></li></ol></nav></body></html>',
  },
  {
    name: 'OEBPS/a.xhtml',
    content: '<html xmlns="http://www.w3.org/1999/xhtml"><head><title>序</title></head><body><h1>序</h1><p>清晨，车站的钟响了。</p></body></html>',
  },
  {
    name: 'OEBPS/b.xhtml',
    content: '<html xmlns="http://www.w3.org/1999/xhtml"><head><title>第二章 雨声</title></head><body><h1>第二章 雨声</h1><p>我把钟收进抽屉，改用窗外的雨声计时。</p></body></html>',
  },
]
const TEST_EPUB = buildStoredZip(entries)
const PAGED_EPUB = buildStoredZip(entries.map(({ name, content }) => {
  if (name === 'OEBPS/nav.xhtml') {
    content = content.replace('序</a>', '序</a><ol><li><a href="a.xhtml#station">车站</a></li></ol>')
  }
  if (name === 'OEBPS/a.xhtml' || name === 'OEBPS/b.xhtml') {
    const prose = '<p>清晨，车站的钟响了。远处传来淅淅沥沥的雨声，站台上的旅人收起了手里的报纸。</p>'.repeat(65)
    content = content.replace('</body>', prose + '<h2 id="station">车站</h2>' + prose + '</body>')
  }
  return { name, content }
}))

async function mockChapter(page: Page, status: string, epub: Buffer, gapDays?: number) {
  await page.addInitScript(() => sessionStorage.setItem('readin.auth.token', 'test-jwt'))
  await page.route('**/api/agent/requests/*/cancel', route => route.fulfill({
    json: { code: 200, data: { state: 'CANCELLED' } },
  }))
  await page.route('**/api/auth/me', route => route.fulfill({
    json: { code: 200, data: { userId: 7, username: 'reader' } },
  }))
  await page.route('**/api/agent/mcp/status', route => route.fulfill({
    json: { code: 200, data: [] },
  }))
  await page.route('**/api/books/7**', route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/books/7/file') {
      return route.fulfill({
        status: 200,
        contentType: 'application/epub+zip',
        body: epub,
      })
    }
    const responses: Record<string, unknown> = {
      '/api/books/7/progress': gapDays === undefined ? null : {
        cfi: 'epubcfi(/6/4!/4/2/1:0)', progressPercent: 47, spineIndex: 2,
        clientUpdatedAt: new Date(Date.now() - gapDays * 86_400_000).toISOString(),
      },
      '/api/books/7': { id: 7, title: '窗边的时间', fileName: 'time.epub', fileSize: epub.length },
      '/api/books/7/parse-status': { status },
      '/api/books/7/notes': { records: [] },
    }
    return route.fulfill({ json: { code: 200, data: responses[path] ?? null } })
  })
}

async function openChapter(page: Page, status = 'READY', openDrawer = true, epub = TEST_EPUB, gapDays?: number) {
  await mockChapter(page, status, epub, gapDays)
  await page.goto(gapDays === undefined ? '/read/7?spine=2' : '/read/7')
  if (!openDrawer) return
  await page.getByRole('button', { name: '伴读助手' }).click({ timeout: 12000 })
  await expect(page.getByRole('dialog')).toContainText('第二章 雨声')
  await page.getByRole('tab', { name: '本章回顾' }).click()
}

function mockBrief(page: Page) {
  const requests: { requestId: string, sessionId?: number, scope: { level: string }, intentHint?: string }[] = []
  const install = async () => {
    await page.route('**/api/agent/stream**', route => {
      const req = route.request().postDataJSON()
      requests.push(req)
      const done = {
        sessionId: 33, requestId: req.requestId, scopeLevel: req.scope.level, spoilerGuard: true,
        content: requests.length > 1 ? '后续回答' : req.intentHint === 'WHO_IS_THIS'
          ? '已读原文这样介绍「林舟」：“车站的值班员林舟” [C1]' : '清晨，车站的钟响了。 [C1]',
        citations: [{ label: 'C1', type: 'PASSAGE', refId: 5, bookId: 7, bookTitle: '窗边的时间',
          chapterTitle: '序', spineIndex: 1, cfi: null,
          excerpt: req.intentHint === 'WHO_IS_THIS' ? '车站的值班员林舟' : '清晨，车站的钟响了。' }], actions: [],
      }
      return route.fulfill({ contentType: 'text/event-stream', body: 'event:done\ndata:' + JSON.stringify(done) + '\n\n' })
    })
  }
  return { requests, install }
}

test('search clips results to the reading position, previews without saving and supports jump history', async ({ page }, info) => {
  await mockChapter(page, 'READY', TEST_EPUB)
  const saved: number[] = []
  page.on('request', req => {
    if (req.method() === 'PUT' && req.url().endsWith('/progress')) saved.push(req.postDataJSON().spineIndex)
  })
  await page.goto('/read/7')
  const title = page.frameLocator('iframe').first().locator('h1')
  await expect(title).toHaveText('序')
  await title.click()
  await page.keyboard.press('Control+f')
  const search = page.getByRole('dialog', { name: '书内搜索' })
  const input = search.getByRole('textbox')
  await input.fill('钟')
  await expect(search.getByRole('listitem')).toHaveCount(1)
  await expect(search).toContainText('车站')
  await expect(search).not.toContainText('雨声')
  await search.getByRole('button', { name: '整本书' }).click()
  await expect(search.getByRole('listitem')).toHaveCount(2)
  await page.screenshot({ path: info.outputPath('book-search.png') })
  await search.getByRole('button', { name: /抽屉/ }).click()
  await expect(title).toHaveText('第二章 雨声')
  await expect(search.getByRole('button', { name: '返回原页' })).toBeEnabled()
  await page.keyboard.press('Escape')
  await expect(title).toHaveText('序')
  await expect(search).toHaveCount(0)
  expect(saved).not.toContain(2)
  expect(await page.evaluate(() => localStorage.getItem('readin.progress.7.7') ?? '')).not.toContain('"spineIndex":2')
  await page.getByRole('button', { name: '书内搜索' }).click()
  await expect(search.getByRole('button', { name: '已读防剧透' })).toHaveAttribute('aria-pressed', 'true')
  await search.getByRole('button', { name: '整本书' }).click()
  await input.fill('抽屉')
  await expect(search.getByRole('listitem')).toHaveCount(1)
  await input.press('Enter')
  await search.getByRole('button', { name: '从这里继续读' }).click()
  await expect(title).toHaveText('第二章 雨声')
  await page.getByRole('button', { name: '返回上一阅读位置' }).click()
  await expect(title).toHaveText('序')
  await page.getByRole('button', { name: '前往下一阅读位置' }).click()
  await expect(title).toHaveText('第二章 雨声')
})

test('offers a resume recap without calling the model, returns from the source and continues the same turn', async ({ page }, info) => {
  const { requests, install } = mockBrief(page)
  await install()
  const saves: number[] = []
  page.on('request', req => {
    if (req.method() === 'PUT' && req.url().endsWith('/progress')) saves.push(req.postDataJSON().spineIndex)
  })
  await openChapter(page, 'READY', false, TEST_EPUB, 8)
  const recap = page.getByRole('button', { name: '回顾前文', exact: true })
  await expect(recap).toBeVisible()
  expect(requests).toHaveLength(0)
  await page.screenshot({ path: info.outputPath('resume.png'), scale: 'css' })
  await recap.click()
  const brief = page.getByTestId('reading-brief')
  await expect(brief).toContainText('清晨')
  expect(requests).toEqual([expect.objectContaining({
    intentHint: 'RESUME_READING', scope: expect.objectContaining({ bookId: 7, level: 'READ_SO_FAR', spoilerGuard: true }),
  })])
  await page.screenshot({ path: info.outputPath('brief.png'), scale: 'css' })
  await brief.getByRole('button', { name: /序/ }).click()
  const back = page.getByRole('button', { name: /返回阅读位置/ })
  await expect(back).toBeEnabled()
  await expect(back).toContainText('序')
  await expect(page.frameLocator('iframe').first().locator('h1')).toHaveText('序')
  await back.click()
  await expect(page.frameLocator('iframe').first().locator('h1')).toHaveText('第二章 雨声')
  await brief.getByRole('button', { name: '继续追问' }).click()
  const drawer = page.getByRole('dialog')
  await expect(drawer).toContainText('清晨')
  expect(requests).toHaveLength(1)
  await drawer.getByRole('textbox').fill('后来呢？')
  await drawer.getByRole('button', { name: '发送', exact: true }).click()
  await expect(drawer).toContainText('后续回答')
  expect(requests[1]?.sessionId).toBe(33)
  expect(saves).not.toContain(1)
})

async function openIdentity(page: Page) {
  const epub = buildStoredZip(entries.map(({ name, content }) => ({
    name, content: content.replace('清晨，车站的钟响了。', '清晨，车站的值班员林舟敲响了钟。')
      .replace('我把钟收进抽屉', '我见林舟把钟收进抽屉'),
  })))
  await openChapter(page, 'READY', false, epub)
  const paragraph = page.frameLocator('iframe').first().locator('p').first()
  await expect(paragraph).toBeVisible()
  await paragraph.evaluate(el => {
    const range = el.ownerDocument.createRange()
    range.setStart(el.firstChild!, 2)
    range.setEnd(el.firstChild!, 4)
    const selection = el.ownerDocument.getSelection()!
    selection.removeAllRanges()
    selection.addRange(range)
  })
  await page.getByTestId('highlight-ask-trigger').click()
  await page.getByTestId('highlight-ask-who').click()
  const brief = page.getByTestId('reading-brief')
  await expect(brief).toContainText('值班员林舟')
  return brief
}

test('shows an anchored identity answer without losing the page or resending on expand', async ({ page }, info) => {
  const { requests, install } = mockBrief(page)
  await install()
  const brief = await openIdentity(page)
  expect(requests[0]).toMatchObject({ intentHint: 'WHO_IS_THIS',
    scope: { level: 'SELECTION', spoilerGuard: true, pageAnchorExcerpt: expect.stringMatching(/我见林舟$/), selection: { quote: '林舟' } } })
  const rect = await brief.boundingBox()
  expect(rect!.height).toBeGreaterThan(100)
  expect(rect!.x + rect!.width).toBeLessThanOrEqual(page.viewportSize()!.width)
  await page.screenshot({ path: info.outputPath('person.png'), scale: 'css' })
  await brief.getByRole('button', { name: '继续追问' }).click()
  await expect(page.getByRole('dialog')).toContainText('值班员林舟')
  expect(requests).toHaveLength(1)
})

test('linked reading asks permission, keeps the pair and only saves a confirmed draft', async ({ page }, info) => {
  const { requests, install } = mockBrief(page)
  await install()
  const brief = await openIdentity(page)
  const links: { readingLink: { step: string }, requestId: string, replyTo?: string, sessionId?: number }[] = []
  let saves = 0
  let closed = 0
  const payload = { linked: true, bookId: 7, content: '值班员和守夜人都在等待。' }
  await page.route('**/api/agent/links/81/close', route => {
    closed++
    return route.fulfill({ json: { code: 200, data: true } })
  })
  await page.route('**/api/agent/proposals/confirm', route => {
    saves++
    expect(route.request().postDataJSON()).toEqual({
      type: 'DRAFT_REFLECTION', requestId: links[2]!.requestId, actionIndex: 0, payload,
    })
    return route.fulfill({ json: { code: 200, data: { message: '已保存', resourceId: 3 } } })
  })
  await page.route('**/api/agent/stream**', route => {
    const req = route.request().postDataJSON()
    links.push(req)
    const step = req.readingLink.step
    const citations = [
      { label: 'C1', type: 'PASSAGE', refId: 5, bookId: 7, bookTitle: '窗边的时间', excerpt: '车站的值班员林舟' },
      { label: 'C2', type: 'PASSAGE', refId: 6, bookId: 8, bookTitle: '夜间图书馆', chapterTitle: '夜班', excerpt: '图书馆的守夜人' },
    ]
    const done = {
      requestId: req.requestId, sessionId: 81, citations, scopeLevel: 'LIBRARY', spoilerGuard: false,
      content: step === 'DISCOVER' ? '《夜间图书馆》的守夜人 [C2]，同样默默地值守。' :
        step === 'COMPARE' ? '值班员 [C1] 与守夜人 [C2] 的不同之处在于时间。' : payload.content,
      actions: step === 'DRAFT' ? [{ type: 'DRAFT_REFLECTION', summary: '保存到《窗边的时间》', payload }] : [],
    }
    return route.fulfill({ contentType: 'text/event-stream', body: 'event:done\ndata:' + JSON.stringify(done) + '\n\n' })
  })
  await brief.getByRole('button', { name: '跨书联想' }).click()
  const linked = page.getByTestId('linked-reading')
  await expect(linked).toContainText('可能包含未读内容')
  await linked.getByRole('button', { name: '取消' }).click()
  expect(links).toHaveLength(0)
  const drawer = page.getByRole('dialog')
  await drawer.getByRole('textbox').fill('我以前读过类似的人物吗？')
  await drawer.getByRole('button', { name: '发送', exact: true }).click()
  await expect(linked).toContainText('允许并查找')
  expect(links).toHaveLength(0)
  await linked.getByRole('button', { name: '允许并查找' }).click()
  await expect(linked.getByRole('radio')).toBeChecked()
  expect(links[0]).toMatchObject({ scope: { level: 'LIBRARY', spoilerGuard: false },
    readingLink: { step: 'DISCOVER', sourceBookId: 7, originRequestId: requests[0]!.requestId, allowShelf: true, useHighlights: false } })
  expect(links[0]?.sessionId).toBeUndefined()
  await linked.getByRole('checkbox').check()
  await page.screenshot({ path: info.outputPath('linked.png'), scale: 'css' })
  await linked.getByRole('button', { name: '比较', exact: true }).click()
  await expect(linked).toContainText('不同之处')
  expect(links[1]).toMatchObject({ replyTo: links[0]!.requestId, sessionId: 81,
    readingLink: { step: 'COMPARE', targetBookId: 8, useHighlights: true } })
  await linked.getByRole('button', { name: '整理成札记' }).click()
  await expect(linked).toContainText('都在等待')
  expect(links[2]).toMatchObject({ replyTo: links[1]!.requestId, sessionId: 81,
    readingLink: { step: 'DRAFT', targetBookId: 8, useHighlights: true } })
  expect(saves).toBe(0)
  await linked.getByRole('button', { name: '确认保存札记' }).click()
  await expect(linked).toContainText('札记已保存到本书')
  expect(saves).toBe(1)
  await linked.getByRole('button', { name: '返回本书' }).click()
  await expect.poll(() => closed).toBe(1)
  await expect(drawer).toContainText('值班员林舟')
  await expect(drawer).not.toContainText('守夜人')
})

test('refuses to overwrite a position when progress could not be loaded', async ({ page }) => {
  await openChapter(page, 'READY', false)
  let writes = 0
  await page.route('**/api/books/7/progress', route => {
    if (route.request().method() === 'PUT') writes++
    return route.fulfill({ status: 503, json: { code: 503, message: 'unavailable' } })
  })
  await page.reload()
  await expect(page.getByRole('alert')).toContainText('无法读取上次的阅读位置')
  await page.getByRole('button', { name: '从头打开' }).click()
  await expect(page.frameLocator('iframe').first().locator('h1')).toHaveText('序')
  await page.getByRole('button', { name: '返回书架' }).click()
  await expect(page).toHaveURL(/\/books$/)
  expect(writes).toBe(0)
})

test('loads highlights beyond the first hundred and retries a failed second page', async ({ page }) => {
  await openChapter(page, 'READY', false, PAGED_EPUB)
  let fail = true
  await page.route('**/api/books/7/notes?*', route => {
    const part = Number(new URL(route.request().url()).searchParams.get('page'))
    if (fail && part === 2) {
      fail = false
      return route.fulfill({ status: 503 })
    }
    const records = Array.from({ length: part === 1 ? 100 : 1 }, (_, i) => {
      const id = (part - 1) * 100 + i + 1
      return {
        id, bookId: 7, color: 'YELLOW', quoteText: '原文第' + id + '处',
        cfiRange: 'epubcfi(/6/2!/4/' + (id + 1) * 2 + '/1,:0,:1)',
        createdAt: '2026-12-01T12:00:00Z', updatedAt: '2026-12-01T12:00:00Z',
      }
    })
    return route.fulfill({ json: { code: 200, data: { records, total: 101, pages: 2, page: part, size: 100 } } })
  })
  await page.reload()
  await page.getByRole('button', { name: '重新加载划线' }).click()
  await expect(page.getByText('划线加载失败')).toHaveCount(0)
  await page.getByRole('button', { name: '目录', exact: true }).click()
  await page.getByRole('tab', { name: '划线笔记 (101)' }).click()
  await expect(page.getByText('原文第101处')).toBeAttached()
})

test('home recap uses the restored page exactly once, including across reload', async ({ page }) => {
  const { requests, install } = mockBrief(page)
  await install()
  await mockChapter(page, 'READY', TEST_EPUB, 4)
  await page.route('**/api/home**', route => route.fulfill({ json: { code: 200, data: {
    continueReading: [{ bookId: 7, title: '窗边的时间', status: 'READING', progressPercent: 47, spineIndex: 2,
      parseStatus: 'READY', lastReadAt: new Date(Date.now() - 4 * 86_400_000).toISOString() }],
    counts: { books: 1 }, rhythm: { todaySeconds: 0, weekSeconds: 0 }, recentNotes: [], topConcepts: [],
  } } }))
  await page.route('**/api/plans/active', route => route.fulfill({ json: { code: 200, data: null } }))
  await page.goto('/')
  await page.getByRole('button', { name: '回顾前文' }).click()
  await expect(page.getByTestId('reading-brief')).toContainText('清晨')
  expect(requests).toEqual([expect.objectContaining({ intentHint: 'RESUME_READING' })])
  expect(await page.evaluate(() => localStorage.getItem('readin.progress.7.7'))).toBeNull()
  await page.reload()
  await expect(page.getByRole('button', { name: '回顾前文' })).toBeVisible()
  expect(requests).toHaveLength(1)
})

test('dismissed resume suggestions never generate an answer', async ({ page }) => {
  const { requests, install } = mockBrief(page)
  await install()
  await openChapter(page, 'READY', false, TEST_EPUB, 3)
  await page.getByRole('button', { name: '跳过回顾' }).click({ timeout: 8000 })
  await expect(page.getByRole('complementary', { name: '续读提示' })).toBeHidden()
  expect(requests).toHaveLength(0)
})

function parseProgress(text: string): { page: number, total: number, percent: string } {
  const match = text.match(/^第 (\d+) \/ (\d+) 页 · ([\d.]+)%$/)
  if (!match) throw new Error(`unexpected progress: ${text}`)
  return { page: Number(match[1]), total: Number(match[2]), percent: match[3] }
}

test('advances the book page on every page turn and re-estimates it with the font', async ({ page }, info) => {
  await openChapter(page, 'READY', false, PAGED_EPUB)
  const progress = page.getByLabel('阅读进度')
  await expect(progress).toHaveText(/^第 \d+ \/ \d+ 页 · [\d.]+%$/)
  const before = parseProgress(await progress.innerText())
  expect(before.page).toBeGreaterThan(1)
  expect(before.total).toBeGreaterThan(before.page)
  const writes: string[] = []
  page.on('request', request => {
    if (request.method() === 'PUT' && request.url().endsWith('/progress')) writes.push(request.postData()!)
  })

  await page.getByRole('button', { name: '下一页' }).click()
  await expect.poll(async () => parseProgress(await progress.innerText()).page).toBe(before.page + 1)
  await expect.poll(() => writes.length, { timeout: 8000 }).toBe(1)
  const afterTurn = parseProgress(await progress.innerText())

  await page.getByRole('button', { name: '字号与主题' }).click()
  for (let step = 0; step < 4; step++) await page.getByRole('button', { name: '放大字号' }).click()
  await page.keyboard.press('Escape')
  await expect.poll(async () => parseProgress(await progress.innerText()).total).not.toBe(before.total)
  await expect(progress).toHaveText(new RegExp(`· ${afterTurn.percent}%$`))
  const after = parseProgress(await progress.innerText())
  expect(after.page).toBeGreaterThan(0)
  expect(after.total).toBeGreaterThan(after.page)
  await page.screenshot({ path: info.outputPath('pages.png'), scale: 'css' })

  await page.getByRole('button', { name: '目录', exact: true }).click()
  const pages = page.locator('#reader-toc-panel .tabular-nums')
  await expect(pages).toHaveCount(3)
  const tocPages = (await pages.allInnerTexts()).map(Number)
  expect(tocPages.every(value => value > 0)).toBe(true)
  expect(tocPages.at(-1)).toBeLessThanOrEqual(after.total)
  await page.screenshot({ path: info.outputPath('toc.png'), scale: 'css', animations: 'disabled' })

  await page.reload()
  await expect(progress).toHaveText(/^第 \d+ \/ \d+ 页 · [\d.]+%$/)
  await expect(progress).toHaveText(new RegExp(`· ${before.percent}%$`))
})

test('keeps same-chapter future matches out of search and saves local bookmarks and layout', async ({ page }, info) => {
  const epub = buildStoredZip(entries.map(item => item.name === 'OEBPS/a.xhtml'
    ? { ...item, content: item.content.replace('</body>', '<p>书页缓慢地翻动。</p>'.repeat(60) + '<p>尚未读到的末段</p></body>') }
    : item))
  await mockChapter(page, 'READY', epub)
  await page.goto('/read/7')
  const button = (name: string) => page.getByRole('button', { name, exact: true })
  await button('添加书签').click()
  await button('书内搜索').click()
  await page.getByRole('textbox', { name: '搜索正文' }).fill('尚未读到')
  await expect(page.getByText('当前范围内没有找到匹配内容')).toBeVisible()
  await button('整本书').click()
  await expect(page.getByRole('listitem')).toHaveCount(1)
  await page.keyboard.press('Escape')
  await button('字号与主题').click()
  await page.getByRole('slider', { name: '行距' }).press('ArrowRight')
  await page.getByRole('slider', { name: '正文宽度' }).press('Home')
  await expect(page.getByLabel('EPUB 阅读区域')).toHaveCSS('width', '600px')
  await page.screenshot({ path: info.outputPath('layout.png') })
  await page.keyboard.press('Escape')
  await button('专注阅读').click()
  await expect(button('目录')).toHaveCount(0)
  await page.keyboard.press('Escape')
  await expect(button('目录')).toBeVisible()
  await page.reload()
  await expect(page.getByLabel('EPUB 阅读区域')).toHaveCSS('width', '600px')
  await expect(button('移除书签')).toBeVisible()
  await button('目录').click()
  await page.getByRole('tab', { name: '书签 (1)' }).click()
  await page.getByRole('button', { name: /移除书签 序/ }).click()
  await expect(page.getByRole('tab', { name: '书签 (0)' })).toBeVisible()
})

test('turns pages from both expanded side margins', async ({ page }) => {
  await openChapter(page, 'READY', false, PAGED_EPUB)
  const progress = page.getByLabel('阅读进度')
  await expect(progress).toHaveText(/^第 /)
  const before = parseProgress(await progress.innerText()).page
  const viewer = (await page.getByLabel('EPUB 阅读区域').boundingBox())!
  const y = viewer.y + viewer.height / 2
  await page.mouse.click(viewer.x + viewer.width * 0.98, y)
  await expect.poll(async () => parseProgress(await progress.innerText()).page).toBe(before + 1)
  await page.mouse.click(viewer.x + viewer.width * 0.02, y)
  await expect.poll(async () => parseProgress(await progress.innerText()).page).toBe(before)
})

test('resizing mid-chapter does not save a new reading position', async ({ page }) => {
  await page.route('**/api/books?*', route => route.fulfill({
    json: { code: 200, data: { records: [], total: 0, page: 1, size: 10 } },
  }))
  await openChapter(page, 'READY', false, PAGED_EPUB)
  const progress = page.getByLabel('阅读进度')
  await expect(progress).toHaveText(/^第 /)
  const writes: string[] = []
  page.on('request', request => {
    if (request.method() === 'PUT' && request.url().endsWith('/progress')) writes.push(request.postData()!)
  })
  await page.getByRole('button', { name: '下一页' }).click()
  await expect(progress).toHaveAttribute('title', /^本章 2 /)
  await expect.poll(() => writes.length, { timeout: 8000 }).toBe(1)
  const percent = (await progress.innerText()).split(' · ')[1]
  const chapter = await progress.getAttribute('title')
  await page.getByRole('button', { name: '字号与主题' }).click()
  for (let step = 0; step < 4; step++) await page.getByRole('button', { name: '放大字号' }).click()
  await page.keyboard.press('Escape')
  await expect(progress).not.toHaveAttribute('title', chapter!)
  await expect(progress).toContainText(percent)
  await page.getByRole('button', { name: '返回书架' }).click()
  await expect(page).toHaveURL(/\/books$/)
  expect(writes).toHaveLength(1)
})

test('confirms deletion inside the companion without closing the drawer', async ({ page }) => {
  await openChapter(page, 'READY', false)
  const session = {
    id: 33, preview: '作者如何看待时间？', questionCount: 1,
    createdAt: '2026-12-07T08:00:00Z', updatedAt: '2026-12-07T08:01:00Z',
  }
  let deletes = 0
  await page.route('**/api/books/7/chat/sessions', route => route.fulfill({
    json: { code: 200, data: deletes ? [] : [session] },
  }))
  await page.route('**/api/books/7/chat/sessions/33', route => {
    if (route.request().method() === 'DELETE') deletes++
    return route.fulfill({ json: { code: 200, data: deletes ? null : { ...session, bookId: 7, messages: [] } } })
  })

  await page.getByRole('button', { name: '伴读助手' }).click()
  const trigger = page.getByRole('button', { name: '删除当前对话' })
  const confirmation = page.getByRole('dialog', { name: '删除这条对话？' })
  await trigger.click()
  await expect(confirmation.getByRole('button', { name: '取消' })).toBeFocused()
  await page.keyboard.press('Escape')
  await expect(confirmation).toBeHidden()
  await trigger.click()
  await confirmation.getByRole('button', { name: '取消' }).click()
  await expect(confirmation).toBeHidden()
  expect(deletes).toBe(0)

  await trigger.click()
  await confirmation.getByRole('button', { name: '删除', exact: true }).click()
  await expect(confirmation).toBeHidden()
  await expect(page.getByRole('dialog')).toContainText('和这本书聊点什么')
  await expect(trigger).toBeHidden()
  expect(deletes).toBe(1)
})

test('previews live and historical citations without losing the conversation, scroll or draft', async ({ page }, info) => {
  await openChapter(page, 'READY', false)
  const requestBodies: unknown[] = []
  await page.route('**/api/books/7/chat/sessions', route => route.fulfill({
    json: {
      code: 200,
      data: [{
        id: 33,
        preview: '作者如何看待时间？',
        questionCount: 1,
        createdAt: '2026-12-07T08:00:00Z',
        updatedAt: '2026-12-07T08:01:00Z',
      }],
    },
  }))
  await page.route('**/api/books/7/chat/sessions/33', route => route.fulfill({
    json: {
      code: 200,
      data: {
        id: 33,
        bookId: 7,
        createdAt: '2026-12-07T08:00:00Z',
        updatedAt: '2026-12-07T08:01:00Z',
        messages: [{
          id: 1,
          requestId: 'earlier',
          role: 'USER',
          content: '作者如何看待时间？',
          status: 'COMPLETED',
          reviewSpineIndex: null,
          maxChunkIndex: null,
          createdAt: '2026-12-07T08:00:00Z',
          citations: [],
        }, {
          id: 2,
          requestId: 'earlier',
          role: 'ASSISTANT',
          content: '时间来自记忆与雨声。'.repeat(48) + '[C1]',
          status: 'COMPLETED',
          reviewSpineIndex: null,
          maxChunkIndex: null,
          createdAt: '2026-12-07T08:01:00Z',
          citations: [{
            label: 'C1',
            chunkId: 93,
            bookId: 7,
            chapterTitle: '序',
            spineIndex: 1,
            chunkIndex: 4,
            excerpt: '清晨，车站的钟响了。',
          }],
        }],
      },
    },
  }))
  await page.route('**/api/agent/stream**', route => {
    const body = route.request().postDataJSON()
    requestBodies.push(body)
    const result = {
      sessionId: 33,
      requestId: body.requestId,
      scopeLevel: body.scope?.level ?? 'READ_SO_FAR',
      spoilerGuard: body.scope?.spoilerGuard ?? true,
      content: '雨声把时间变成了可感知的节奏。[C1]',
      citations: [{
        label: 'C1',
        type: 'PASSAGE',
        refId: 94,
        bookId: 7,
        bookTitle: '窗边的时间',
        chapterTitle: '第二章 雨声',
        spineIndex: 2,
        cfi: null,
        excerpt: '雨声成了新的刻度。',
      }],
      actions: [],
    }
    return route.fulfill({
      contentType: 'text/event-stream',
      body: `event:meta\ndata:{"sessionId":33,"requestId":"${body.requestId}","scopeLevel":"READ_SO_FAR","spoilerGuard":true}\n\n`
        + 'event:token\ndata:{"text":"雨声把"}\n\n'
        + `event:done\ndata:${JSON.stringify(result)}\n\n`,
    })
  })

  await page.getByRole('button', { name: '伴读助手' }).click({ timeout: 12000 })
  const dialog = page.getByRole('dialog')
  await expect(dialog).toContainText('时间来自记忆与雨声')
  await expect(dialog.getByTestId('spoiler-guard-badge')).toBeVisible()
  await dialog.getByPlaceholder('向这本书提问').fill('这两处写法有什么联系？')
  await dialog.getByRole('button', { name: '发送' }).click()
  await expect(dialog).toContainText('雨声把时间变成了可感知的节奏')
  expect(requestBodies).toEqual([expect.objectContaining({
    sessionId: 33,
    requestId: expect.any(String),
    question: '这两处写法有什么联系？',
    scope: expect.objectContaining({
      level: 'READ_SO_FAR',
      bookId: 7,
      spoilerGuard: true,
    }),
  })])
  expect(await dialog.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true)
  await page.screenshot({ path: info.outputPath('book-chat.png'), scale: 'css' })
  await dialog.getByPlaceholder('向这本书提问').fill('我还想问')
  const live = dialog.getByRole('button', { name: /雨声成了新的刻度/ })
  await live.scrollIntoViewIfNeeded()
  const pane = dialog.locator('[data-chat-scroll]')
  const before = await pane.evaluate(el => el.scrollTop)
  expect(before).toBeGreaterThan(0)
  await live.click()
  await expect(dialog.getByRole('button', { name: /返回阅读位置/ })).toContainText('已定位至章节开头')
  await page.keyboard.press('Escape')
  await expect(live).toBeFocused()
  await expect.poll(() => pane.evaluate(el => el.scrollTop)).toBe(before)
  await expect(dialog.getByPlaceholder('向这本书提问')).toHaveValue('我还想问')
  const previewWrites: number[] = []
  page.on('request', req => {
    if (req.method() === 'PUT' && req.url().endsWith('/progress')) previewWrites.push(req.postDataJSON().spineIndex)
  })
  await dialog.getByRole('button', { name: '查看依据 C1' }).first().click()
  const back = dialog.getByRole('button', { name: /返回阅读位置/ })
  await expect(back).toContainText('序')
  await expect(page.frameLocator('iframe').first().locator('h1')).toHaveText('序')
  await back.click()
  await expect(page.frameLocator('iframe').first().locator('h1')).toHaveText('第二章 雨声')
  expect(previewWrites).not.toContain(1)
  expect(await page.evaluate(() => localStorage.getItem('readin.progress.7.7') ?? '')).not.toContain('"spineIndex":1')
  await expect(dialog.getByPlaceholder('向这本书提问')).toHaveValue('我还想问')
  expect(requestBodies).toHaveLength(1)
})

test('reviews the displayed chapter and links only verified excerpts', async ({ page }, info) => {
  await openChapter(page)
  const requestBodies: unknown[] = []
  await page.route('**/api/books/7/chat/stream', route => {
    const body = route.request().postDataJSON()
    requestBodies.push(body)
    const result = {
      requestId: body.requestId, sessionId: 33,
      answer: '把钟收进抽屉后，雨声成了新的刻度。[C1] 你觉得这段时间过得更快，还是更慢？',
      citations: [{ label: 'C1', chunkId: 93, chapterTitle: '第二章 雨声', spineIndex: 2, chunkIndex: 4,
        excerpt: '我把钟收进抽屉，改用窗外的雨声计时。' }],
    }
    return route.fulfill({
      contentType: 'text/event-stream',
      body: 'event:token\ndata:{"text":"把钟"}\n\nevent:done\ndata:' + JSON.stringify(result) + '\n\n',
    })
  })
  const dialog = page.getByRole('dialog')
  await dialog.getByLabel('我的想法').fill('为什么把钟收起来？')
  await dialog.getByRole('button', { name: '回顾整章' }).click()
  await expect(dialog.getByRole('blockquote')).toContainText('雨声计时')
  expect(requestBodies).toEqual([{ question: '为什么把钟收起来？', reviewSpineIndex: 2, requestId: expect.any(String) }])
  expect(await dialog.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true)
  await page.screenshot({ path: info.outputPath('chapter.png'), scale: 'css' })
  await dialog.getByText('回到本章开头').click()
  await expect(dialog).toHaveCount(0)
})

test('does not offer generation for an unready index', async ({ page }) => {
  await openChapter(page, 'INDEXING')
  await expect(page.getByRole('dialog')).toContainText('书籍解析中')
  await expect(page.getByText('回顾整章')).toHaveCount(0)
  await page.keyboard.press('Escape')
  await expect(page.getByRole('dialog')).toHaveCount(0)
})

test('preserves a stopped book answer and requires the original scope for a retry', async ({ page }, info) => {
  await page.addInitScript(() => {
    const original = window.fetch
    window.fetch = async (input, init) => {
      if (!(input instanceof Request) || new URL(input.url).pathname !== '/api/agent/stream') return original(input, init)
      const data = new ReadableStream({
        start(controller) {
          controller.enqueue(new TextEncoder().encode('event:token\ndata:{"text":"钟声是记忆的线索。"}\n\n'))
          input.signal.addEventListener('abort', () => controller.error(input.signal.reason), { once: true })
        },
      })
      return new Response(data, { headers: { 'Content-Type': 'text/event-stream' } })
    }
  })
  await mockChapter(page, 'READY', TEST_EPUB)
  await page.route('**/api/books/7/chat/sessions', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.goto('/read/7')
  await page.getByRole('button', { name: '伴读助手' }).click()
  const dialog = page.getByRole('dialog')
  const text = dialog.getByPlaceholder('向这本书提问')
  await text.fill('钟声有什么作用？')
  await dialog.getByRole('button', { name: '发送', exact: true }).click()
  await expect(dialog.getByTestId('book-partial')).toHaveText('钟声是记忆的线索。')
  await dialog.getByRole('button', { name: '停止生成' }).click()
  await expect(dialog.getByRole('alert')).toContainText('已停止生成')
  await expect(dialog.getByTestId('book-partial')).toHaveText('钟声是记忆的线索。')
  await dialog.getByRole('radio', { name: '整本书' }).click()
  await expect(dialog.getByRole('button', { name: '重试', exact: true })).toHaveCount(0)
  await expect(dialog.getByRole('alert')).toContainText('请恢复原范围')
  await page.screenshot({ path: info.outputPath('interrupted.png') })
  await dialog.getByRole('button', { name: '修改问题' }).click()
  await expect(text).toHaveValue('钟声有什么作用？')
  await expect(text).toBeFocused()
})

test('stops a live stream on request or drawer close', async ({ page }) => {
  // A buffered route.fulfill cannot keep a response open after the first token.
  await page.addInitScript(() => {
    const original = window.fetch
    window.fetch = async (input, init) => {
      if (!(input instanceof Request) || !input.url.endsWith('/chat/stream')) return original(input, init)
      const data = new ReadableStream({
        start(controller) {
          controller.enqueue(new TextEncoder().encode('event:token\ndata:{"text":"尚未完成"}\n\n'))
          input.signal.addEventListener('abort', () => {
            const root = document.documentElement
            root.dataset.aborts = String(Number(root.dataset.aborts ?? 0) + 1)
            controller.error(input.signal.reason)
          }, { once: true })
        },
      })
      return new Response(data, { headers: { 'Content-Type': 'text/event-stream' } })
    }
  })
  await openChapter(page)
  const dialog = page.getByRole('dialog')
  await dialog.getByText('回顾整章').click()
  await expect(dialog.getByText('尚未完成')).toBeVisible()
  await dialog.getByText('停止生成').click()
  await expect(page.locator('html')).toHaveAttribute('data-aborts', '1')
  await expect(dialog.getByText('尚未完成')).toBeVisible()
  await expect(dialog.getByRole('alert')).toHaveText('已停止生成')
  await dialog.getByText('重试').click()
  await expect(dialog.getByText('停止生成')).toBeVisible()
  await expect(dialog.getByText('尚未完成')).toBeVisible()
  await dialog.getByRole('button', { name: '关闭伴读助手' }).click()
  await expect(page.locator('html')).toHaveAttribute('data-aborts', '2')
})

test('reuses a timed-out request and never links a different spine', async ({ page }) => {
  await openChapter(page)
  const ids: string[] = []
  await page.route('**/api/books/7/chat/stream', route => {
    const { requestId } = route.request().postDataJSON()
    ids.push(requestId)
    const done = {
      requestId,
      sessionId: 5,
      answer: '已完成',
      citations: [{
        label: 'C2',
        chapterTitle: '另一章',
        spineIndex: 3,
        excerpt: '未读内容',
        chunkId: 99,
        chunkIndex: 10,
      }],
    }
    return route.fulfill({
      contentType: 'text/event-stream',
      body: ids.length === 1
        ? 'event:error\ndata:{"code":504,"message":"timeout"}\n\n'
        : 'event:done\ndata:' + JSON.stringify(done) + '\n\n',
    })
  })
  const dialog = page.getByRole('dialog')
  await dialog.getByText('回顾整章').click()
  await expect(dialog.getByRole('alert')).toContainText('生成超时')
  await dialog.getByRole('button', { name: '重试' }).click()
  await expect(dialog.getByText('已完成')).toBeVisible()
  expect(ids).toEqual([expect.any(String), ids[0]])
  await expect(dialog.getByText('未读内容')).toHaveCount(0)
  await expect(dialog.getByText('回到本章开头')).toHaveCount(0)
  await dialog.getByLabel('我的想法').fill('换一个问题')
  await dialog.getByText('回顾整章').click()
  await expect.poll(() => ids.length).toBe(3)
  expect(ids[2]).not.toBe(ids[0])
})
