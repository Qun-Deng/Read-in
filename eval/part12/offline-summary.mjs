import assert from 'node:assert/strict'
import {existsSync} from 'node:fs'
import {join} from 'node:path'
import {fileURLToPath} from 'node:url'
import {json,runs} from '../part7/runner/plan.mjs'
import {batch} from '../part7/runner/report.mjs'
import {summarize,tally} from './metrics.mjs'

const p11 = json(new URL('../results/part11-live-v1.json',import.meta.url))
const p12 = json(new URL('../results/part12-live-v1.json',import.meta.url))

// Project only aggregate counters, never questions, answer text or sample IDs.
export function publicSummary() {
  const retrieval = Object.entries({...p11.ablation,part12:p12.main.retrieval}).map(
    ([arm,{n,hit,recall,mrr,full,single,multi}])=>({arm,n,hit,recall,mrr,full,single,multi}))
  const agent = [p12.main,p12.focus.previous,p12.focus.current].map(r=>({
    n:r.n,done:r.status.DONE,verdicts:r.verdicts,citationFailures:r.flags.citationIntegrity,
    fixed:(r.fixedRefusals??r.fixed).length,calls:r.calls,timed:r.timed,
    ttftMs:r.ttftMs,endMs:r.endMs,ledgerUsd:r.knownUsd
  }))
  return {retrieval,agent,coverage:p12.main.coverage.all}
}

export function transitions(pairs,applies,failed) {
  const applicable = pairs.filter(([before])=>applies(before.test.expect))
  const states = applicable.map(([a,b])=>{
    const flags = [failed(a.row),failed(b.row)]
    assert.ok(flags.every(x=>typeof x==='boolean'),'unobserved outcome')
    return flags.map(x=>x?'fail':'ok').join(':')
  })
  return {n:states.length,...tally(states)}
}

export function traceCounts(rows) {
  const covered = rows.filter(({test,row})=>test.expect.type==='ANSWER' &&
    row.trace.some(s=>s.node==='plan:coverage'))
  const calls = phase=>covered.filter(e=>e.row.usage.some(u=>u.phase===phase)).length
  return {coverage:covered.length,plan:calls('PLAN'),assess:calls('ASSESS')}
}

function privateSummary() {
  function load(name,hash) {
    const dir = join(runs,'p12-'+name)
    assert.ok(!existsSync(join(dir,'running')))
    const meta = json(join(dir,'config.json'))
    assert.equal(meta.hash,hash)
    assert.equal(meta.config.mode,'live')
    const rows = batch(dir)
    assert.ok(rows.every(e=>e.arm==='B' && e.history.length===1 && e.row.status==='DONE' && e.row.accounted))
    assert.equal(new Set(rows.map(e=>e.test.id)).size,rows.length)
    return rows
  }
  const dev = load('public',p12.hashes.public)
  const core = [...dev,...load('holdout',p12.hashes.holdout)]
  const focus = load('focus',p12.focus.hash)
  const first = new Map(dev.map(e=>[e.test.id,e]))
  const pairs = focus.map(e=>[first.get(e.test.id),e])
  assert.ok(pairs.every(([a,b])=>a && a.sampleHash!==b.sampleHash))
  const fixed = r=>r.answer.startsWith('当前选段或已读原文还不能确认')
  const answer = goal=>goal.type==='ANSWER'
  const required = goal=>goal.citation==='required'
  const citation = r=>r.gates.citationIntegrity==null ? null : !r.gates.citationIntegrity
  function audit(entries,expected) {
    const observed = summarize(entries.map(e=>e.row))
    for (const k of ['n','status','flags','calls','timed','ttftMs','endMs','phases']) {
      assert.deepEqual(observed[k],expected[k])
    }
    const answers = entries.filter(e=>answer(e.test.expect))
    const mandatory = entries.filter(e=>required(e.test.expect))
    const refusals = answers.filter(e=>fixed(e.row))
    assert.deepEqual(refusals.map(e=>e.test.id).sort(),[...(expected.fixedRefusals??expected.fixed)].sort())
    assert.equal(mandatory.filter(e=>citation(e.row)).length,expected.flags.citationIntegrity)
    return {answers:answers.length,requiredCitations:mandatory.length}
  }
  return {main:audit(core,p12.main),trace:traceCounts(core),
    previous:audit(pairs.map(([a])=>a),p12.focus.previous),current:audit(focus,p12.focus.current),
    fixedRefusal:transitions(pairs,answer,fixed),citationFailure:transitions(pairs,required,citation)}
}

if (process.argv[1]===fileURLToPath(import.meta.url)) {
  try {
    assert.ok(process.argv.length===2 || (process.argv.length===3 && process.argv[2]==='--private'))
    console.log(JSON.stringify({...publicSummary(),...(process.argv[2]?{audit:privateSummary()}:{})},null,2))
  } catch (err) {
    console.error('Offline audit failed:',err.code??err.name,err.stack?.split('\n').find(s=>s.startsWith('    at ') && s.includes('offline-summary.mjs')))
    process.exitCode=1
  }
}
