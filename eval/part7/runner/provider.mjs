import assert from 'node:assert/strict'
import { isDeepStrictEqual } from 'node:util'
import { createServer } from 'node:http'
import { once } from 'node:events'
import { randomBytes } from 'node:crypto'
import { appendFileSync, existsSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { createRequire } from 'node:module'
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

// USD at 12 decimal places = a per-million price with six decimal places.
// Round costs up, caps down. Old rows consume their recorded USD, never today's tariff.
function units(value, places, roundUp) {
  assert.ok(Number.isFinite(value) && value > 0, 'invalid budget amount')
  const [mantissa, exponent] = String(value).split('e')
  const [whole, fraction = ''] = mantissa.split('.')
  const digits = BigInt(whole + fraction)
  const shift = places + Number(exponent ?? 0) - fraction.length
  if (shift >= 0) return digits * 10n ** BigInt(shift)
  const divisor = 10n ** BigInt(-shift)
  return (digits + (roundUp ? divisor - 1n : 0n)) / divisor
}

function costUnits(input, output, rates) {
  return BigInt(input) * units(rates.inputRate, 6, true) + BigInt(output) * units(rates.outputRate, 6, true)
}

// Diagnostic only. Never authorize from a characters/token ratio.
function estimateInput({messages, tools, response_format}) {
  const text = JSON.stringify({messages, tools, response_format})
  let weight = 0
  for (const ch of text) weight += /[\u3000-\u9fff\uff00-\uffef]/u.test(ch) ? 70 : /\s/u.test(ch) ? 10 : 25
  return Math.ceil(weight / 100)
}

// Optional local tiktoken (tested with 1.0.22). No downloads on the live path.
const require = createRequire(import.meta.url)
const knownOptions = new Set(['messages','model','stream','stream_options','max_tokens','temperature',
  'top_p','n','stop','frequency_penalty','presence_penalty','seed','user'])
// AiPricingCatalog baseline (USD / million), not a live quote or permission to lower --*-rate.
const deepSeekRates = new Map([
  ['deepseek-flash', {inputRate:0.30, outputRate:1.20}],
  ['deepseek-v4-pro', {inputRate:1.32, outputRate:3.96}],
  ['deepseek-chat', {inputRate:0.27, outputRate:1.10}],
  ['deepseek-reasoner', {inputRate:0.55, outputRate:2.19}]
])

let o200k
function inputBudget(request, bytes) {
  const {model, messages} = request
  const textOnly = Array.isArray(messages) && messages.length > 0
    && messages.every(m => ['system','user','assistant'].includes(m?.role) && typeof m.content === 'string'
      && !/[\ud800-\udfff]/u.test(m.content) && Object.keys(m).length === 2)
  const byteEnvelope = bytes + 2048
  if (textOnly && deepSeekRates.has(model)
      && Object.keys(request).every(key => knownOptions.has(key)
        || key === 'response_format' && isDeepStrictEqual(request[key], {type:'json_object'})
        || key === 'thinking' && isDeepStrictEqual(request[key], {type:'disabled'}))
      && (request.stream_options == null || isDeepStrictEqual(request.stream_options, {include_usage:true}))) {
    // Match Java's plain chat framing. Keep every UTF-8 content byte, not a tokenizer proxy.
    const textBytes = messages.reduce((sum, m) => sum + Buffer.byteLength(m.content), 0)
    const framing = 128 + 32 * messages.length
    return { policy:'DEEPSEEK_UTF8', textBytes, framing, byteEnvelope,
      estimator:'CJK_HEURISTIC', countedText:null, estimatedInput:estimateInput(request),
      inputLimit:textBytes + framing }
  }
  if (/^gpt-(4o(-mini)?|4\.1(-mini|-nano)?)(-\d{4}-\d{2}-\d{2})?$/.test(model)
      && Object.keys(request).every(key => knownOptions.has(key))
      && textOnly) {
    try {
      o200k ??= require('tiktoken').get_encoding('o200k_base')
      const countedText = messages.reduce((sum, m) => sum + o200k.encode_ordinary(m.content).length, 0)
      const framing = 128 + 32 * messages.length
      return { policy:'O200K_TEXT', byteEnvelope, estimator:'O200K_BASE', countedText, estimatedInput:countedText + 4 * messages.length,
        inputLimit:countedText + framing }
    } catch {
      // Missing/incompatible encoder: fall through to the original conservative hold.
    }
  }
  return { policy:'FULL_BYTES', byteEnvelope, estimator:'CJK_HEURISTIC', countedText:null,
    estimatedInput:estimateInput(request), inputLimit:byteEnvelope }
}

function readRows(file) {
  return existsSync(file) ? readFileSync(file,'utf8').split(/\r?\n/).filter(Boolean).map(JSON.parse) : []
}

// Persist a conservative reservation BEFORE sending. A lost response cannot free credit on resume.
export class Allowance {
  constructor(dir, caps) {
    this.diagnostics = join(dir, 'generation.jsonl')
    this.receipts = join(dir, 'reconciliation.jsonl')
    this.file = join(dir, 'reservations.jsonl')
    assert.ok(Number.isSafeInteger(caps.calls) && caps.calls > 0)
    for (const limit of [caps.tokens, caps.streamTokens ?? caps.tokens])
      assert.ok(Number.isSafeInteger(limit) && limit > 0 && limit <= 8192)
    this.caps = Object.freeze({...caps})
    this.entries = readRows(this.file)
    this.blocked = readRows(this.receipts).some(row => row.exceeded || row.rateMismatch)
    this.held = this.entries.reduce((sum, row, i) => {
      assert.equal(row.seq, i + 1, 'invalid reservation sequence')
      return sum + units(row.usd, 12, true)
    }, 0n)
  }

  reserve(bytes, tokens = this.caps.tokens) {
    return this.#reserve(bytes, tokens, false, { inputLimit:bytes + 2048, estimator:null, estimatedInput:null })
  }

  reserveRequest(body) {
    const request = JSON.parse(body)
    assert.equal(request.model, this.caps.model)
    assert.ok((request.n == null || request.n === 1) && request.max_completion_tokens == null)
    const bytes = Buffer.byteLength(body)
    return this.#reserve(bytes, request.max_tokens, request.stream === true, {
      ...inputBudget(request, bytes),
      jsonObject:request.response_format?.type === 'json_object',
      thinkingDisabled:request.thinking?.type === 'disabled'
    })
  }

  #reserve(bytes, tokens, stream, budget) {
    const c = this.caps
    const ceiling = stream ? c.streamTokens ?? c.tokens : c.tokens
    assert.ok(Number.isSafeInteger(tokens) && tokens > 0 && tokens <= ceiling)
    const {inputLimit} = budget
    assert.ok(Number.isSafeInteger(bytes) && bytes >= 0 && Number.isSafeInteger(inputLimit) && inputLimit > 0)
    const amount = costUnits(inputLimit, tokens, c)
    const catalog = deepSeekRates.get(c.model)
    if (catalog && (c.inputRate < catalog.inputRate || c.outputRate < catalog.outputRate)) {
      throw new Error('EVAL_BUDGET')
    }
    if (this.blocked || this.entries.length >= c.calls || this.held + amount > units(c.usd, 12, false)) {
      throw new Error('EVAL_BUDGET')
    }
    const row = { seq:this.entries.length+1, usd:Number(amount)/1e12, bytes, tokens, at:new Date().toISOString(),
      model:c.model, inputRate:c.inputRate, outputRate:c.outputRate, catalog, ...budget }
    appendFileSync(this.file, JSON.stringify(row)+'\n', { mode:0o600, flush:true })
    this.entries.push(row)
    this.held += amount
    return row.seq
  }

  // Append evidence separately. Even a complete response does not replenish the authorized batch.
  reconcile(seq, usage, model) {
    const hold = this.entries[seq - 1]
    const count = value => Number.isSafeInteger(value) && value >= 0 ? value : null
    const input = count(usage?.prompt_tokens)
    const output = count(usage?.completion_tokens)
    const total = count(usage?.total_tokens)
    const exceeded = input > hold.inputLimit || output > hold.tokens || total > hold.inputLimit + hold.tokens
    const modelMatches = model == null ? null : model === hold.model
    const rateMismatch = !!hold.catalog && modelMatches === false
    if (exceeded || rateMismatch) this.blocked = true
    const complete = input > 0 && output != null && total === input + output && modelMatches !== false
    const receipt = { seq, input, output, total, modelMatches, exceeded, rateMismatch,
      estimateDelta:input == null || hold.estimatedInput == null ? null : input - hold.estimatedInput,
      usageUsdAtCatalogRates:complete && hold.catalog ? Number(costUnits(input, output, hold.catalog))/1e12 : null,
      usageUsdAtReservedRates:complete ? Number(costUnits(input, output, hold))/1e12 : null }
    appendFileSync(this.receipts, JSON.stringify(receipt)+'\n', {mode:0o600, flush:true})
  }
}

export async function completion(config, allowance, payload, signal, onReserve) {
  const { key, caps } = config
  assert.deepEqual(caps, allowance.caps, 'budget policy mismatch')
  assert.equal(payload.model, caps.model)
  assert.ok(payload.n == null || payload.n === 1, 'single completion required')
  const stream = payload.stream === true
  const ceiling = stream ? caps.streamTokens ?? caps.tokens : caps.tokens
  const limits = [payload.max_tokens, payload.max_completion_tokens].filter(n => n != null)
  assert.ok(limits.every(n => Number.isSafeInteger(n) && n > 0), 'invalid output limit')
  const tokens = Math.min(ceiling, ...limits)
  const request = {...payload, max_tokens:tokens}
  delete request.max_completion_tokens
  const body = JSON.stringify(request)
  const seq = allowance.reserveRequest(body)
  onReserve?.(seq)
  const response = await fetch(caps.url, { method:'POST', signal, redirect:'error', body,
    headers:{ Authorization:'Bearer '+key, 'Content-Type':'application/json' } })
  if (response.ok && !response.headers.get('content-type')?.includes('text/event-stream')) {
    const data = await response.clone().json().catch(() => null)
    allowance.reconcile(seq, data?.usage, data?.model)
  }
  return response
}

// Observe provider counters without storing model text, reasoning content or any request fields.
function observeStream(allowance, seq) {
  const decoder = new TextDecoder()
  const row = { seq, finishReason:null, completionTokens:null, reasoningTokens:null, visibleChars:0 }
  let tail = ''
  let counters, model
  function parse(line) {
    if (!line.startsWith('data:')) return
    let event
    try { event = JSON.parse(line.slice(5)) } catch { return }
    const choice = event?.choices?.[0]
    if (typeof choice?.delta?.content === 'string') row.visibleChars += choice.delta.content.length
    if (['stop','length','tool_calls','content_filter'].includes(choice?.finish_reason))
      row.finishReason = choice.finish_reason
    const usage = event?.usage
    if (event?.model != null) model = event.model
    if (usage) counters = usage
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
      try {
        allowance.reconcile(seq, counters, model)
        appendFileSync(allowance.diagnostics,JSON.stringify(row)+'\n',{mode:0o600})
        next()
      }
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
        await pipeline(source,observeStream(allowance, seq),res)
      else await pipeline(source,res)
    } catch (error) {
      if (error.message === 'EVAL_BUDGET') exhausted = true
      if (!res.headersSent) res.writeHead(exhausted ? 402 : 502).end()
      else res.destroy()
    }
  })
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  return { url:'http://127.0.0.1:'+server.address().port, token, exhausted:()=>exhausted || allowance.blocked,
    close(){ server.close(); server.closeAllConnections() } }
}
