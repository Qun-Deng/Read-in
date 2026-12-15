import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { once } from 'node:events'
import { randomBytes } from 'node:crypto'
import { appendFileSync, existsSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { Readable } from 'node:stream'
import { pipeline } from 'node:stream/promises'

export function policy(options, prefix = 'READIN_EVAL') {
  const key = process.env[prefix + '_KEY']
  const model = process.env[prefix + '_MODEL']
  const base = process.env[prefix + '_BASE_URL']
  assert.ok(key && model && base, 'explicit ' + prefix + '_KEY / _MODEL / _BASE_URL required')
  const endpoint = new URL(base.replace(/\/$/, '') + '/chat/completions')
  assert.ok(endpoint.protocol === 'https:' && !endpoint.username && !endpoint.password
    && !endpoint.search && !endpoint.hash, 'HTTPS base required; include the API prefix e.g. /v1')
  const caps = { model, url:endpoint.href, calls:+options['max-calls'], usd:+options.usd,
    inputRate:+options['input-rate'], outputRate:+options['output-rate'], tokens:+(options.tokens ?? 1024) }
  for (const x of [caps.calls,caps.usd,caps.inputRate,caps.outputRate,caps.tokens]) assert.ok(Number.isFinite(x) && x>0,
    'live runs require positive --max-calls, --usd, --input-rate and --output-rate')
  assert.ok(Number.isSafeInteger(caps.calls) && Number.isSafeInteger(caps.tokens) && caps.tokens <= 8192)
  return { key, caps }
}

// Persist a conservative reservation BEFORE sending. A lost response cannot free credit on resume.
export class Allowance {
  constructor(dir, caps) {
    this.file = join(dir, 'reservations.jsonl')
    this.caps = caps
    this.entries = existsSync(this.file) ? readFileSync(this.file,'utf8').trim().split('\n').map(l=>JSON.parse(l)) : []
  }
  reserve(bytes) {
    const c = this.caps
    const usd = ((bytes + 2048) * c.inputRate + c.tokens * c.outputRate) / 1e6
    if (this.entries.length >= c.calls || this.entries.reduce((n,r)=>n+r.usd,0)+usd > c.usd) {
      throw new Error('EVAL_BUDGET')
    }
    const row = { seq:this.entries.length+1, usd, bytes, at:new Date().toISOString() }
    appendFileSync(this.file, JSON.stringify(row)+'\n', { mode:0o600, flush:true })
    this.entries.push(row)
  }
}

export async function completion(config, allowance, payload, signal) {
  const { key, caps } = config
  assert.equal(payload.model, caps.model)
  payload.max_tokens = caps.tokens
  delete payload.max_completion_tokens
  const body = JSON.stringify(payload)
  allowance.reserve(Buffer.byteLength(body))
  return fetch(caps.url, { method:'POST', signal, redirect:'error', body,
    headers:{ Authorization:'Bearer '+key, 'Content-Type':'application/json' } })
}

// Spring sees only a short-lived loopback bearer. Never forward arbitrary paths or caller headers.
export async function bridge(config, allowance) {
  const token = randomBytes(24).toString('hex')
  let exhausted = false
  const server = createServer(async (req, res) => {
    const controller = new AbortController()
    res.once('close', () => controller.abort())
    try {
      if (req.url !== '/v1/chat/completions' || req.method !== 'POST' ||
          req.headers.authorization !== 'Bearer '+token) return res.writeHead(403).end()
      const parts = []
      let length = 0
      for await (const chunk of req) {
        length += chunk.length
        assert.ok(length <= 512_000)
        parts.push(chunk)
      }
      const upstream = await completion(config, allowance, JSON.parse(Buffer.concat(parts)),
        AbortSignal.any([controller.signal,AbortSignal.timeout(90_000)]))
      if (!upstream.ok) return res.writeHead(upstream.status).end()
      res.writeHead(200, { 'Content-Type':upstream.headers.get('content-type') ?? 'application/json' })
      await pipeline(Readable.fromWeb(upstream.body),res)
    } catch (error) {
      if (error.message === 'EVAL_BUDGET') exhausted = true
      if (!res.headersSent) res.writeHead(exhausted ? 402 : 502).end()
      else res.destroy()
    }
  })
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  return { url:'http://127.0.0.1:'+server.address().port, token, exhausted:()=>exhausted,
    close(){ server.close(); server.closeAllConnections() } }
}
