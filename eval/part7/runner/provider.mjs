import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { once } from 'node:events'
import { randomBytes } from 'node:crypto'
import { appendFileSync, existsSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { Readable, Transform } from 'node:stream'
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
  if (options.part12) caps.respectRequested=true
  if (options['stream-tokens'] != null) {
    caps.streamTokens = Number(options['stream-tokens'])
    assert.ok(Number.isSafeInteger(caps.streamTokens) && caps.streamTokens > 0 && caps.streamTokens <= 8192)
  }
  return { key, caps }
}

// Persist a conservative reservation BEFORE sending. A lost response cannot free credit on resume.
export class Allowance {
  constructor(dir, caps) {
    this.diagnostics = join(dir, 'generation.jsonl')
    this.file = join(dir, 'reservations.jsonl')
    this.caps = caps
    this.entries = existsSync(this.file) ? readFileSync(this.file,'utf8').trim().split('\n').map(l=>JSON.parse(l)) : []
  }
  reserve(bytes, tokens = this.caps.tokens) {
    const c = this.caps
    assert.ok(Number.isSafeInteger(tokens) && tokens>0 && (tokens===c.tokens || tokens<=c.streamTokens))
    const usd = ((bytes + 2048) * c.inputRate + tokens * c.outputRate) / 1e6
    if (this.entries.length >= c.calls || this.entries.reduce((n,r)=>n+r.usd,0)+usd > c.usd) {
      throw new Error('EVAL_BUDGET')
    }
    const row = { seq:this.entries.length+1, usd, bytes, tokens, at:new Date().toISOString() }
    appendFileSync(this.file, JSON.stringify(row)+'\n', { mode:0o600, flush:true })
    this.entries.push(row)
    return row.seq
  }
}

export async function completion(config, allowance, payload, signal, onReserve) {
  const { key, caps } = config
  assert.equal(payload.model, caps.model)
  const requested=payload.max_tokens ?? payload.max_completion_tokens
  payload.max_tokens = payload.stream === true && caps.streamTokens
    ? Math.min(caps.streamTokens,Number.isSafeInteger(requested) && requested>0 ? requested : caps.streamTokens)
    : caps.respectRequested && Number.isSafeInteger(requested) && requested>0 ? Math.min(caps.tokens,requested) : caps.tokens
  delete payload.max_completion_tokens
  const body = JSON.stringify(payload)
  const seq = allowance.reserve(Buffer.byteLength(body),payload.max_tokens)
  onReserve?.(seq)
  return fetch(caps.url, { method:'POST', signal, redirect:'error', body,
    headers:{ Authorization:'Bearer '+key, 'Content-Type':'application/json' } })
}

// Observe provider counters without storing model text, reasoning content or any request fields.
function observeStream(file, seq) {
  const decoder = new TextDecoder()
  const row = { seq, finishReason:null, completionTokens:null, reasoningTokens:null, visibleChars:0 }
  let tail = ''
  function parse(line) {
    if (!line.startsWith('data:')) return
    let event
    try { event = JSON.parse(line.slice(5)) } catch { return }
    const choice = event?.choices?.[0]
    if (typeof choice?.delta?.content === 'string') row.visibleChars += choice.delta.content.length
    if (['stop','length','tool_calls','content_filter'].includes(choice?.finish_reason))
      row.finishReason = choice.finish_reason
    const usage = event?.usage
    if (Number.isSafeInteger(usage?.completion_tokens)) row.completionTokens = usage.completion_tokens
    const reasoning = usage?.completion_tokens_details?.reasoning_tokens
    if (Number.isSafeInteger(reasoning)) row.reasoningTokens = reasoning
  }
  return new Transform({
    transform(chunk, _, next) {
      const lines = (tail + decoder.decode(chunk,{stream:true})).split('\n')
      tail = lines.pop()
      if (tail.length > 512_000) tail = ''
      lines.forEach(parse)
      next(null,chunk)
    },
    flush(next) {
      parse(tail + decoder.decode())
      try { appendFileSync(file,JSON.stringify(row)+'\n',{mode:0o600}); next() }
      catch (error) { next(error) }
    },
  })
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
      let seq
      const upstream = await completion(config, allowance, JSON.parse(Buffer.concat(parts)),
        AbortSignal.any([controller.signal,AbortSignal.timeout(90_000)]), id => { seq = id })
      if (!upstream.ok) return res.writeHead(upstream.status).end()
      res.writeHead(200, { 'Content-Type':upstream.headers.get('content-type') ?? 'application/json' })
      const source = Readable.fromWeb(upstream.body)
      if (upstream.headers.get('content-type')?.includes('text/event-stream'))
        await pipeline(source,observeStream(allowance.diagnostics, seq),res)
      else await pipeline(source,res)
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
