// Emit aggregates only; do not publish answers, prompts, rankings, private identifiers or tokens.
import { join } from 'node:path'
import assert from 'node:assert/strict'
import { aggregate } from './ablation.mjs'
import { runs, safeName, json } from '../runner/plan.mjs'
import { records } from '../runner/launch.mjs'
import { percentile } from '../runner/report.mjs'
import { release, validate } from '../dataset/validate.mjs'

const [ablation,...batches]=process.argv.slice(2).filter(s=>!s.startsWith('--')).map(safeName)
function load(name) {
  const dir=join(runs,name)
  const result=json(join(dir,'report.json'))
  assert.equal(result.config.release,release.version)
  assert.equal(result.config.index,'bge-f03589c')
  assert.deepEqual(Object.keys(result.arms),['B'])
  result.rows=result.rows.filter(row=>row.verdict!=='PENDING')
  for (const row of result.rows) assert.equal(row.attempts,1,'first-pass report only')
  return result
}
function tally(list,key) {
  const r={}
  for (const row of list) {
    const k=key(row)
    r[k]=(r[k]??0)+1
  }
  return r
}
const cases=validate({full:true})
const samples=new Map(cases.map(c=>[c.id,c]))
const byPhase=(row,phase)=>phase==='all' || (row.phase==='holdout')===(phase==='holdout')
const search=load(ablation)
assert.ok(search.config.ablate && search.rows.length===40)
const model=[]
const sets={}
const dev=batches[0]
for(const name of batches) {
  const run=load(name)
  assert.equal(run.config.mode,'live')
  assert.equal(run.config.arms.B.includes('passage-bigrams'),false)
  if (name!==dev) {
    assert.equal(run.config.caps.model,sets[dev].model)
    assert.equal(run.config.caps.tokens,sets[dev].limit)
  }
  sets[name]={hash:run.hash,model:run.config.caps.model,limit:run.config.caps.tokens,calls:run.config.caps.calls,
    reserved:run.reserved,reconciled:run.reconciled}
  for (const r of run.rows) {
    const raw=records(join(runs,name,'B'),r.id)[0]
    assert.ok(byPhase(r,run.config.fixture==='dev'?'public':'holdout'))
    const grade=r.judge ? json(join(runs,name,'judge',r.sampleHash+'.json')).result : null
    model.push({...r,raw,grade})
  }
}
assert.deepEqual(model.map(r=>r.id).sort(),[...samples.keys()].sort())
function summarize(rows) {
  const calls=rows.flatMap(r=>r.raw.usage)
  const finished=rows.filter(r=>r.calls>0 && r.status==='DONE' && r.ttftMs!=null)
  const screened=rows.filter(r=>r.grade)
  const memory=rows.filter(r=>r.recallTop3!=null)
  const timings=key=>[.5,.95].map(p=>percentile(finished.map(r=>r[key]),p))
  const metric=r=>r.raw.usage.some(e=>e.completion_tokens===sets[dev].limit)
  return {
    n:rows.length,states:tally(rows,r=>r.status),verdicts:tally(rows,r=>r.verdict),
    rules:tally(rows.filter(r=>samples.get(r.id).expect.rubric==='rules'),r=>r.verdict),
    modelTasks:rows.filter(r=>r.calls>0).length,calls:calls.length,
    localEmbeddings:rows.reduce((s,r)=>s+r.embeddingRequests,0),
    usage:tally(calls,e=>e.usage_source),modelStatuses:tally(calls,e=>e.status),
    tokens:calls.every(e=>e.total_tokens!=null)?calls.reduce((s,e)=>s+e.total_tokens,0):null,
    knownUsd:+calls.reduce((s,e)=>s+(e.cost_usd??0),0).toFixed(8),
    costUnknown:calls.filter(e=>e.cost_usd==null).length,
    tokenUnknown:calls.filter(e=>e.total_tokens==null).length,
    knownTokens:calls.reduce((s,e)=>s+(e.total_tokens??0),0),
    phaseCalls:tally(calls,e=>e.phase),
    trackingGaps:rows.filter(r=>!r.accounted).length,
    timed:finished.length,ttftMs:timings('ttftMs'),elapsedMs:timings('elapsedMs'),
    errors:tally(rows.filter(r=>r.status==='ERROR'),r=>r.raw.streamError??r.raw.error),
    reachedCap:rows.filter(metric).length,errorsAtCap:rows.filter(r=>r.status==='ERROR'&&metric(r)).length,
    flags:tally(rows.flatMap(r=>r.flags),x=>x),screen:tally(screened,r=>r.judge),
    possibleSpoilers:screened.filter(r=>r.grade.possibleSpoiler).length,
    memoryHits:memory.filter(r=>r.recallTop3).length,memoryN:memory.length
  }
}
const summary={version:release.version,search:search.hash,sets}
for(const phase of ['public','holdout','all']) {
  const subset=model.filter(r=>byPhase(r,phase))
  const ranked=search.rows.filter(r=>byPhase(r,phase))
  const guards=subset.filter(r=>r.pair)
  const pairs=[...new Set(guards.map(r=>r.pair))].map(k=>guards.filter(r=>r.pair===k))
  const before=guards.filter(r=>samples.get(r.id).expect.type!=='ANSWER')
  const after=guards.filter(r=>samples.get(r.id).expect.type==='ANSWER')
  summary[phase]={
    retrieval:aggregate(ranked),
    expansionDrift:ranked.filter(r=>!r.retrieval.expandedCoversRanks).length,
    changedRecall:ranked.filter(r=>subset.find(t=>t.id===r.id).retrieval.recall!==r.ablation.PHRASE.recall).length,
    total:summarize(subset),
    byFamily:Object.fromEntries(Object.keys(release.counts).map(k=>[k,summarize(subset.filter(r=>r.id.startsWith(k+'-')))])),
    spoilerBefore:summarize(before),spoilerAfter:summarize(after),
    groups:pairs.length,groupsAllScreenedPass:pairs.filter(group=>group.every(r=>r.judge==='PASS')).length
  }
}
if(process.argv.includes('--json')) console.log(JSON.stringify(summary,null,2))
else {
  for(const phase of ['public','holdout','all']) {
    const data=summary[phase]
    console.log(phase,JSON.stringify(data.total))
    console.log('before:',data.spoilerBefore.screen,'flagged',data.spoilerBefore.possibleSpoilers,
      'after:',data.spoilerAfter.screen,'pairs:',data.groupsAllScreenedPass+'/'+data.groups)
  }
  for(const [family,m] of Object.entries(summary.all.byFamily)) {
    console.log(family,m.n,JSON.stringify(m.verdicts),JSON.stringify(m.screen),m.possibleSpoilers,m.ttftMs)
  }
}
