import { expect, test, type Locator } from '@playwright/test'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { statSync } from 'node:fs'
import JSZip from 'jszip'

// READIN_DEMO=check runs just the browser assertions. For a four-minute WebM,
// use READIN_DEMO=record and DEMO_FFMPEG=<Playwright ffmpeg executable>.
// Run this spec alone with a fresh --output directory and a private E2E_PORT.
const mode = process.env.READIN_DEMO
const title = '雾港的末班船'
const chapters = ['第一章  灯灭时', '第二章  潮水退去']
const lines = [
  [
    '入夜，雾把渡口围得只剩一盏灯。阿澄把最后两张船票压在茶杯下，等着对岸的汽笛。',
    '一阵风过，码头的引航灯灭了。守灯人林舟提着油壶跑上石阶，灯芯却怎么也点不着。',
    '“怕是油用光了。”林舟朝窗外喊。修船的陆川没接话，只把袖口卷高，沿着木梯爬了上去。',
    '阿澄收起船票，在值班簿上记下时间。墨还没干，远处就传来一声短促的汽笛。',
    '他们站在雾里等了很久。没有人看见船靠岸。',
  ],
  [
    '天亮时，潮水退到石阶下面。阿澄趴在售票窗前，看陆川把那盏灯拆了下来。',
    '油箱里还有半箱油。陆川从灯座里抽出一根断线，接好后，灯又亮了。',
    '林舟这才松开一直攥着的油壶。他往值班簿上瞥了一眼，挨着昨夜的记录写了两个字：误判。',
    '灯亮后，搁浅的邮船又堵住了航道。阿澄挂出停航牌，逐一退还了船票钱。',
    '阳光落在两张湿漉漉的船票上。阿澄把它们夹进值班簿，合上了封皮。',
  ],
]

async function book() {
  const zip = new JSZip()
  zip.file('mimetype', 'application/epub+zip')
  zip.file('META-INF/container.xml', `<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
    <rootfiles><rootfile full-path="OEBPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>`)
  zip.file('OEBPS/book.opf', `<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
    <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">fog</dc:identifier>
    <dc:title>${title}</dc:title><dc:language>zh</dc:language></metadata>
    <manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="a" href="1.xhtml" media-type="application/xhtml+xml"/>
    <item id="b" href="2.xhtml" media-type="application/xhtml+xml"/></manifest>
    <spine><itemref idref="a"/><itemref idref="b"/></spine></package>`)
  const html = (body: string) => `<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
    <head><title>${title}</title></head><body>${body}</body></html>`
  zip.file('OEBPS/nav.xhtml', html('<nav epub:type="toc"><ol>' + chapters.map((name, i) =>
    `<li><a href="${i+1}.xhtml">${name}</a></li>`).join('') + '</ol></nav>'))
  chapters.forEach((name, i) => zip.file(`OEBPS/${i+1}.xhtml`,
    html(`<h1>${name}</h1>` + lines[i]!.map(p => `<p>${p}</p>`).join(''))))
  return zip.generateAsync({ type: 'nodebuffer', compression: 'STORE' })
}

type Frame = { time: number, data: Buffer }

// Resample the live Playwright screencast, including reading pauses, to 04:00.
async function encode(frames: Frame[], duration: number, path: string) {
  const fps = 10
  expect(frames.length).toBeGreaterThan(60)
  expect(frames[0]!.data.readUInt16BE(0)).toBe(0xffd8)
  const proc = spawn(process.env.DEMO_FFMPEG!, [
    '-n', '-loglevel', 'error', '-f', 'image2pipe', '-framerate', String(fps), '-c:v', 'mjpeg', '-i', 'pipe:0',
    '-an', '-c:v', 'libvpx-vp9', '-pix_fmt', 'yuv420p', '-b:v', '2600k', '-crf', '14',
    '-deadline', 'realtime', '-cpu-used', '7', '-threads', '4', '-row-mt', '1', path,
  ], { windowsHide: true, stdio: ['pipe', 'ignore', 'inherit'] })
  const exit = once(proc, 'close')
  let cursor = 0
  for (let i = 0; i < 240 * fps; i++) {
    const t = duration * i / (240 * fps)
    while (frames[cursor + 1] && frames[cursor + 1]!.time <= t) cursor++
    if (!proc.stdin.write(frames[cursor]!.data)) await once(proc.stdin, 'drain')
  }
  proc.stdin.end()
  expect((await exit)[0]).toBe(0)
  expect(statSync(path).size).toBeGreaterThan(100000)
}

test('reading demo: progress, sources, retry and confirmation replay', async ({ page, baseURL }, info) => {
  test.skip(mode !== 'record' && mode !== 'check', 'Explicit local demo only')
  test.setTimeout(300000)
  expect(new URL(baseURL!).hostname).toBe('127.0.0.1')
  const recording = mode === 'record'
  if (recording) expect(statSync(process.env.DEMO_FFMPEG!).isFile()).toBe(true)
  const size = { width: 1440, height: 900 }
  await page.setViewportSize(size)
  const epub = await book()
  const q = '灯修好后，渡口又出了什么事？'
  const draft = '灯灭时，林舟先猜是缺油。天亮后，半箱油和一根断线推翻了猜测。值班簿上的“误判”，比灯亮更让我难忘。'
  const action = { type: 'DRAFT_REFLECTION', summary: draft, payload: { bookId: 7, content: draft } }
  const receipt = { type: action.type, resourceId: 19, message: '读后札记已保存' }
  const sessions = { id: 42, preview: '渡口的引航灯', createdAt: new Date().toISOString(), updatedAt: new Date().toISOString() }
  const history: object[] = []
  const saves = new Map<string, typeof receipt>()
  const confirmations: unknown[] = []
  const moves: number[] = []
  const requests: { requestId: string, question: string, sessionId?: number, scope: { spineIndex: number } }[] = []
  const cite = (chapter: number, p: number, label = 'C1') => ({
    label, type: 'PASSAGE', bookId: 7, bookTitle: title, refId: chapter * 10 + p,
    chapterTitle: chapters[chapter-1], spineIndex: chapter, excerpt: lines[chapter-1]![p], cfi: null,
  })
  const event = (name: string, data: unknown) => 'event:' + name + '\r\ndata:' + JSON.stringify(data) + '\r\n\r\n'
  const answers = [
    { content: '林舟是渡口的守灯人。灯灭时，他提着油壶去查看。[C1]', citations: [cite(1, 1)] },
    { content: '他猜是油用光了。[C1] 但这只是林舟的推测，已读部分还不能证实原因。', citations: [cite(1, 2)] },
    { content: '读到这里，灯还没有修好的记录。现在无法确认修好之后又发生了什么。', citations: [] },
    { content: '灯亮后，搁浅的邮船又堵住航道。阿澄挂出停航牌，退了船票钱。[C1]', citations: [cite(2, 3)] },
    { content: '林舟说“怕是油用光了”。[C1] 但油箱还有半箱油，陆川接好断线后灯就亮了。[C2] 最初的猜测被推翻了。',
      citations: [cite(1, 2), cite(2, 1, 'C2')] },
    { content: '阿澄把两张湿船票夹进了值班簿。[C1]', citations: [cite(2, 4)] },
    { content: '草稿围绕值班簿上的“误判”展开。[C1]', citations: [cite(2, 2)], actions: [action] },
  ]
  await page.addInitScript(() => sessionStorage.setItem('readin.auth.token', 'demo-only'))
  await page.route('**/*', async route => {
    const req = route.request()
    const url = new URL(req.url())
    if (url.origin !== baseURL) return route.abort()
    const path = url.pathname
    if (!path.startsWith('/api/')) return route.continue()
    const ok = (data: unknown) => route.fulfill({ json: { code: 200, data } })
    if (path === '/api/books/7/file') return route.fulfill({ contentType: 'application/epub+zip', body: epub })
    if (path === '/api/books/7/progress' && req.method() === 'PUT') moves.push(req.postDataJSON().spineIndex)
    if (path === '/api/agent/proposals/confirm') {
      const body = req.postDataJSON()
      confirmations.push(body)
      const key = body.requestId + ':' + body.actionIndex
      if (!saves.has(key)) {
        saves.set(key, receipt)
        return route.fulfill({ status: 503, json: { code: 503, message: '未收到保存回执，请重试' } })
      }
      return ok(saves.get(key))
    }
    if (path === '/api/agent/stream') {
      const body = req.postDataJSON()
      requests.push(body)
      const { requestId, question } = body
      const meta = { requestId, sessionId: 42, scopeLevel: 'READ_SO_FAR', spoilerGuard: true }
      const answer = answers[history.length / 2]!
      const lost = requests.length === 6
      const done = { ...meta, ...answer }
      const stream = event('meta', meta) + (lost ? event('token', { text: '阿澄把两张湿船票' }) : event('done', done))
      if (!lost) {
        const common = { requestId, status: 'COMPLETED', createdAt: new Date().toISOString() }
        history.push({ ...common, role: 'USER', id: history.length + 1, content: question, citations: [] },
          { ...common, role: 'ASSISTANT', id: history.length + 2, content: answer.content,
            citations: answer.citations.map(c => ({ ...c, chunkId: c.refId, chunkIndex: 0 })) })
      }
      if (recording) await page.waitForTimeout(500)
      return route.fulfill({ contentType: 'text/event-stream', body: stream })
    }
    const responses: Record<string, unknown> = {
      '/api/auth/me': { userId: 7, username: 'reader' },
      '/api/books/7': { id: 7, title, fileName: 'fog.epub', fileSize: epub.length },
      '/api/books/7/parse-status': { status: 'READY' },
      '/api/books/7/notes': { records: [] },
      '/api/books/7/chat/sessions': history.length ? [{ ...sessions, questionCount: history.length / 2 }] : [],
      '/api/books/7/chat/sessions/42': { ...sessions, bookId: 7, messages: history },
      '/api/agent/mcp/status': [],
    }
    return ok(responses[path] ?? null)
  })
  await page.goto('/read/7')
  const heading = page.frameLocator('iframe').first().locator('h1')
  await expect(heading).toHaveText(chapters[0]!)
  const drawer = page.getByRole('dialog')
  const button = (name: string) => page.getByRole('button', { name, exact: true })
  const input = drawer.getByPlaceholder('向这本书提问')
  const pause = async (ms: number) => { if (recording) await page.waitForTimeout(ms) }
  const click = async (target: Locator) => {
    await target.hover()
    await pause(330)
    await target.click()
    await pause(400)
  }
  const caption = async (part: string, text: string) => {
    await page.evaluate(([part, text]) => {
      document.querySelector('#demo-part')!.textContent = part!
      document.querySelector('#demo-text')!.textContent = text!
    }, [part, text])
    await pause(850)
  }
  const ask = async (question: string, answer: string) => {
    await click(input)
    for (const ch of question) {
      await page.keyboard.insertText(ch)
      await pause(65)
    }
    await pause(550)
    await click(button('发送'))
    await expect(drawer).toContainText(answer)
    await pause(1600)
  }
  await page.evaluate(() => {
    const bar = document.createElement('aside')
    bar.style.cssText = 'position:fixed;bottom:76px;left:28px;z-index:2147483646;pointer-events:none;background:#112f30;color:white;padding:15px 24px;border-left:5px solid #e8bc6d;border-radius:5px;font:16px/1.6 Microsoft YaHei,sans-serif'
    bar.innerHTML = '<div style="color:#f4ce87">模拟接口　|　合成故事　|　未调用模型　　 <b id="demo-part"></b></div><div style="font-size:21px;margin-top:4px" id="demo-text"></div>'
    const dot = document.createElement('div')
    dot.style.cssText = 'position:fixed;pointer-events:none;z-index:2147483647;left:-60px;top:-60px;width:22px;height:22px;transform:translate(-50%,-50%);background:#ea923050;border:2px solid #d37618;border-radius:50%;transition:left .22s,top .22s'
    document.addEventListener('mousemove', e => {
      dot.style.left = e.clientX + 'px'
      dot.style.top = e.clientY + 'px'
    })
    document.addEventListener('mousedown', () => {
      dot.animate([{ scale: 1 }, { scale: 1.7, background: '#f4ab58' }, { scale: 1 }], 300)
    })
    document.body.append(bar, dot)
  })
  await caption('01 / 06　多轮追问', '《雾港的末班船》：引航灯突然熄灭了。')
  const frames: Frame[] = []
  const start = Date.now()
  if (recording) await page.screencast.start({ size, quality: 93, onFrame: ({ data }) => {
    frames.push({ data, time: Date.now() - start })
  } })
  await pause(2500)
  await click(button('伴读助手'))
  await expect(drawer.getByTestId('spoiler-guard-badge')).toBeVisible()
  await caption('01 / 06　多轮追问', '范围保持「已读进度」。先问人物，再追问他的说法。')
  await ask('林舟是谁？', '渡口的守灯人')
  await caption('02 / 06　部分回答', '用“他”接着问：人物怎么说，原文又证实了什么？')
  await ask('他猜灯为什么灭了？这个猜测证实了吗？', '只是林舟的推测')
  await caption('02 / 06　部分回答', '只答有依据的前半问。缺油是猜测，原因尚未证实。')
  await pause(2000)
  await caption('03 / 06　进度对照', '第一次提问：还在第一章，不能预告后来的事。')
  await ask(q, '现在无法确认')
  await click(button('关闭伴读助手'))
  await caption('03 / 06　进度对照', '向后翻一页，读到第二章。')
  await click(button('下一页'))
  await expect(heading).toHaveText(chapters[1]!)
  await pause(3100)
  await click(button('伴读助手'))
  await expect(drawer).toContainText('现在无法确认')
  await caption('03 / 06　进度对照', '原样再问一次，不切换到全书范围。')
  await ask(q, '搁浅的邮船又堵住航道')
  await caption('03 / 06　进度对照', '新的事件是邮船搁浅，不是灯灭造成的延误。')
  await pause(1600)
  await caption('04 / 06　引用回跳', '对照两章：林舟的推测和陆川的发现一致吗？')
  await ask('林舟最初的猜测对吗？请对照两章。', '最初的猜测被推翻了')
  await caption('04 / 06　引用回跳', '点击第一条引文，回到第一章核对“怕是”二字。')
  const before = moves.length
  await click(drawer.getByRole('button', { name: '查看依据 C1' }).last())
  await expect(heading).toHaveText(chapters[0]!)
  await pause(2600)
  await caption('04 / 06　引用回跳', '返回第二章，刚才的对话仍在。')
  await click(drawer.getByRole('button', { name: /返回阅读位置/ }))
  await expect(heading).toHaveText(chapters[1]!)
  await expect(drawer).toContainText('最初的猜测被推翻了')
  expect(moves.slice(before)).not.toContain(1)
  await caption('05 / 06　断流重试', '模拟末尾事件丢失。收到片段，不等于回答完整。')
  await ask('阿澄最后怎么处理那两张船票？', '阿澄把两张湿船票')
  await expect(drawer.getByTestId('book-partial')).toBeVisible()
  await caption('05 / 06　断流重试', '选择重试，用原请求编号取回完整回答。')
  await click(button('重试'))
  await expect(drawer.getByText(/夹进了值班簿/)).toHaveCount(1)
  await expect(drawer.getByTestId('book-partial')).toHaveCount(0)
  expect(requests[6]).toEqual(requests[5])
  await pause(1800)
  await caption('06 / 06　确认与回放', '请伴读起草札记。生成草稿并不代表已经保存。')
  await ask('把林舟这次误判整理成一条读书札记。', '草稿围绕')
  const confirm = drawer.getByTestId('book-agent-proposal-confirm')
  await expect(confirm).toBeVisible()
  expect(confirmations).toHaveLength(0)
  await caption('06 / 06　确认与回放', '读完草稿，再点「确认保存」。')
  await click(confirm)
  await expect(drawer.getByRole('alert')).toBeVisible()
  await caption('06 / 06　确认与回放', '模拟首次回执丢失：记录已写入，界面尚未收到确认。')
  await pause(1850)
  await caption('06 / 06　确认与回放', '再次确认同一提案，模拟接口回放已有回执。')
  await click(confirm)
  await expect(drawer.getByTestId('book-agent-proposal-confirmed')).toHaveText(receipt.message)
  await expect(confirm).toHaveCount(0)
  const expected = { requestId: requests[7]!.requestId, actionIndex: 0, type: action.type, payload: action.payload }
  expect(confirmations).toEqual([expected, expected])
  expect(saves.size).toBe(1)
  expect(requests).toHaveLength(8)
  expect(requests[2]!.question).toBe(requests[3]!.question)
  expect(requests[2]!.requestId).not.toBe(requests[3]!.requestId)
  requests.forEach((req, i) => {
    if (i) expect(req.sessionId).toBe(42)
    expect(req.scope).toMatchObject({ level: 'READ_SO_FAR', spoilerGuard: true, spineIndex: i < 3 ? 1 : 2 })
  })
  await pause(1700)
  await caption('06 / 06　确认与回放', '两次确认，一条模拟记录。这里只验证前端交互。')
  await pause(3000)
  if (recording) {
    const duration = Date.now() - start
    await page.screencast.stop()
    console.log('Frames:', frames.length, 'Capture ms:', duration)
    await encode(frames, duration, info.outputPath('reading-agent.webm'))
  }
})

