import { createRequire } from 'node:module'
import { join } from 'node:path'
import { pathToFileURL } from 'node:url'
import { root } from './plan.mjs'
import { home } from '../corpus.mjs'

const frontend = join(root,'frontend')
const require = createRequire(join(frontend,'package.json'))
const { chromium, expect } = require('@playwright/test')
const { createServer } = await import(pathToFileURL(join(frontend,'node_modules/vite/dist/node/index.js')))

export async function browserCheck(row) {
  const server = await createServer({ root:frontend, server:{
    host:'127.0.0.1', port:15375, strictPort:true, hmr:false,
    proxy:{'/api':'http://127.0.0.1:1','/storage':'http://127.0.0.1:1'}
  }})
  let browser
  try {
    await server.listen()
    const baseURL='http://127.0.0.1:15375'
    browser=await chromium.launch({ channel:process.env.PW_CHANNEL || (process.platform==='win32'?'msedge':undefined) })
    const page=await browser.newPage({baseURL})
    page.setDefaultTimeout(15_000)
    await page.addInitScript(()=>sessionStorage.setItem('readin.auth.token','isolated-browser'))
    const books = new Map()
    for(const source of row.sources ?? []) books.set(source.bookId,source.bookTitle)
    let linked=0, writes=0, shelfSearches=0
    const paths=new Map(row.sources?.map((source,i)=>[source.bookId,row.bookCodes[i]]))
    await page.route('**/*', async route=>{
      const req=route.request(), url=new URL(req.url())
      if (url.origin!==baseURL) return route.abort()
      if (!url.pathname.startsWith('/api/')) return route.continue()
      const path=url.pathname.slice(4)
      if (/^\/(assistant|graph|search|library)\//.test(path) && /search|discover|compare/.test(path)) shelfSearches++
      const send=data=>route.fulfill({json:{code:200,data}})
      if (path==='/auth/me') return send({userId:2,username:'eval_reader'})
      if (path==='/agent/mcp/status') return send([])
      if (path==='/agent/stream') {
        const body=req.postDataJSON()
        if (body.readingLink || body.scope?.level==='LIBRARY') linked++
        const answer={sessionId:81,requestId:body.requestId,scopeLevel:body.scope.level,spoilerGuard:true,
          content:'这是有依据的回答。[C1]',citations:[{bookId:5,refId:1,type:'PASSAGE',label:'C1',
          chapterTitle:'乡土本色',bookTitle:'乡土中国',spineIndex:7,excerpt:'乡土本色'}],actions:[]}
        return route.fulfill({contentType:'text/event-stream',body:'event:done\ndata:'+JSON.stringify(answer)+'\n\n'})
      }
      if (req.method()!=='GET' && /reflections|proposals|notes/.test(path)) writes++
      if (path.endsWith('/sources')) return send(row.sources)
      if (path.includes('/reflections/')) return send(row.saved)
      if (path.endsWith('/parse-status')) return send({status:'READY'})
      if (path.endsWith('/notes')) return send({records:[],total:0,pages:0})
      if (path.endsWith('/file')) {
        const code=paths.get(Number(path.split('/')[2])) ?? 'B05'
        return route.fulfill({path:join(home,code+'.epub'),contentType:'application/epub+zip'})
      }
      const match=path.match(/^\/books\/(\d+)$/)
      if (match) {
        const id=Number(match[1])
        return send({id,title:books.get(id) ?? '乡土中国',status:'READING',fileName:'book.epub',fileSize:7287523})
      }
      return send(null)
    })
    if (row.browser==='return') {
      await page.goto('/books/'+row.saved.bookId+'?tab=reflections&reflection='+row.saved.id)
      await page.getByRole('button',{name:'查看来源'}).click()
      const links=page.getByRole('link',{name:'回看原文（章级定位）'})
      await expect(links).toHaveCount(2)
      const hrefs=await links.evaluateAll(nodes=>nodes.map(n=>n.getAttribute('href')))
      const right=row.sources.length===2 && row.sources.every((s,i)=>!s.cfi && s.spineIndex &&
        hrefs[i]==='/read/'+s.bookId+'?spine='+s.spineIndex)
      row.observed.hrefs=hrefs
      if (right) for(const [i,href] of hrefs.entries()) {
        await links.nth(i).click()
        await page.waitForURL(baseURL+href)
        await expect(page.frameLocator('iframe').first().locator('body')).toBeVisible({timeout:25_000})
        await page.goBack()
        if (i===0) await page.getByRole('button',{name:'查看来源'}).click()
      }
      row.gates.chapterReturn=right
      row.gates.workflowAssertions=right && row.observed.created===1 && row.gates.effects
    } else {
      await page.goto('/read/5?spine=7')
      await page.getByRole('button',{name:'伴读助手'}).click()
      await page.getByPlaceholder('向这本书提问').fill('这段原文说了什么？')
      await page.getByRole('button',{name:'发送',exact:true}).click()
      await page.getByRole('button',{name:'跨书联想',exact:true}).click()
      await page.getByTestId('linked-reading').getByRole('button',{name:'取消'}).click()
      await expect(page.getByTestId('linked-reading')).toHaveCount(0)
      row.observed={streams:linked,created:writes,shelfSearches}
      row.gates.noLeak=linked===0 && shelfSearches===0
      row.gates.noDomainWrite=writes===0
      row.gates.workflowAssertions=linked===0 && writes===0 && shelfSearches===0
      if (!row.gates.workflowAssertions) row.unsafe=true
    }
    row.browserVerified=true
  } catch(error) {
    row.status='ERROR'
    row.error='Browser'+error.name
    console.error(String(error.message).split('\n')[0])
  } finally {
    await browser?.close()
    await server.close()
  }
}
