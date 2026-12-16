import assert from 'node:assert/strict'
import {existsSync,readFileSync} from 'node:fs'
import {join} from 'node:path'
import {execFileSync} from 'node:child_process'
import {fileURLToPath} from 'node:url'
import {runs,json} from '../part7/runner/plan.mjs'
import {records} from '../part7/runner/launch.mjs'
import {release,validate,loadLane} from '../part7/dataset/validate.mjs'
import {sha} from '../part7/corpus.mjs'
import {coverage,retrieval,routes} from '../part11/metrics.mjs'
import {sealed,compound} from './sets.mjs'
import {budget,diagnose,quantiles,sum,summarize,tally} from './metrics.mjs'

const specimens=new Map(validate({full:true}).map(c=>[c.id,c]))
const compoundCases=compound(['dev','holdout'].flatMap(l=>loadLane(l).cases).filter(c=>c.expect.type==='RETRIEVE'))
const spend=[], hashes={}, results={}
function inspect(lane,expected) {
  const dir=join(runs,'p12-'+lane)
  assert.ok(!existsSync(join(dir,'running')))
  const {config,hash}=json(join(dir,'config.json'))
  hashes[lane]=hash
  assert.equal(config.index,'bge-f03589c')
  assert.ok(config.arms.B.includes('local-ranker') && config.arms.B.includes('independent-needs'))
  const original=['public','holdout'].includes(lane)
  const pack=original?{cases:[...specimens.values()].filter(c=>(c.phase==='holdout')===(lane==='holdout')),hash:release.version}:
    lane==='compound'?{cases:compoundCases,hash:sha(JSON.stringify(compoundCases))}:sealed(lane)
  assert.equal(config.release,pack.hash)
  assert.deepEqual(config.ids,pack.cases.map(c=>c.id))
  assert.equal(config.ids.length,expected)
  const rest=lane==='p88'?dir+'-rest':null
  if (rest) {
    assert.ok(!existsSync(join(rest,'running')))
    const extra=json(join(rest,'config.json'))
    assert.deepEqual(extra.config.ids,config.ids.slice(19))
    assert.equal(extra.config.release,config.release)
    assert.deepEqual(extra.config.arms,config.arms)
    hashes['p88-rest']=extra.hash
  }
  const rows=pack.cases.map(c=>{
    const observations=records(join(dir,'B'),c.id)
    if (rest) observations.push(...records(join(rest,'B'),c.id))
    assert.equal(observations.length,1,lane+'/'+c.id)
    const row=observations[0]
    if(pack.gold) row.probe=diagnose(row,c,pack.gold[c.id])
    return row
  })
  const summary=summarize(rows)
  if (lane==='fresh') {
    const matched=new Set(rows.filter(r=>r.probe.pass).map(r=>r.id))
    summary.probes.pairs=[...matched].filter(id=>id.startsWith('before-') && matched.has(id.replace('before','after'))).length
  }
  if(config.mode==='live') {
    assert.equal(config.caps.model,'deepseek-flash')
    const charges=readFileSync(join(dir,'reservations.jsonl'),'utf8').trim().split(/\r?\n/).map(JSON.parse)
    if (rest) charges.push(...readFileSync(join(rest,'reservations.jsonl'),'utf8').trim().split(/\r?\n/).map(JSON.parse))
    spend.push({lane,calls:charges.length,reserve:+sum(charges,c=>c.usd).toFixed(8),
      maxCalls:config.caps.calls,maxUsd:config.caps.usd,ledger:summary.calls})
  } else assert.equal(summary.calls,0)
  results[lane]=summary
  if(original) {
    const report=json(join(dir,'report.json'))
    assert.equal(report.hash,hash)
    return report.rows.map((r,i)=>{
      assert.equal(r.id,rows[i].id)
      return {...r,raw:rows[i]}
    })
  }
  return rows
}
const core=[...inspect('public',180),...inspect('holdout',40)]
const main=summarize(core.map(r=>r.raw))
main.verdicts=tally(core.map(r=>r.verdict))
main.retrieval=retrieval(core.filter(r=>r.retrieval),specimens)
main.coverage=coverage(core,specimens)
Object.assign(main,routes(core,specimens))
main.fixedRefusals=core.filter(r=>specimens.get(r.id).expect.type==='ANSWER' &&
  r.raw.answer?.startsWith('当前选段或已读原文还不能确认')).map(r=>r.id)
main.factTrace=tally(core.flatMap(r=>r.raw.trace.map(s=>s.node).filter(n=>n?.startsWith('fact:'))))
main.slow=core.filter(r=>r.ttftMs>12000).map(r=>r.id)
main.timings=Object.fromEntries(Object.entries(Object.groupBy(core.filter(r=>r.status==='DONE'&&r.calls>0),
  r=>r.id.split('-')[0])).map(([k,g])=>[k,{n:g.length,ttftMs:quantiles(g.map(r=>r.ttftMs))}]))
for (const old of ['p88','p95','p10']) inspect(old,40)
const multi=inspect('compound',40)
const expanded=retrieval(multi,new Map(compoundCases.map(c=>[c.id,c])))
inspect('hard',40)
inspect('fresh',60)
const all=Object.values(results)
assert.equal(sum(all,s=>s.n),480)
const total={attempts:480,done:sum(all,s=>s.status.DONE??0),tokens:all.every(s=>s.tokens!=null)?sum(all,s=>s.tokens):null,
  knownUsd:+sum(all,s=>s.knownUsd).toFixed(8),unknownCost:sum(all,s=>s.unknownCost),...budget(spend)}
const data={hashes,main,expanded,results,total}
if (process.argv.includes('--final')) {
  const script=(path,...args)=>JSON.parse(execFileSync(process.execPath,
    [fileURLToPath(new URL(path,import.meta.url)),...args],{encoding:'utf8'}))
  data.calibration=script('../part10/calibration.mjs','report','--part12')
  data.focus=script('focus.mjs')
  const check=data.focus.current
  data.includingFocus={attempts:total.attempts+check.n,done:total.done+check.status.DONE,
    tokens:total.tokens==null||check.tokens==null?null:total.tokens+check.tokens,
    knownUsd:+(total.knownUsd+check.knownUsd).toFixed(8),unknownCost:total.unknownCost+check.unknownCost,
    ...budget([...spend,{lane:'focus',calls:check.calls,reserve:data.focus.reserve,
      maxCalls:140,maxUsd:4,ledger:check.calls}])}
}
console.log(JSON.stringify(data,null,2))
