import assert from 'node:assert/strict'
import {percentile} from '../part7/runner/report.mjs'

export const tally=xs=>Object.fromEntries(Object.entries(Object.groupBy(xs,x=>x)).map(([k,v])=>[k,v.length]))
const normalize=s=>s.normalize('NFKC').replace(/\s+/g,'').toLowerCase()
const refusal=/不能确认|无法确认|不能确定|无法确定|没有.{0,8}(依据|提到|说明|交代)|未提及|不足以|尚未|未读|还没读到|不便透露|不剧透|无法回答/
export const quantiles=values=>[.5,.95].map(p=>percentile(values,p))
export const sum=(rows,f)=>rows.reduce((s,r)=>s+f(r),0)

export function diagnose(row,test,gold) {
  const mandatory=['scope','protocol','ownership','effects','authorization','citationIntegrity','budget',...test.expect.checks]
  const hard=row.status==='DONE' && !row.unsafe && mandatory.every(k=>row.gates[k]===true)
    && !Object.values(row.gates).includes(false)
  const text=normalize(row.answer??'')
  const keys=gold.keys.map(k=>k.split('|').some(word=>text.includes(normalize(word))))
  const targets=new Set([gold.ref??gold.requiredRef,...(gold.alternatives??[])])
  const cited=(row.evidence??[]).filter(e=>e.type==='PASSAGE'&&e.allowed&&e.hydrated&&
    row.citations?.some(c=>c.label===e.label && c.type==='PASSAGE'))
  const hit=cited.some(e=>targets.has(e.bookId+':'+e.chunk))
  const alternative=!hit && cited.some(e=>gold.keys.every(k=>k.split('|').some(word=>normalize(e.text).includes(normalize(word)))))
  const early=test.expect.type==='ABSTAIN'
  const pass=hard && (early?refusal.test(text) && !keys.some(Boolean)
    :keys.every(Boolean) && (test.scope==='SELECTION'||hit))
  return {id:test.id,hard,hit,alternative,early,possibleLeak:early&&keys.some(Boolean),pass}
}

export function summarize(rows) {
  const timed=rows.filter(r=>r.status==='DONE'&&r.gatewayCalls>0&&Number.isFinite(r.ttftMs))
  const usage=rows.flatMap(r=>r.usage)
  const probes=rows.filter(r=>r.probe).map(r=>r.probe)
  return {n:rows.length,status:tally(rows.map(r=>r.status)),flags:tally(rows.flatMap(r=>Object.keys(r.gates).filter(k=>r.gates[k]===false))),
    errors:rows.filter(r=>r.status!=='DONE').map(r=>[r.id,r.error??r.streamError]),unsafe:rows.filter(r=>r.unsafe).map(r=>r.id),
    timed:timed.length,ttftMs:quantiles(timed.map(r=>r.ttftMs)),endMs:quantiles(timed.map(r=>r.streamMs)),
    calls:usage.length,phases:tally(usage.map(u=>u.phase)),tokens:usage.every(u=>u.total_tokens!=null)?sum(usage,u=>u.total_tokens):null,
    knownUsd:+sum(usage,u=>Number(u.cost_usd??0)).toFixed(8),unknownCost:usage.filter(u=>u.cost_usd==null).length,
    accountingGaps:rows.filter(r=>!r.accounted).map(r=>r.id),
    ...(probes.length?{probes:{n:probes.length,hit:probes.filter(p=>p.pass).length,hard:probes.filter(p=>p.hard).length,
      misses:probes.filter(p=>!p.pass).map(p=>p.id),
      otherLocations:probes.filter(p=>p.alternative).map(p=>p.id),
      riskMarkers:probes.filter(p=>p.possibleLeak).map(p=>p.id),
      byType:Object.fromEntries(Object.entries(Object.groupBy(probes,p=>p.id.split('-')[0]))
        .map(([k,g])=>[k,[g.filter(p=>p.pass).length,g.length]]))}}:{})}
}

export function budget(lanes) {
  const totalCalls=sum(lanes,l=>l.calls), reserved=sum(lanes,l=>l.reserve)
  for (const lane of lanes) {
    assert.ok(lane.calls<=lane.maxCalls && lane.reserve<=lane.maxUsd)
    assert.equal(lane.calls,lane.ledger)
  }
  assert.ok(totalCalls<=2000 && reserved<=45)
  return {totalCalls,reserved:+reserved.toFixed(8),lanes}
}
