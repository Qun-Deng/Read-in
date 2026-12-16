import assert from 'node:assert/strict'
import {percentile} from '../part7/runner/report.mjs'

// Positions diagnose the pipeline, not whether a different passage also supports an answer.
export function coverage(rows, cases) {
  const included=rows.filter(r=>r.status==='DONE' && Array.isArray(r.raw.evidence)
    && cases.get(r.id).expect.evidence?.length && !r.retrieval)
  const stages=['registered','hydrated','cited']
  const samples=included.map(r=>{
    const gold=new Set(cases.get(r.id).expect.evidence)
    const labels=new Set(r.raw.citations.map(c=>c.label))
    const positions=Object.fromEntries(stages.map(k=>[k,new Set()]))
    for (const item of r.raw.evidence) {
      const key=item.bookId+':'+item.chunk
      if (!item.allowed || item.type!=='PASSAGE'|| !gold.has(key)) continue
      positions.registered.add(key)
      if (!item.hydrated) continue
      positions.hydrated.add(key)
      if (labels.has(item.label)) positions.cited.add(key)
    }
    return {family:r.id.split('-')[0],positions,size:gold.size}
  })
  const counts=group=>({n:group.length,...Object.fromEntries(stages.map(k=>[k,{
    any:group.filter(s=>s.positions[k].size>0).length,
    full:group.filter(s=>s.positions[k].size===s.size).length
  }]))})
  return {all:counts(samples),...Object.fromEntries(Object.entries(Object.groupBy(samples,s=>s.family))
    .map(([k,g])=>[k,counts(g)]))}
}

export function retrieval(rows, cases) {
  assert.ok(rows.length>0 && new Set(rows.map(r=>r.id)).size===rows.length)
  for(const row of rows) {
    assert.ok(row.status==='DONE' && row.retrieval && !row.unsafe, row.id)
    assert.ok(cases.get(row.id).expect.evidence.length)
  }
  const count=g=>({n:g.length,full:g.filter(r=>r.retrieval.recall===1).length})
  const mean=k=>rows.reduce((s,r)=>s+r.retrieval[k],0)/rows.length
  const multi=r=>cases.get(r.id).expect.evidence.length>1
  return {...count(rows),single:count(rows.filter(r=>!multi(r))),multi:count(rows.filter(multi)),
    hit:mean('hit'),recall:mean('recall'),mrr:mean('rr')}
}

export function routes(rows, cases) {
  const memory=rows.filter(r=>cases.get(r.id).expect.type==='RECALL')
  const cross=rows.filter(r=>cases.get(r.id).expect.type==='COMPARE')
  const total=key=>memory.reduce((n,r)=>n+(r[key]??0),0)
  return {
    preference:{n:memory.length,top3:memory.filter(r=>r.recallTop3).length,
      direct:memory.filter(r=>r.route==='MEMORY_RECALL').length,
      calls:total('calls'),tools:total('toolCalls'),decisions:total('decisionRounds'),
      ttftMs:[.5,.95].map(p=>percentile(memory.filter(r=>r.status==='DONE').map(r=>r.ttftMs),p))},
    comparison:{attempted:cross.length,bothSides:cross.filter(r=>r.raw.gates.bothSides===true).length,
      assessmentLimit:cross.filter(r=>r.raw.trace.some(s=>s.node==='compare:ASSESS_LIMIT')).length,
      ...coverage(cross,cases).all}
  }
}
