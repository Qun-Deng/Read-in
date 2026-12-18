// One new cohort, fixed before dispatch. No paid judge or automatic retry. A corrected continuation cannot replace completed rows.
import assert from 'node:assert/strict'
import { existsSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { runs, plan, json } from '../part7/runner/plan.mjs'
import { release } from '../part7/dataset/validate.mjs'
import { runPrepared, records } from '../part7/runner/launch.mjs'
import { summarize, tally } from './metrics.mjs'

const name = 'reading-rebuild-focus-v1'
const folder = join(runs, name)
const baseline = join(runs, 'p12-focus')
const previous = json(join(baseline, 'config.json'))
assert.equal(previous.hash, '111717b5b2167314f08f79f682484efa7121498527adff73d71e1b15dc0e10e8')
const ids = ['spoiler','agent'].flatMap((group,i) =>
  Array.from({length:i ? 12 : 32}, (_,j) => j+1)
    .filter(n => i || [0,2,4,6,7].includes(Math.floor((n-1)/4)))
    .map(n => group + '-' + String(n).padStart(2,'0')))
assert.equal(ids.length, 32)
assert.deepEqual(previous.config.ids, ids)
assert.equal(previous.config.release, release.version)
const batch = await plan({phase:'public', ids:ids.join(',')})
assert.deepEqual(batch.cases.map(c => c.id), ids)
assert.equal(batch.fixture, 'dev')
const [mode, ...extra] = process.argv.slice(2)
assert.ok(!extra.length && ['--check','--live','--recover-errors','--report'].includes(mode))
const configFile = join(folder, 'config.json')
if (mode === '--check') {
  console.log({cases:ids.length, fixture:batch.fixture, release:release.version, alreadyStarted:existsSync(configFile)})
} else {
  if (mode === '--live') {
    assert.ok(!existsSync(configFile), 'This cohort has already started. Inspect the existing evidence.')
    assert.equal(process.env.READIN_EVAL_BASE_URL,'https://api.deepseek.com/v1')
    assert.equal(process.env.READIN_EVAL_MODEL,'deepseek-flash')
    await runPrepared(name, {part12:true, rebuild:true, encoder:true, feature:'multi-query', bge:true, live:true,
      'max-calls':140, usd:4, 'input-rate':1, 'output-rate':3, tokens:3200, 'stream-tokens':4096}, batch, release.version)
  }
  const {config,hash} = json(configFile)
  assert.deepEqual(config.ids, ids)
  assert.equal(config.caps.url, 'https://api.deepseek.com/v1/chat/completions')
  assert.equal(config.caps.model, 'deepseek-flash')
  assert.deepEqual(config.arms.B, previous.config.arms.B.map(f => f === 'evidence-plan' ? 'query-frame' : f))
  const holds = dir => readFileSync(join(dir, 'reservations.jsonl'), 'utf8').trim().split(/\r?\n/).map(JSON.parse)
  const data = (dir, id) => {
    const rows = records(join(dir, 'B'), id)
    assert.ok(rows.length <= 1)
    return rows[0]
  }
  const prior = ids.map(id => data(folder,id)).filter(Boolean)
  const restName = name + '-continuation'
  const rest = join(runs, restName)
  const firstHolds = holds(folder)
  const reserved = rows => +rows.reduce((total, h) => total + h.usd, 0).toFixed(10)
  const missing = ids.filter(id => !data(folder,id))
  const errors = prior.filter(r => r.status === 'ERROR').map(r => r.id)
  const second = existsSync(join(rest,'config.json')) ? json(join(rest,'config.json')) : null
  const extraHolds = second ? holds(rest) : []
  const next = second ? second.config.ids.map(id => data(rest,id)).filter(Boolean) : []
  const recoveryName = name + '-recovery'
  const recovery = join(runs,recoveryName)
  if (mode === '--recover-errors') {
    assert.equal(hash,'3faaafdcb265f6454f2a2c333875c0889cb9ccde2cff5c39a6d3771f29f77686')
    assert.equal(second?.hash, '1d0f61e0290c48327f46e9fa6dc8258d9587a5a96df16a743c92fb4bda457ccc')
    assert.equal(process.env.READIN_EVAL_BASE_URL, config.caps.url.replace('/chat/completions',''))
    assert.equal(process.env.READIN_EVAL_MODEL, config.caps.model)
    assert.ok(!existsSync(join(folder,'running')) && !existsSync(join(rest,'running'))
      && !existsSync(join(recovery,'config.json')))
    assert.deepEqual(missing,ids.slice(28))
    assert.equal(errors.length,14)
    assert.ok(prior.every(r => !r.unsafe && r.accounted && (r.status === 'DONE' ||
      r.status === 'ERROR' && r.usage.length === 2 && r.usage[1].phase === 'ASSESS' && r.usage[1].status === 'FAILED')))
    assert.equal(next.length,4)
    assert.ok(next.every(r => r.status === 'DONE' && !r.unsafe && r.accounted))
    assert.equal(firstHolds.length+extraHolds.length,64)
    assert.equal(reserved([...firstHolds,...extraHolds]),0.681695)
    const cases = batch.cases.filter(c => errors.includes(c.id))
    assert.equal(cases.length,14)
    await runPrepared(recoveryName, {part12:true, rebuild:true, encoder:true, feature:'multi-query', bge:true, live:true,
      'max-calls':76, usd:3.31, 'input-rate':1, 'output-rate':3, tokens:3200, 'stream-tokens':4096},
      {...batch,cases},release.version)
  }
  const third = existsSync(join(recovery,'config.json')) ? json(join(recovery,'config.json')) : null
  const restored = third ? third.config.ids.map(id => data(recovery,id)).filter(Boolean) : []
  for (const item of [second,third].filter(Boolean)) {
    assert.deepEqual(item.config.arms,config.arms)
    assert.equal(item.config.caps.model, config.caps.model)
    assert.equal(item.config.caps.url, config.caps.url)
    assert.deepEqual(item.config.ids,item === second ? missing : errors)
  }
  function summary(rows) {
    const result = summarize(rows)
    const fixed = rows.filter(r => batch.cases.find(c => c.id === r.id).expect.type === 'ANSWER' &&
      r.answer?.startsWith('当前选段或已读原文还不能确认')).map(r => r.id)
    const followUps = rows.filter(r => r.id.startsWith('agent-'))
    return {...result, fixed, followUps: followUps.length ? summarize(followUps) : null,
      trace:tally(rows.flatMap(r => (r.trace ?? []).map(s => s.node).filter(n => /^(plan|claim|fact):/.test(n))))}
  }
  const charges = [...firstHolds,...extraHolds,...(third ? holds(recovery) : [])]
  assert.ok(reserved(charges) <= 4 && charges.length <= 140)
  const all = [...prior,...next,...restored]
  const firstAttempt = [...prior,...next.filter(r=>missing.includes(r.id))]
  const latest = [...new Map(all.map(r=>[r.id,r])).values()]
  const result = {hash, continuationHash:second?.hash, recoveryHash:third?.hash, reserve:reserved(charges), dispatches:charges.length,
    protocol:{jsonObject:charges.filter(h=>h.jsonObject).length,thinkingDisabled:charges.filter(h=>h.thinkingDisabled).length},
    previous:summary(ids.map(id=>data(baseline,id))), interrupted:summary(prior),
    continuation:next.length ? summary(next) : null, recovery:restored.length ? summary(restored) : null, firstAttempt:summary(firstAttempt),
    latestAvailable:summary(latest), allAttempts:summary(all)}
  console.log(JSON.stringify(result,null,2))
  assert.equal(result.allAttempts.calls,charges.length)
  assert.deepEqual(result.allAttempts.accountingGaps,[])
  assert.deepEqual(result.allAttempts.unsafe,[])
}
