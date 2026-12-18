import { test } from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { createRequire } from 'node:module'
import { join } from 'node:path'
import { Allowance, bridge, completion } from './provider.mjs'

const caps = { model:'deepseek-flash', url:'https://fake.invalid', calls:4, usd:1,
  inputRate:1, outputRate:3, tokens:512, respectRequested:true }

function temp(t) {
  const dir = mkdtempSync(join(tmpdir(), 'provider-test-'))
  t.after(() => rmSync(dir, {recursive:true, force:true}))
  return dir
}

test('4o plain text genuinely reduces the hold only with a matching local tokenizer', async t => {
  const policy = {...caps, model:'gpt-4o', inputRate:2.5, outputRate:10, usd:0.00075}
  const payload = {model:policy.model, messages:[{role:'user', content:'中文'.repeat(100)}], max_tokens:10}
  const stub = t.mock.method(globalThis, 'fetch', async () => Response.json({}))
  const allowance = new Allowance(temp(t), policy)
  let installed = false
  try { createRequire(import.meta.url).resolve('tiktoken'); installed = true } catch {}
  if (!installed) {
    await assert.rejects(completion({caps:policy}, allowance, payload), /EVAL_BUDGET/)
    assert.equal(stub.mock.callCount(), 0)
    return
  }
  const short = {...policy, usd:0.00074999}
  await assert.rejects(completion({caps:short}, new Allowance(temp(t), short), payload), /EVAL_BUDGET/)
  await completion({caps:policy}, allowance, payload)
  const [hold] = allowance.entries
  assert.equal(hold.estimator, 'O200K_BASE')
  assert.equal(hold.countedText, 100)
  assert.equal(hold.inputLimit, 260)
  assert.equal(hold.usd, 0.00075)
  assert.ok(hold.inputLimit < hold.bytes)
  await assert.rejects(completion({caps:policy}, allowance, payload), /EVAL_BUDGET/)
  assert.equal(stub.mock.callCount(), 1)
})

test('tool templates, structured outputs and unknown model aliases stay on the byte envelope', async t => {
  const stub = t.mock.method(globalThis, 'fetch', async () => Response.json({}))
  for (const extra of [{tools:[{type:'function'}]}, {response_format:{type:'json_object'}}, {model:'gpt-4o-other'}]) {
    const policy = {...caps, model:extra.model ?? 'gpt-4o'}
    const allowance = new Allowance(temp(t), policy)
    await completion({caps:policy}, allowance, {model:policy.model, messages:[{role:'user',content:'abc'}], ...extra})
    const [hold] = allowance.entries
    assert.equal(hold.countedText, null)
    assert.equal(hold.inputLimit, hold.bytes + 2048)
  }
  assert.equal(stub.mock.callCount(), 3)
})

test('the USD cap independently blocks before fetch even with unused call slots', async t => {
  const policy = {...caps, calls:99, tokens:5, usd:0.0021}
  const stub = t.mock.method(globalThis, 'fetch', () => assert.fail('unexpected network'))
  const allowance = new Allowance(temp(t), policy)
  await assert.rejects(completion({caps:policy}, allowance, {model:policy.model, messages:[]}), /EVAL_BUDGET/)
  assert.equal(allowance.entries.length, 0)
  assert.equal(stub.mock.callCount(), 0)
})

test('the wire limit, not the estimate or policy default, is authorized and reconciled', async t => {
  const allowance = new Allowance(temp(t), caps)
  const payload = {model:caps.model, max_tokens:80, max_completion_tokens:32,
    messages:[{role:'user', content:'这是私有内容'}]}
  t.mock.method(globalThis, 'fetch', async (_, {body}) => {
    const hold = JSON.parse(readFileSync(allowance.file, 'utf8'))
    assert.equal(hold.tokens, 32)
    assert.equal(hold.byteEnvelope, Buffer.byteLength(body) + 2048)
    assert.equal(hold.inputLimit, 128 + 32 + Buffer.byteLength('这是私有内容'))
    assert.equal(hold.policy, 'DEEPSEEK_UTF8')
    assert.equal(hold.countedText, null)
    assert.ok(hold.estimatedInput < hold.inputLimit)
    assert.equal(hold.usd, (hold.inputLimit + 32 * 3) / 1e6)
    assert.equal(JSON.parse(body).max_tokens, 32)
    assert.equal(JSON.parse(body).max_completion_tokens, undefined)
    return Response.json({model:caps.model, usage:{prompt_tokens:42, completion_tokens:8, total_tokens:50},
      choices:[{message:{content:'private'}}]})
  })
  const response = await completion({caps}, allowance, payload)
  assert.equal((await response.json()).choices[0].message.content, 'private')
  const receipt = JSON.parse(readFileSync(allowance.receipts, 'utf8'))
  assert.equal(receipt.estimateDelta, 42 - allowance.entries[0].estimatedInput)
  assert.equal(receipt.usageUsdAtReservedRates, 0.000066)
  assert.equal(receipt.usageUsdAtCatalogRates, 0.00002220)
  assert.equal(receipt.exceeded, false)
  assert.doesNotMatch(JSON.stringify([allowance.entries, receipt]), /私有内容|private/)
  assert.equal(payload.max_tokens, 80)
})

test('DeepSeek fixed controls only remove protocol padding, never content bytes or output', async t => {
  const messages = [{role:'system', content:'JSON'}, {role:'user', content:'中文'.repeat(100)}]
  const payload = {model:caps.model, messages, response_format:{type:'json_object'},
    thinking:{type:'disabled'}, max_tokens:10}
  const policy = {...caps, usd:0.000826}
  const stub = t.mock.method(globalThis, 'fetch', async () => Response.json({model:caps.model}))
  const short = {...policy, usd:0.00082599}
  await assert.rejects(completion({caps:short}, new Allowance(temp(t), short), payload), /EVAL_BUDGET/)
  const dir = temp(t)
  const allowance = new Allowance(dir, policy)
  await completion({caps:policy}, allowance, payload)
  const [hold] = allowance.entries
  assert.equal(hold.textBytes, 604)
  assert.equal(hold.inputLimit, 796)
  assert.equal(hold.usd, policy.usd)
  assert.ok(hold.inputLimit < hold.byteEnvelope)
  assert.ok(hold.jsonObject && hold.thinkingDisabled)
  assert.equal(hold.estimator, 'CJK_HEURISTIC')
  assert.equal(hold.countedText, null)
  await assert.rejects(completion({caps:policy}, new Allowance(dir, policy), payload), /EVAL_BUDGET/)
  assert.equal(stub.mock.callCount(), 1)
})

test('DeepSeek ambiguous templates and unverified aliases retain the full byte envelope', t => {
  for (const extra of [{model:'deepseek-flash-other'}, {thinking:{type:'enabled'}},
    {tools:[{type:'function'}]}, {messages:[{role:'user',content:'text',name:'x'}]},
    {response_format:{type:'json_object',schema:'text'}}, {stream_options:{include_usage:true, other:1}}]) {
    const policy = {...caps, model:extra.model ?? caps.model}
    const allowance = new Allowance(temp(t), policy)
    allowance.reserveRequest(JSON.stringify({model:policy.model, messages:[{role:'user',content:'text'}],
      max_tokens:10, ...extra}))
    const [hold] = allowance.entries
    assert.equal(hold.policy, 'FULL_BYTES')
    assert.equal(hold.inputLimit, hold.bytes + 2048)
  }
})

test('catalog cannot discount policy rates; model drift stops future reservations across restarts', async t => {
  const stub = t.mock.method(globalThis, 'fetch', async () => Response.json({model:'other',
    usage:{prompt_tokens:5, completion_tokens:1, total_tokens:6}}))
  for (const rates of [{inputRate:0.13}, {outputRate:0.27}]) {
    const policy = {...caps, ...rates}
    await assert.rejects(completion({caps:policy}, new Allowance(temp(t), policy), {model:caps.model}), /EVAL_BUDGET/)
  }
  const dir = temp(t)
  const allowance = new Allowance(dir, caps)
  await completion({caps}, allowance, {model:caps.model})
  const receipt = JSON.parse(readFileSync(allowance.receipts, 'utf8'))
  assert.equal(receipt.rateMismatch, true)
  assert.equal(receipt.usageUsdAtCatalogRates, null)
  assert.equal(receipt.usageUsdAtReservedRates, null)
  assert.throws(() => new Allowance(dir, caps).reserve(1), /EVAL_BUDGET/)
  assert.equal(stub.mock.callCount(), 1)
})

test('legacy USD stays unchanged, and a smaller estimate cannot buy an extra call', async t => {
  const dir = temp(t)
  const prior = '{"seq":1,"bytes":1,"tokens":1,"usd":0.002}\n'
  writeFileSync(join(dir, 'reservations.jsonl'), prior)
  const policy = {...caps, usd:0.003}
  const allowance = new Allowance(dir, policy)
  const stub = t.mock.method(globalThis, 'fetch', () => assert.fail('unexpected network'))
  await assert.rejects(completion({caps:policy}, allowance, {model:caps.model, max_tokens:1}), /EVAL_BUDGET/)
  assert.equal(readFileSync(allowance.file, 'utf8'), prior)
  assert.equal(stub.mock.callCount(), 0)
})

test('decimal cap is inclusive on resume and broken caps cannot inflate a send', async t => {
  const dir = temp(t)
  const policy = {...caps, usd:0.006156}
  for (let i = 0; i < 3; i++) new Allowance(dir, policy).reserve(1, 1)
  assert.throws(() => new Allowance(dir, policy).reserve(1, 1), /EVAL_BUDGET/)
  const stub = t.mock.method(globalThis, 'fetch', () => assert.fail('unexpected network'))
  const allowance = new Allowance(temp(t), caps)
  for (const invalid of [{max_tokens:0}, {max_completion_tokens:-1}, {n:2}]) {
    await assert.rejects(completion({caps}, allowance, {model:caps.model, ...invalid}))
  }
  assert.throws(() => allowance.reserve(-1))
  assert.equal(stub.mock.callCount(), 0)
})

test('stream usage beyond authorization halts new attempts even after restart', async t => {
  const dir = temp(t)
  const allowance = new Allowance(dir, caps)
  const send = globalThis.fetch
  const stub = t.mock.method(globalThis, 'fetch', async () => new Response(
    'data: {"usage":{"prompt_tokens":50,"completion_tokens":11,"total_tokens":61}}\n\ndata: [DONE]\n\n',
    {headers:{'Content-Type':'text/event-stream'}}))
  const proxy = await bridge({caps}, allowance)
  t.after(() => proxy.close())
  const response = await send(proxy.url + '/v1/chat/completions', {method:'POST',
    headers:{Authorization:'Bearer '+proxy.token},
    body:JSON.stringify({model:caps.model, stream:true, max_tokens:10})})
  await response.text()
  assert.equal(JSON.parse(readFileSync(allowance.receipts,'utf8')).exceeded, true)
  assert.equal(proxy.exhausted(), true)
  assert.throws(() => new Allowance(dir, caps).reserve(5), /EVAL_BUDGET/)
  assert.equal(stub.mock.callCount(), 1)
})
