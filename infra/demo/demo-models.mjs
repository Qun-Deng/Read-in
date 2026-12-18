import { createServer } from 'node:http'
import { randomBytes } from 'node:crypto'
import { once } from 'node:events'
import { respond } from './demo-completion.mjs'
import { mkdirSync, existsSync, openSync, closeSync } from 'node:fs'
import { join } from 'node:path'
import assert from 'node:assert/strict'

export const questions = ['谁打开东侧的门？','我写下第一行字后，他又做了什么？','半年后，书签有什么变化？',
  '登记簿的封面是什么样的，购入日期是哪天？','请为这段划线拟一条笔记批注，生成保存批注的确认卡片。']

// Gate BEFORE the shared provider reserves/sends. In particular, indexing,
// graph extraction and auto-title requests must never leave the machine.
export function allowedPrompt(body) {
  const text = body.messages.find(m=>m.role==='user')?.content
  if(typeof text!=='string') return false
  if(text.startsWith('{')){
    const data = JSON.parse(text)
    return questions.includes(data.question?.original ?? data.question)
      && !!(data.history || data.groups || data.checks)
  }
  const frame = text.match(/<frame [^>]*>(.*?)<\/frame>/s)
  if(frame) return questions.includes(JSON.parse(frame[1]).original)
  return text.match(/<question(?: [^>]*)?>(.*?)<\/question>/s)?.[1]===questions.at(-1)
}

export async function chatEndpoint(local, live, generated) {
  if (!live) return local
  const { policy, bridge, Allowance } = await import('../../eval/part7/runner/provider.mjs')
  const ledger = join(generated,'deepseek-demo-20261218')
  mkdirSync(ledger,{recursive:true})
  assert(!existsSync(join(ledger,'reservations.jsonl')), 'Live batch already attempted')
  assert(process.env.DEEPSEEK_API_KEY, 'Missing authorized credential')
  process.env.READIN_EVAL_KEY = process.env.DEEPSEEK_API_KEY
  delete process.env.DEEPSEEK_API_KEY
  process.env.READIN_EVAL_MODEL = 'deepseek-flash'
  process.env.READIN_EVAL_BASE_URL = 'https://api.deepseek.com/v1'
  const config = policy({'max-calls':36,usd:1.05,'input-rate':1,'output-rate':3,tokens:3200,'stream-tokens':4096})
  delete process.env.READIN_EVAL_KEY
  closeSync(openSync(join(ledger,'one-shot.lock'),'wx'))
  class DemoAllowance extends Allowance {
    reserveRequest(body) {
      if(!allowedPrompt(JSON.parse(body))) throw Error('Outside demo scope')
      return super.reserveRequest(body)
    }
  }
  const proxy = await bridge(config, new DemoAllowance(ledger, config.caps))
  return { ...proxy, model:config.caps.model }
}

function vector(text) {
  const values = Array(1536).fill(0)
  for(let i=0;i<text.length;i++) {
    values[text.charCodeAt(i)%1536]++
    if(i) values[(text.charCodeAt(i-1)*31+text.charCodeAt(i))%1536]+=2
  }
  return values
}

export async function localModels() {
  const token = randomBytes(20).toString('hex')
  const server = createServer(async(req,res)=>{
    if(req.headers.authorization !== 'Bearer '+token || req.method!=='POST') return res.writeHead(403).end()
    try {
      const parts = []
      for await(const chunk of req) parts.push(chunk)
      const body = JSON.parse(Buffer.concat(parts))
      if(req.url==='/v1/embeddings') {
        const data = [body.input].flat().map((s,index)=>({object:'embedding',index,embedding:vector(s)}))
        return res.writeHead(200,{'content-type':'application/json'}).end(JSON.stringify({object:'list',model:body.model,data}))
      }
      if(req.url!=='/v1/chat/completions') return res.writeHead(404).end()
      await respond(body,res)
    } catch(e) {
      console.error(e.message)
      if(res.headersSent) res.destroy()
      else res.writeHead(500).end()
    }
  })
  server.listen(0,'127.0.0.1')
  await once(server,'listening')
  return {url:'http://127.0.0.1:'+server.address().port,token,model:'demo-local',
    close(){server.close();server.closeAllConnections()}}
}
