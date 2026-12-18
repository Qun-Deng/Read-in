// Four fixed regressions. A launch requires explicit approval; even a partial run consumes its slot.
import assert from 'node:assert/strict'
import { existsSync, readFileSync } from 'node:fs'
import { createConnection } from 'node:net'
import { join } from 'node:path'
import { release } from '../part7/dataset/validate.mjs'
import { runs, plan, json } from '../part7/runner/plan.mjs'
import { runPrepared, records } from '../part7/runner/launch.mjs'
import { summarize } from './metrics.mjs'

const name = 'reading-closure-4-v1'
const recoveryName = 'reading-closure-4-v2'
const folder = join(runs, name)
const recoveryFolder = join(runs, recoveryName)
const ids = ['agent-01','agent-03','agent-05','agent-06']
const batch = await plan({phase:'public',ids:ids.join(',')})
assert.equal(batch.fixture,'dev')
assert.deepEqual(batch.cases.map(c=>c.id),ids)
const [mode,...extra] = process.argv.slice(2)
assert.ok(!extra.length && ['--live','--recover-rerank','--check','--report'].includes(mode))
const policy = {calls:24, usd:0.95, model:'deepseek-flash', url:'https://api.deepseek.com/v1'}
const started = existsSync(join(folder,'config.json'))
const recovered = existsSync(join(recoveryFolder,'config.json'))

function checkReranker() {
  return new Promise((resolve, reject) => {
    const socket = createConnection({ host: '127.0.0.1', port: 15439 })
    socket.setTimeout(3000)
    socket.once('connect', () => { socket.destroy(); resolve() })
    socket.once('timeout', () => { socket.destroy(); reject(new Error('Local BGE reranker 127.0.0.1:15439 timed out')) })
    socket.once('error', () => { socket.destroy(); reject(new Error('Local BGE reranker 127.0.0.1:15439 is not running; start python eval/part11/rerank.py first')) })
  })
}

function readCohort(dir) {
  const {hash,config} = json(join(dir,'config.json'))
  assert.deepEqual(config.ids,ids)
  assert.equal(config.release,release.version)
  assert.equal(config.caps.model,policy.model)
  assert.equal(config.caps.url,policy.url+'/chat/completions')
  const rows = ids.map(id=>{
    const observations = records(join(dir,'B'),id)
    assert.equal(observations.length,1)
    return observations[0]
  })
  const holds = readFileSync(join(dir,'reservations.jsonl'),'utf8').trim().split(/\r?\n/).map(JSON.parse)
  const reserved = +holds.reduce((sum,h)=>sum+h.usd,0).toFixed(10)
  const stats = summarize(rows)
  assert.equal(stats.calls,holds.length)
  assert.deepEqual(stats.accountingGaps,[])
  assert.deepEqual(stats.unsafe,[])
  return {hash,reserved,stats,rows,results:rows.map(r=>({
    id:r.id,status:r.status,ttftMs:r.ttftMs,citations:r.citations?.length,
    stages:r.trace.map(s=>s.node).filter(n=>/^(plan|claim|fact):/.test(n))
  }))}
}

if (mode === '--check') {
  console.log({name,recoveryName,ids,policy,started,recovered})
} else {
  if (mode === '--live') {
    assert.ok(!started, 'Refused to repeat a paid cohort')
    assert.equal(process.env.READIN_EVAL_BASE_URL,policy.url)
    assert.equal(process.env.READIN_EVAL_MODEL,policy.model)
    await checkReranker()
    await runPrepared(name, {part12:true,rebuild:true,encoder:true,feature:'multi-query',bge:true,live:true,
      'max-calls':policy.calls,usd:policy.usd,'input-rate':0.30,'output-rate':1.20,tokens:3200,'stream-tokens':4096},
      batch,release.version)
  }
  const initial = readCohort(folder)
  if (mode === '--recover-rerank') {
    assert.ok(started && !recovered, 'Recovery slot already consumed or initial missing')
    assert.equal(initial.hash,'f80b8f3aee86bbad5f46cd0a00dd1ebc0c4acb39d26289a249ae70786b9b1d5f')
    assert.equal(initial.stats.calls,4)
    assert.equal(initial.reserved,0.0091308)
    assert.ok(initial.rows.every(r=>r.status==='ERROR' && r.trace.some(s=>s.node==='fact:RETRIEVAL_FAILED')))
    assert.equal(process.env.READIN_EVAL_BASE_URL,policy.url)
    assert.equal(process.env.READIN_EVAL_MODEL,policy.model)
    await checkReranker()
    await runPrepared(recoveryName, {part12:true,rebuild:true,encoder:true,feature:'multi-query',bge:true,live:true,
      'max-calls':policy.calls - initial.stats.calls, usd:+(policy.usd - initial.reserved).toFixed(6),
      'input-rate':0.30,'output-rate':1.20,tokens:3200,'stream-tokens':4096},
      batch,release.version)
  }
  const second = existsSync(join(recoveryFolder,'config.json')) ? readCohort(recoveryFolder) : null
  const totalCalls = initial.stats.calls + (second?.stats.calls ?? 0)
  const totalReserved = +(initial.reserved + (second?.reserved ?? 0)).toFixed(10)
  assert.ok(totalCalls<=policy.calls && totalReserved<=policy.usd)
  const output = second
    ? {totalCalls,totalReserved,initial:{hash:initial.hash,reserved:initial.reserved,stats:initial.stats,results:initial.results},
       recovered:{hash:second.hash,reserved:second.reserved,stats:second.stats,results:second.results}}
    : {hash:initial.hash,reserved:initial.reserved,stats:initial.stats,results:initial.results}
  console.log(JSON.stringify(output,null,2))
}
