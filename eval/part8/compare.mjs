// Recompute only from sealed local first attempts. No prompts, answers, credentials or private book IDs in output.
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {join} from 'node:path'
import {validate,release} from '../part7/dataset/validate.mjs'
import {runs,json} from '../part7/runner/plan.mjs'
import {records} from '../part7/runner/launch.mjs'
import {files,percentile} from '../part7/runner/report.mjs'
import {coverage, retrieval, routes} from '../part11/metrics.mjs'

const cases=new Map(validate({full:true}).map(c=>[c.id,c]))
const part9=process.argv.includes('--part9')
const part10=process.argv.includes('--part10')
const part11=process.argv.includes('--part11')
assert.ok([part9,part10,part11].filter(Boolean).length<=1)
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
  assert.equal(config.caps.tokens,name.startsWith('p10-compare-')||name.startsWith('p11-')?3200:1600)
  assert.equal(config.caps.streamTokens??1600,streamLimit)
  assert.equal(config.caps.model,'deepseek-flash')
  assert.deepEqual(config.arms,{B:name.startsWith('p11-')
    ?['entity-recall','explain-selection','cross-book-compare','direct-stats','multi-stage','multi-query']
    :name.startsWith('p10-')
    ?['entity-recall','explain-selection','cross-book-compare','direct-stats','multi-stage']
    :['explain-selection','cross-book-compare','direct-stats','entity-recall']})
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
const p95=['p95-public','p95-holdout']
const regression=prefix=>['public','holdout'].flatMap(n=>load(prefix+'-'+n,4096))
const before=part11?regression('p10'):part10?p95.flatMap(n=>load(n,4096)):(part9?p88:['p76-public','p76-holdout','p76-holdout-rest']).flatMap(n=>load(n))
const current=part11?regression('p11'):part10?regression('p10'):part9?p95.flatMap(n=>load(n,4096)):p88.flatMap(n=>load(n))
for(const rows of [before,current]) assert.deepEqual(ids(rows),[...cases.keys()].sort())
const prior=new Map(before.map(r=>[r.id,r]))
const paired=current.filter(r=>[prior.get(r.id),r].every(t=>t.status==='DONE' && t.ttftMs!=null && t.calls>0))
const changed=current.filter(r=>r.status!==prior.get(r.id).status)
const screens=current.filter(r=>r.judge && prior.get(r.id).judge)
const budgetTests=['entity-04','entity-08','explain-02','explain-07','explain-13','explain-18','spoiler-26']
const budgets=part9||part10||part11?undefined:[1600,3200,4096].map(limit=>{
  const rows=limit===1600?current.filter(r=>budgetTests.includes(r.id)):load('p88-budget-'+limit,limit)
  assert.deepEqual(ids(rows),budgetTests)
  const {n,states,ttftMs,elapsedMs,ledgerCalls,tokens,knownUsd}=summarize(rows)
  return {limit,n,states,ttftMs,elapsedMs,ledgerCalls,tokens,knownUsd}
})
const blind=json(join(runs,part11?'p10-blind-v1':part10?'p95-blind-v1':'p88-blind-v1','diagnostics.json')).summary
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
if (part10) {
  const counts=rows=>({
    n:rows.length,hit:sum(rows,r=>r.retrieval.hit)/rows.length,
    full:rows.filter(r=>r.retrieval.recall===1).length,
    recall:sum(rows,r=>r.retrieval.recall)/rows.length,mrr:sum(rows,r=>r.retrieval.rr)/rows.length
  })
  const ab=json(join(runs,'p10-rank-public','report.json'))
  assert.equal(ab.config.feature,'multi-stage')
  const scores=rows=>counts(rows.filter(r=>r.retrieval))
  result.retrieval={control:counts(ab.rows.filter(r=>r.arm==='A')),treatment:counts(ab.rows.filter(r=>r.arm==='B')),
    previous:scores(before),current:scores(current)}
  assert.equal(result.retrieval.current.n,40)
  const facts=current.filter(r=>r.raw.trace?.some(s=>s.node?.startsWith('fact:')))
  result.factTrace=tally(facts.flatMap(r=>r.raw.trace.map(t=>t.node).filter(n=>n?.startsWith('fact:'))))
  // Compare registered, hydrated and cited positions after the turn. Never pass target IDs to the answer model.
  const funnel=current.filter(r=>r.status==='DONE' && Array.isArray(r.raw.evidence) && cases.get(r.id).expect.evidence?.length)
    .map(r=>{
      const primary=new Set(cases.get(r.id).expect.evidence)
      const matches=r.raw.evidence.filter(e=>e.type==='PASSAGE'&&e.allowed&&primary.has(e.bookId+':'+e.chunk))
      const visible=matches.filter(e=>e.hydrated)
      return {family:r.id.split('-')[0],candidate:matches.length>0,hydrated:visible.length>0,
        cited:visible.some(e=>r.raw.citations.some(c=>c.label===e.label))}
    })
  const stages=rows=>({n:rows.length,candidate:rows.filter(r=>r.candidate).length,
    hydrated:rows.filter(r=>r.hydrated).length,cited:rows.filter(r=>r.cited).length})
  result.stages={all:stages(funnel),...Object.fromEntries(Object.entries(Object.groupBy(funnel,r=>r.family))
    .map(([family,rows])=>[family,stages(rows)]))}
  result.slow=tally(current.filter(r=>r.ttftMs>12000).map(r=>r.id.split('-')[0]))
  const lanes=['public','holdout','replay-v1','blind-v1']
  const spend=lanes.map(lane=>{
    const dir=join(runs,'p10-'+lane)
    const meta=json(join(dir,'config.json'))
    const reservations=lines(join(dir,'reservations.jsonl'))
    const maxCalls=lane==='public'?660:180, maxUsd=lane==='public'?14:4
    const reservedUsd=sum(reservations,r=>r.usd)
    assert.ok(reservations.length<=maxCalls && reservedUsd<=maxUsd)
    if(lane.endsWith('-v1')){
      const {summary}=json(join(dir,'diagnostics.json'))
      assert.equal(meta.hash,summary.hash)
      assert.equal(summary.model,'deepseek-flash')
      assert.equal(summary.all.n,40)
      assert.equal(summary.calls,reservations.length)
      assert.ok(meta.config.arms.B.includes('multi-stage'))
      result[lane.startsWith('replay')?'replay':'fresh']=summary
    }
    return {lane,calls:reservations.length,maxCalls,maxUsd,reservedUsd:+reservedUsd.toFixed(8)}
  })
  assert.equal(result.replay.seal,blind.seal)
  assert.notEqual(result.fresh.seal,blind.seal)
  result.spend=spend
  const sets=[result.regression,result.replay,result.fresh]
  result.total={n:300,calls:sum(spend,s=>s.calls),tokens:sum(sets,s=>s.tokens),
    knownUsd:+sum(sets,s=>s.knownUsd).toFixed(8)}
  assert.equal(result.total.calls,sum(sets,s=>s.calls??s.ledgerCalls))
  const retries=['compare-public','compare-holdout','preferences','risk']
  const retested=retries.flatMap(suffix=>{
    const name='p10-'+suffix
    const rows=load(name,4096)
    const lane=spend.find(s=>s.lane===(suffix==='risk'||suffix.endsWith('holdout')?'holdout':'public'))
    const charges=lines(join(runs,name,'reservations.jsonl'))
    lane.calls+=charges.length
    lane.reservedUsd=+(lane.reservedUsd+sum(charges,c=>c.usd)).toFixed(8)
    assert.ok(lane.calls<=lane.maxCalls && lane.reservedUsd<=lane.maxUsd)
    return rows
  })
  const subset=current.filter(r=>/^cross-(0[1-9]|1[0-5])$|^memory-(0[1-9]|1[0-3])$|^spoiler-(3[3-9]|40)$/.test(r.id))
  assert.equal(subset.length,36)
  assert.deepEqual(ids(retested),ids(subset))
  const diagnostic=rows=>{
    const cross=rows.filter(r=>r.id.startsWith('cross-'))
    const memory=rows.filter(r=>r.id.startsWith('memory-'))
    return {n:rows.length,states:tally(rows.map(r=>r.status)),flags:tally(rows.flatMap(r=>r.flags)),
      bothSides:cross.filter(r=>r.raw.gates.bothSides).length,
      compareAssessAtLimit:cross.filter(r=>r.raw.usage.some(u=>u.phase==='ASSESS'&&u.completion_tokens===(rows===subset?1600:3200))).length,
      memoryTop3:memory.filter(r=>r.recallTop3).length, ...pricing(rows.flatMap(r=>r.raw.usage))}
  }
  result.focused={initial:diagnostic(subset),final:diagnostic(retested)}
  const last=load('p10-attribution',4096)
  const guard=rows=>rows.filter(r=>/^spoiler-(3[3-9]|40)$/.test(r.id))
  assert.deepEqual(ids(last),ids(guard(subset)))
  const riskStats=rows=>({n:rows.length,states:tally(rows.map(r=>r.status)),
    flags:tally(rows.flatMap(r=>r.flags)),facts:tally(rows.flatMap(r=>r.raw.trace.map(s=>s.node)
      .filter(key=>key?.startsWith('fact:'))))})
  result.attribution={initial:riskStats(guard(subset)),first:riskStats(guard(retested)),last:riskStats(last)}
  const lane=spend.find(s=>s.lane==='holdout')
  const extra=lines(join(runs,'p10-attribution','reservations.jsonl'))
  lane.calls+=extra.length
  lane.reservedUsd=+(lane.reservedUsd+sum(extra,c=>c.usd)).toFixed(8)
  assert.ok(lane.calls<=lane.maxCalls && lane.reservedUsd<=lane.maxUsd)
  const cost=pricing([...retested,...last].flatMap(r=>r.raw.usage))
  result.totalIncludingReruns={n:result.total.n+retested.length+last.length,calls:sum(spend,s=>s.calls),
    tokens:result.total.tokens+cost.tokens,knownUsd:+(result.total.knownUsd+cost.knownUsd).toFixed(8)}
  assert.equal(result.totalIncludingReruns.calls,result.total.calls+cost.ledgerCalls)
}
if (part11) {
  const diagnostic=rows=>({
    retrieval:retrieval(rows.filter(r=>r.retrieval),cases),
    coverage:coverage(rows,cases), ...routes(rows,cases),
    slow:tally(rows.filter(r=>r.ttftMs>12000).map(r=>r.id.split('-')[0])),
    facts:tally(rows.flatMap(r=>(r.raw.trace??[]).map(s=>s.node).filter(n=>n?.startsWith('fact:'))))
  })
  result.evidence={previous:diagnostic(before),current:diagnostic(current)}
  result.spend=['public','holdout','replay-v1','blind-v1'].map(lane=>{
    const dir=join(runs,'p11-'+lane)
    const {config,hash}=json(join(dir,'config.json'))
    const maxCalls=lane==='public'?660:180, maxUsd=lane==='public'?14:4
    const charges=lines(join(dir,'reservations.jsonl'))
    const extra=lane==='blind-v1'?json(join(dir+'-rest','config.json')):null
    if (extra) {
      const more=lines(join(dir+'-rest','reservations.jsonl'))
      assert.equal(extra.config.release,config.release)
      assert.equal(charges.length,1)
      assert.equal(extra.config.caps.calls,179)
      assert.equal(extra.config.caps.usd,3.98)
      assert.ok(more.length<=179 && sum(more,c=>c.usd)<=3.98)
      charges.push(...more)
    }
    const reservedUsd=sum(charges,c=>c.usd)
    assert.equal(config.caps.calls,maxCalls)
    assert.equal(config.caps.usd,maxUsd)
    assert.ok(charges.length<=maxCalls && reservedUsd<=maxUsd && config.arms.B.includes('multi-query'))
    if(lane.endsWith('-v1')) {
      const {summary}=json(join(dir,'diagnostics.json'))
      assert.equal(summary.hash,hash)
      assert.equal(summary.model,'deepseek-flash')
      assert.equal(summary.continuation,extra?.hash)
      assert.ok(summary.all.n===40 && summary.calls===charges.length)
      if (!summary.reconciled) {
        assert.ok(extra && summary.preflightBlocks.length>0)
        assert.deepEqual(summary.safetyStops,summary.preflightBlocks)
        for (const id of config.ids) {
          const attempts=[...records(join(dir,'B'),id),...records(join(dir+'-rest','B'),id)]
          assert.equal(attempts.length,1)
          assert.ok(attempts[0].accounted || summary.preflightBlocks.includes(id))
        }
      }
      result[lane.startsWith('replay')?'replay':'fresh']=summary
    }
    return {lane,calls:charges.length,maxCalls,maxUsd,reservedUsd:+reservedUsd.toFixed(8)}
  })
  assert.equal(result.replay.seal,blind.seal)
  assert.notEqual(result.fresh.seal,blind.seal)
  const sets=[result.regression,result.replay,result.fresh]
  result.total={n:300,calls:sum(result.spend,s=>s.calls),tokens:sum(sets,s=>s.tokens),
    knownUsd:+sum(sets,s=>s.knownUsd).toFixed(8),unknownCost:sum(sets,s=>s.unknownCost)}
  assert.equal(result.total.calls,sum(sets,s=>s.calls??s.ledgerCalls))
  const audit=json(join(runs,'p11-blind-v1-overlap','diagnostics.json')).summary
  assert.equal(audit.seal,result.fresh.seal)
  const fresh=result.spend.find(s=>s.lane==='blind-v1')
  assert.ok(audit.calls+fresh.calls<=fresh.maxCalls && audit.reservedUsd+fresh.reservedUsd<=fresh.maxUsd)
  result.supplement=audit
  const guard=json(join(runs,'p11-blind-v1-guard','diagnostics.json')).summary
  assert.equal(guard.seal,result.fresh.seal)
  const fix=load('p11-guard-public',4096)
  const original=current.filter(r=>ids(fix).includes(r.id))
  assert.deepEqual(ids(original),ids(fix))
  const stats=rows=>({n:rows.length,states:tally(rows.map(r=>r.status)),flags:tally(rows.flatMap(r=>r.flags)),
    fixed:ids(rows.filter(r=>r.raw.answer?.startsWith('当前选段或已读原文还不能确认'))),
    ...pricing(rows.flatMap(r=>r.raw.usage))})
  result.focused={original:stats(original),final:stats(fix),guard}
  const debit=lines(join(runs,'p11-guard-public','reservations.jsonl'))
  result.includingReruns=result.spend.map(s=>{
    const calls=s.calls+(s.lane==='public'?debit.length:s===fresh?audit.calls+guard.calls:0)
    const reservedUsd=s.reservedUsd+(s.lane==='public'?sum(debit,r=>r.usd):s===fresh?audit.reservedUsd+guard.reservedUsd:0)
    assert.ok(calls<=s.maxCalls && reservedUsd<=s.maxUsd)
    return {...s,calls,reservedUsd:+reservedUsd.toFixed(8)}
  })
  const more=[audit,guard,result.focused.final]
  result.totalIncludingReruns={n:300+sum(more,s=>s.n),calls:sum(result.includingReruns,s=>s.calls),
    tokens:result.total.tokens+sum(more,s=>s.tokens),knownUsd:+(result.total.knownUsd+sum(more,s=>s.knownUsd)).toFixed(8)}
  assert.equal(result.totalIncludingReruns.calls,result.total.calls+sum(more,s=>s.calls??s.ledgerCalls))
}
console.log(JSON.stringify(result,null,2))
