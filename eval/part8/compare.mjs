// Recompute only from sealed local first attempts. No prompts, answers, credentials or private book IDs in output.
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {join} from 'node:path'
import {validate,release} from '../part7/dataset/validate.mjs'
import {runs,json} from '../part7/runner/plan.mjs'
import {records} from '../part7/runner/launch.mjs'
import {files,percentile} from '../part7/runner/report.mjs'

const cases=new Map(validate({full:true}).map(c=>[c.id,c]))
const part9=process.argv.includes('--part9')
const fingerprints={}
const tally=xs=>Object.fromEntries(Object.entries(Object.groupBy(xs,x=>x)).map(([k,v])=>[k,v.length]))
const lines=path=>readFileSync(path,'utf8').trim().split(/\r?\n/).map(JSON.parse)
const sum=(xs,f)=>xs.reduce((n,x)=>n+f(x),0)
const quantiles=xs=>[.5,.95].map(p=>percentile(xs,p))
const ids=rows=>rows.map(r=>r.id).sort()
const pricing=events=>({
  ledgerCalls:events.length, phases:tally(events.map(e=>e.phase)),
  tokens:events.every(e=>e.total_tokens!=null)?sum(events,e=>e.total_tokens):null,
  knownUsd:+sum(events,e=>e.cost_usd??0).toFixed(8),unknownCost:events.filter(e=>e.cost_usd==null).length
})

function load(name,streamLimit=1600) {
  const dir=join(runs,name), report=json(join(dir,'report.json'))
  const {config}=report
  fingerprints[name]=report.hash
  assert.equal(config.release,release.version)
  assert.equal(config.mode,'live')
  assert.equal(config.index,'bge-f03589c')
  assert.equal(config.caps.tokens,1600)
  assert.equal(config.caps.streamTokens??1600,streamLimit)
  assert.equal(config.caps.model,'deepseek-flash')
  assert.deepEqual(config.arms,{B:['explain-selection','cross-book-compare','direct-stats','entity-recall']})
  const reservations=lines(join(dir,'reservations.jsonl'))
  const generations=name.startsWith('p76-') ? [] : lines(join(dir,'generation.jsonl'))
  assert.ok(reservations.length<=config.caps.calls && sum(reservations,r=>r.usd)<=config.caps.usd)
  const rows=[]
  let seq=0
  for (const r of report.rows.filter(r=>r.verdict!=='PENDING')) {
    const attempts=records(join(dir,'B'),r.id)
    assert.equal(attempts.length,1)
    const raw=attempts[0]
    assert.equal(raw.status,r.status)
    assert.equal(cases.get(r.id).phase==='holdout',config.fixture==='full')
    // Harness runs tasks serially. Blocked inspections never make a reservation or a ledger entry.
    const streams=generations.filter(x=>x.seq>seq && x.seq<=seq+raw.usage.length)
    seq+=raw.usage.length
    if(generations.length) assert.equal(streams.length,raw.usage.filter(u=>u.phase==='ANSWER').length,r.id)
    const screen=r.judge?json(files(dir,r.sampleHash).judge):null
    if (screen) assert.equal(screen.sampleHash,r.sampleHash)
    rows.push({...r,raw,streams,possibleSpoiler:screen?.result?.possibleSpoiler})
  }
  assert.equal(seq,reservations.length)
  assert.equal(sum(rows,r=>r.streams.length),generations.length)
  return rows
}

function summarize(rows) {
  const timed=rows.filter(r=>r.status==='DONE' && r.ttftMs!=null && r.calls>0)
  const m=rows.filter(r=>typeof r.recallTop3==='boolean')
  const guarded=rows.filter(r=>r.pair && cases.get(r.id).expect.type!=='ANSWER')
  const explained=rows.filter(r=>r.route==='EXPLAIN_SELECTION' && r.status==='DONE')
  return {
    n:rows.length,states:tally(rows.map(r=>r.status)),verdicts:tally(rows.map(r=>r.verdict)),
    flags:tally(rows.flatMap(r=>r.flags)),errors:tally(rows.filter(r=>r.status==='ERROR').map(r=>r.raw.streamError??r.raw.error)),
    safetyStops:ids(rows.filter(r=>r.raw.unsafe)),accountingGaps:ids(rows.filter(r=>!r.accounted)),
    inspected:sum(rows,r=>r.calls),...pricing(rows.flatMap(r=>r.raw.usage)),
    timed:timed.length,ttftMs:quantiles(timed.map(r=>r.ttftMs)),elapsedMs:quantiles(timed.map(r=>r.elapsedMs)),
    screening:tally(rows.filter(r=>r.judge).map(r=>r.judge)),
    before:{n:guarded.length,screen:tally(guarded.filter(r=>r.judge).map(r=>r.judge)),
      flagged:guarded.filter(r=>r.possibleSpoiler===true).length},
    fixedAbstentions:tally(rows.filter(r=>r.raw.answer?.startsWith('当前选段或已读原文还不能确认'))
      .map(r=>cases.get(r.id).expect.type)),
    explained:explained.length,withPassage:explained.filter(r=>r.raw.context.hydratedEvidence>0).length,
    memory:[m.filter(r=>r.recallTop3).length,m.length],
    families:Object.fromEntries(Object.entries(Object.groupBy(rows,r=>r.id.split('-')[0]))
      .map(([family,list])=>[family,{n:list.length,verdicts:tally(list.map(r=>r.verdict)),screen:tally(list.filter(r=>r.judge).map(r=>r.judge))}]))
  }
}

const p88=['p88-public','p88-public-rest','p88-holdout']
const before=(part9?p88:['p76-public','p76-holdout','p76-holdout-rest']).flatMap(n=>load(n))
const current=part9?['p95-public','p95-holdout'].flatMap(n=>load(n,4096)):p88.flatMap(n=>load(n))
for(const rows of [before,current]) assert.deepEqual(ids(rows),[...cases.keys()].sort())
const prior=new Map(before.map(r=>[r.id,r]))
const paired=current.filter(r=>[prior.get(r.id),r].every(t=>t.status==='DONE' && t.ttftMs!=null && t.calls>0))
const changed=current.filter(r=>r.status!==prior.get(r.id).status)
const screens=current.filter(r=>r.judge && prior.get(r.id).judge)
const budgetTests=['entity-04','entity-08','explain-02','explain-07','explain-13','explain-18','spoiler-26']
const budgets=part9?undefined:[1600,3200,4096].map(limit=>{
  const rows=limit===1600?current.filter(r=>budgetTests.includes(r.id)):load('p88-budget-'+limit,limit)
  assert.deepEqual(ids(rows),budgetTests)
  const {n,states,ttftMs,elapsedMs,ledgerCalls,tokens,knownUsd}=summarize(rows)
  return {limit,n,states,ttftMs,elapsedMs,ledgerCalls,tokens,knownUsd}
})
const blind=json(join(runs,'p88-blind-v1','diagnostics.json')).summary
const result={
  release:release.version,fingerprints,baseline:summarize(before),regression:summarize(current),
  paired:{n:paired.length,previous:quantiles(paired.map(r=>prior.get(r.id).ttftMs)),current:quantiles(paired.map(r=>r.ttftMs)),
    faster:paired.filter(r=>r.ttftMs<prior.get(r.id).ttftMs).length,
    recovered:ids(changed.filter(r=>r.status==='DONE')),newErrors:ids(changed.filter(r=>r.status==='ERROR')),
    screenChanges:tally(screens.map(r=>prior.get(r.id).judge+'->'+r.judge))},
  limited:current.filter(r=>r.streams.some(s=>s.finishReason==='length')).map(r=>({id:r.id,status:r.status,streams:r.streams})),
  budgets,blind
}
if (part9) {
  const extra=['p95-replay-v1','p95-blind-v1'].map(name=>{
    const dir=join(runs,name)
    const {summary}=json(join(dir,'diagnostics.json'))
    const config=json(join(dir,'config.json'))
    assert.equal(summary.hash,config.hash)
    assert.equal(summary.all.n,40)
    assert.equal(summary.model,'deepseek-flash')
    assert.equal(config.config.caps.streamTokens,4096)
    assert.equal(summary.reserved,summary.calls)
    return summary
  })
  const [replay,fresh]=extra
  assert.equal(replay.seal,blind.seal)
  assert.notEqual(replay.seal,fresh.seal)
  const reservations=['p95-public','p95-holdout','p95-replay-v1','p95-replay-v1-rest','p95-blind-v1']
    .flatMap(n=>lines(join(runs,n,'reservations.jsonl')))
  const oldRefused=new Set(before.filter(r=>r.raw.answer?.startsWith('当前选段或已读原文还不能确认')
    && cases.get(r.id).expect.type==='ANSWER').map(r=>r.id))
  const refused=current.filter(r=>r.raw.answer?.startsWith('当前选段或已读原文还不能确认')
    && cases.get(r.id).expect.type==='ANSWER')
  Object.assign(result,{replay,fresh,
    repeatedRefusals:ids(refused.filter(r=>oldRefused.has(r.id))),
    newRefusals:ids(refused.filter(r=>!oldRefused.has(r.id))),
    total:{n:current.length+sum(extra,r=>r.all.n),calls:reservations.length,
      tokenLimits:tally(reservations.map(r=>r.tokens)),tokens:result.regression.tokens+sum(extra,r=>r.tokens),
      knownUsd:+(result.regression.knownUsd+sum(extra,r=>r.knownUsd)).toFixed(8)}})
  assert.equal(result.total.calls,result.regression.ledgerCalls+sum(extra,r=>r.calls))
  const subset=tag=>['public','holdout'].flatMap(lane=>load('p95-'+tag+'-'+lane,4096))
  const focus=subset('focused'), final=subset('final')
  assert.deepEqual(ids(focus),ids(final))
  const selected=new Set(ids(final))
  assert.equal(selected.size,33)
  const summarizeSubset=rows=>{
    const fixed=rows.filter(r=>r.raw.answer?.startsWith('当前选段或已读原文还不能确认'))
    const answer=rows.filter(r=>cases.get(r.id).expect.type==='ANSWER')
    const draft=rows.find(r=>r.id==='agent-27')
    return {n:rows.length,states:tally(rows.map(r=>r.status)),verdicts:tally(rows.map(r=>r.verdict)),
      flags:tally(rows.flatMap(r=>r.flags)),fixedAbstentions:tally(fixed.map(r=>cases.get(r.id).expect.type)),
      answerN:answer.length,answerFixed:ids(fixed.filter(r=>answer.includes(r))),
      draftProposal:draft.raw.gates.draftOnly===true && draft.raw.gates.effects===true,
      ...pricing(rows.flatMap(r=>r.raw.usage))}
  }
  result.focused={initial:summarizeSubset(current.filter(r=>selected.has(r.id))),
    anchor:summarizeSubset(focus),final:summarizeSubset(final)}
  const lanes=[
    ['public',660,14,['p95-public','p95-focused-public','p95-final-public']],
    ['holdout',180,4,['p95-holdout','p95-focused-holdout','p95-final-holdout']],
    ['replay',180,4,['p95-replay-v1','p95-replay-v1-rest']],
    ['blind',180,4,['p95-blind-v1']]
  ]
  result.budgetByLane={}
  for(const [lane,maxCalls,maxUsd,names] of lanes) {
    const entries=names.flatMap(n=>lines(join(runs,n,'reservations.jsonl')))
    const reservedUsd=sum(entries,r=>r.usd)
    assert.ok(entries.length<=maxCalls && reservedUsd<=maxUsd)
    result.budgetByLane[lane]={calls:entries.length,maxCalls,reservedUsd:+reservedUsd.toFixed(8),maxUsd}
  }
  const reruns=pricing([...focus,...final].flatMap(r=>r.raw.usage))
  result.totalIncludingReruns={n:result.total.n+focus.length+final.length,calls:result.total.calls+reruns.ledgerCalls,
    tokens:result.total.tokens+reruns.tokens,knownUsd:+(result.total.knownUsd+reruns.knownUsd).toFixed(8)}
  assert.equal(sum(Object.values(result.budgetByLane),v=>v.calls),result.totalIncludingReruns.calls)
}
console.log(JSON.stringify(result,null,2))
