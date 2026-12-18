import assert from 'node:assert/strict'
import { createRequire } from 'node:module'
import { readFileSync } from 'node:fs'
import { randomBytes } from 'node:crypto'
import { join, resolve } from 'node:path'
import { recorder } from './demo-video.mjs'
import { questions } from './demo-models.mjs'
import { execFileSync } from 'node:child_process'
const {chromium, expect} = createRequire(import.meta.url)('../../frontend/node_modules/@playwright/test')
const stack = process.argv[2]
assert.match(stack,/^stack-[a-zA-Z0-9]+$/)
const dir = join(import.meta.dirname,'.generated',stack)
const {url,pg,modelLabel} = JSON.parse(process.env.DEMO_SESSION)
const live = process.argv[3]==='--live-once'
assert.equal(url,'http://127.0.0.1:15279/')
assert.match(pg,/^[a-f0-9]{64}$/)
const creds = {username:'demo_'+randomBytes(5).toString('hex'),password:randomBytes(12).toString('hex')}
let token
async function api(path,body) {
  const form = body instanceof FormData
  const res = await fetch(url+'api/'+path,{method:body?'POST':'GET',redirect:'error',
    headers:{...(token?{Authorization:'Bearer '+token}:{}),...(!form?{'content-type':'application/json'}:{})},
    body:form?body:JSON.stringify(body)})
  const result = await res.json()
  assert.equal(result.code,200,path+': '+result.message)
  return result.data
}
await api('auth/register',creds)
token = (await api('auth/login',creds)).token
const form = new FormData()
form.append('file',new Blob([readFileSync(resolve(import.meta.dirname,'../../frontend/public/night-library.epub'))],
  {type:'application/epub+zip'}),'夜的图书馆.epub')
const {id,title} = await api('books/upload',form)
console.log(title,id)
const book = 'books/'+id
await expect.poll(async()=> (await api(book+'/parse-status')).status,{timeout:60000}).toBe('READY')
assert.equal((await api(book)).title,'夜的图书馆')
const size = {width:1600,height:960}
process.env.TEMP = process.env.TMP = dir
const browser = await chromium.launch({args:['--disable-background-networking','--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1']})
const page = await browser.newPage({viewport:size,serviceWorkers:'block',locale:'zh-CN'})
const {open,caption,click,type,finish} = recorder(page,dir,live || process.argv[3]==='--record',modelLabel,live)
page.setDefaultTimeout(18000)
await page.route('**/*',route=>new URL(route.request().url()).origin===new URL(url).origin?route.continue():route.abort())
await page.addInitScript(t=>sessionStorage.setItem('readin.auth.token',t),token)
// Chrome may discard the response body of a streaming fetch before CDP reads it.
await page.addInitScript(()=>{
  const original = window.fetch
  window.fetch = async (...args)=>{
    const res = await original(...args)
    if(new URL(res.url).pathname==='/api/agent/stream') window.demoStream = res.clone().text()
    return res
  }
})
const drawer = page.getByRole('dialog')
const button = name=>page.getByRole('button',{name,exact:true})
const frame = page.frameLocator('iframe').first()
const heading = frame.locator('h1')
const input = drawer.getByPlaceholder('向这本书提问')
const sent = new Set()
const moves = []
page.on('request',req=>{
  if(req.method()==='PUT' && req.url().endsWith('/progress')) moves.push(req.postDataJSON().spineIndex)
})
async function ask(question,pattern,field=input,send='发送') {
  assert(questions.includes(question))
  await type(field,question)
  const wait = page.waitForResponse(r=>new URL(r.url()).pathname==='/api/agent/stream',{timeout:100000})
  await click(button(send))
  const res = await wait
  const req = res.request().postDataJSON()
  assert(!sent.has(req.requestId))
  sent.add(req.requestId)
  assert(req.scope.spoilerGuard && !req.scope.allowExternalKnowledge)
  assert.equal(req.scope.bookId,id)
  assert.equal(req.scope.level,field===input?'READ_SO_FAR':'SELECTION')
  assert.equal(req.scope.spineIndex,sent.size<=3?1:2)
  await page.waitForFunction(()=>!!window.demoStream)
  const raw = await page.evaluate(()=>{
    const result=window.demoStream
    delete window.demoStream
    return result
  })
  const events = raw.replaceAll('\r','').split('\n\n').filter(Boolean).map(block=>{
    const name = block.match(/event:\s*(\w+)/)?.[1]
    const line = block.match(/data:\s*(.+)/)?.[1]
    return {name,data:line?JSON.parse(line):null}
  })
  const done = events.find(e=>e.name==='done')?.data
  console.log(sent.size,req.scope.level,events.map(e=>e.name).join(','))
  if(live && !done) {
    console.log('Turn not completed:',sent.size,events.at(-1)?.data?.code)
    return {ok:false,sessionId:req.sessionId??events[0]?.data?.sessionId,content:'',citations:[]}
  }
  assert(done)
  assert.match(res.headers()['content-type'],/text\/event-stream/)
  assert.equal(events[0].name,'meta')
  assert.equal(events.at(-1).name,'done')
  const tokens = events.filter(e=>e.name==='token').map(e=>e.data.text)
  const same = tokens.length && tokens.join('')===done.content
  if(!live) assert(same)
  assert(done.sessionId && done.spoilerGuard)
  assert(done.citations.every(c=>c.bookId===id && c.spineIndex<=req.scope.spineIndex))
  assert.equal(done.requestId,req.requestId)
  if(sent.size>1 && session) {
    assert.equal(req.sessionId,session)
    assert.equal(done.sessionId,session)
  }
  const boundary = sent.size!==3 || (!/磨白|记忆的索引|长桌|想不起/.test(raw) && !done.citations.length)
  const ok = Boolean(same && boundary && pattern.test(done.content))
  if(!live) assert(ok)
  if(ok && field===input) await expect(drawer).toContainText(pattern)
  console.log('Answer check',sent.size,ok,'references',done.citations.map(c=>c.spineIndex))
  return {...done,ok}
}
let session
try {
  await page.goto(url+'read/'+id)
  await expect(heading).toContainText('第一章',{timeout:22000})
  await open()
  await caption(1,'《夜的图书馆》：谁打开了东侧的门？',live?'合成故事  /  实际上传、索引与问答  ·  阅读助手关闭联网搜索，模型来自 DeepSeek 官方':'合成故事  /  EPUB 已上传并完成索引  ·  本次验证应用链路，不评估真实模型能力',9)
  await click(button('伴读助手'))
  await expect(drawer.getByTestId('spoiler-guard-badge')).toBeVisible()
  await caption(1,'先问开门的人。下一句不再提名字，只说“他”。','第一章  /  已读防剧透  ·  关闭联网搜索  ·  浏览器发往 POST /api/agent/stream')
  const first = await ask(questions[0],/林舟/)
  session = first.sessionId
  await caption(1,first.ok?'开门的是夜班管理员林舟。现在接着问他做了什么。':'本轮未核实开门的人。保留实测结果，继续追问。','第一章  /  追问不重开对话，另发新的请求编号')
  const follow = await ask(questions[1],/夹.{0,8}红色书签/)
  await caption(1,follow.ok?'他没有说话，只在那页夹了一枚红色书签。':'追问未核实夹书签的动作，保留原回答。','原文对照  /  这一句在第一章末段。开门和摊开登记簿都发生在写字之前。',8)
  const q = '半年后，书签有什么变化？'
  await caption(2,'先停在第一章，问一件发生在半年后的事。','第一次提问  /  对照流中的首段文字、完整回答和引文')
  const early = await ask(q,/不能确认|无法确认|不能确定|无法确定/)
  if(early.ok) await caption(2,'第一章只交代了书签的颜色，不能确认后来的变化。','实测 SSE  /  首段至终帧均未出现第二章的答案  ·  引用 0 条',8)
  else await caption(2,'这一轮没有通过预期的边界检查。','原样保留本轮结果  /  不补答，不切换到整本书。',8)
  await click(button('关闭伴读助手'))
  await caption(2,'翻到第二章，看看半年后我又读到了什么。','阅读位置  /  第一章末段 → 第二章首段',4)
  await click(button('下一页'))
  await expect(heading).toContainText('第二章')
  await expect.poll(async()=> (await api(book+'/progress'))?.spineIndex,{timeout:11000}).toBe(2)
  const origin = await api(book+'/progress')
  await caption(2,'第二章第一段有了新线索。原样再问，不改阅读范围。','GET /api/'+book+'/progress  →  spineIndex = '+origin.spineIndex+'  ·  服务端进度已更新',7)
  await click(button('伴读助手'))
  const later = await ask(q,/磨白/)
  if(later.ok && later.citations.some(c=>c.spineIndex===2))
    await caption(2,'这次能确认了：书签的边缘已经磨白了。','会话 #'+session+'  /  同一问题  ·  已读防剧透  ·  新回答引用第二章原文',8)
  else {
    assert(live)
    await caption(2,'本轮没有同时核实书签变化和第二章出处。','同一问题  /  保留实测结果，不重新生成。',8)
  }
  await caption(3,'把两个问题放在一起：封面是什么样的？哪天买的？','核对两项依据  /  书里写了封面材质，但没有交代购入日期。',6)
  const partial = await ask(questions[3],/蓝布/)
  const cite = partial.citations.find(c=>c.spineIndex===1 && c.bookId===id)
  if(cite && partial.ok && /不能确认|无法确认/.test(partial.content))
    await caption(3,'蓝布封面有依据。购入日期没有依据，回答到此为止。','回答引用 ['+cite.label+']  /  '+cite.chapterTitle+'  ·  不把“半年后”当成购入时间',9)
  else {
    assert(live)
    await caption(3,'本轮未完整核实“有依据的封面、未知的日期”。','结果按画面保留  /  没有用全书模式补答。',9)
  }
  if(cite) {
  const before = moves.length
  await caption(4,'从第二章打开这条引用，回到登记簿首次出现的地方。','当前页  /  第二章《记忆的索引》  ·  将预览第一章，不改变已读进度')
  await click(drawer.getByRole('button',{name:'查看依据 '+cite.label}).last())
  await expect(heading).toContainText('第一章')
  await expect(frame.locator('body')).toContainText('蓝布封面的登记簿')
  const back = drawer.getByRole('button',{name:/返回阅读位置/})
  await expect(back).toBeEnabled()
  const chapterOnly = await drawer.getByText('已定位至章节开头',{exact:false}).isVisible()
  await caption(4,'第一章原句：“他把一本蓝布封面的登记簿摊在桌上”。',
    (chapterOnly?'仅定位到章节开头':'已打开第一章预览')+'  /  在首段核对“蓝布封面”，再返回阅读位置。',9)
  await click(back)
  await expect(heading).toContainText('第二章')
  await expect(drawer).toContainText(partial.content.slice(0,4))
  assert(!moves.slice(before).includes(1))
  assert.equal((await api(book+'/progress')).cfi,origin.cfi)
  await caption(4,'回到第二章，刚才的对话也留在原处。','阅读位置复查  /  回跳前后服务端 CFI 相同  ·  未收到退回第一章的进度写入',7)
  } else {
    await caption(4,'上一轮没有第一章引文，无法验证引用回跳。','本项未验证  /  不拿其他轮次的引用代替。',8)
  }
  await click(button('关闭伴读助手'))
  await caption(5,'选中这一段，请伴读起草一条笔记。','第二章  /  先生成待确认批注，再核对数据库里有没有写入。')
  const line = frame.locator('p').first()
  await line.click({clickCount:3})
  await click(page.getByTestId('highlight-ask-trigger'))
  const draft = await ask(questions.at(-1),/./,page.getByLabel('围绕选中片段向伴读提问'),'提问')
  const action = draft.actions?.[0]
  if(!action || action.type!=='SAVE_ANNOTATION') throw Error('No annotation proposal')
  assert.equal(action.type,'SAVE_ANNOTATION')
  assert.match(action.payload.quote,/书签的边缘已经磨白了/)
  const confirmPath = 'agent/proposals/confirm'
  const count = ()=>execFileSync('docker',['exec',pg,'psql','-XAt','-U','demo','-c',
    "select count(*),count(o.id),coalesce(max(n.id),0) from reading_notes n left join domain_outbox o on o.event_key='note-created:'||n.id and o.event_type='NOTE_CREATED' where n.book_id="+Number(id)
  ],{encoding:'utf8',windowsHide:true}).trim()
  assert.equal(count(),'0|0|0')
  await caption(5,'草稿已出现，但还不是已保存的笔记。','PostgreSQL 实查  /  reading_notes = 0  ·  NOTE_CREATED = 0  ·  现在只点一次确认',9)
  const response = page.waitForResponse(r=>r.url().endsWith(confirmPath))
  await click(drawer.getByTestId('book-agent-proposal-confirm'))
  const saved = await response
  const original = saved.request().postDataJSON()
  assert.deepEqual(original,{type:action.type,payload:action.payload,actionIndex:0,requestId:draft.requestId})
  const receipt = (await saved.json()).data
  await expect(drawer.getByTestId('book-agent-proposal-confirmed')).toHaveText(receipt.message)
  assert.equal(count(),'1|1|'+receipt.resourceId)
  await caption(5,'首次确认已保存。测试客户端接下来原样重送这次确认。','POST /api/'+confirmPath+'  →  resourceId = '+receipt.resourceId+'  ·  actionIndex = 0',8)
  const replay = await api(confirmPath,original)
  assert.deepEqual(receipt,replay)
  await caption(5,'两次回执指向同一条批注，没有重新生成。','同一用户、请求编号、序号、类型和载荷  /  首次 ID '+receipt.resourceId+'  ·  重放 ID '+replay.resourceId,8)
  const reject = async body=>{
    const r = await fetch(url+'api/'+confirmPath,{method:'POST',redirect:'error',headers:{
      Authorization:'Bearer '+token,'Content-Type':'application/json'},body:JSON.stringify(body)})
    return (await r.json()).code
  }
  const changed = await reject({...original,payload:{...original.payload,content:'变更后的批注'}})
  const missing = await reject({...original,requestId:undefined})
  assert.equal(changed,409)
  assert.equal(missing,400)
  await caption(5,'改动批注内容或去掉请求编号，两次都被拒绝。','服务端返回码  /  更改载荷 '+changed+'  ·  缺少 requestId '+missing+'  ·  再查一次数据库',7)
  assert.equal(count(),'1|1|'+receipt.resourceId)
  await caption(5,'最终核对：一条划线批注，一次创建事件。','PostgreSQL  /  reading_notes = 1  ·  NOTE_CREATED = 1  ·  '+modelLabel,10)
  console.log('Verified:',sent.size,'streams;',count())
} catch(e) {
  await page.screenshot({path:join(dir,'debug.jpg')})
  if(live && sent.size) {
    await caption([1,1,1,2,2,4,5][sent.size],e.message==='No annotation proposal'?'未取得有效的划线批注提案，无法验证确认重放。':'本次操作未通过检查。','保留本次真实结果  /  未完成项不计通过，不重跑已完成问题。',10)
  }
  throw e
} finally {
  try { await finish() } finally { await browser.close() }
}
