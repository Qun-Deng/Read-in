import assert from 'node:assert/strict'
import { join } from 'node:path'
import { runs, json, safeName } from '../runner/plan.mjs'
import { release } from '../dataset/validate.mjs'

export const arms=['LEXICAL','LEXICAL_BIGRAM','VECTOR','TRGM','PHRASE','BIGRAM']
export function aggregate(rows) {
  assert.ok(rows.length)
  const result={}
  for(const arm of arms) {
    let hits=0,recall=0,rr=0,complete=0
    for(const r of rows) {
      const m=r.ablation[arm]
      assert.ok(m && m.ranks.length<=5 && new Set(m.ranks).size===m.ranks.length)
      hits+=m.hit
      recall+=m.recall
      rr+=m.rr
      complete+=Number(m.complete)
    }
    result[arm]={n:rows.length,hits,hit5:hits/rows.length,recall5:recall/rows.length,mrr5:rr/rows.length,complete}
  }
  return result
}

export function compare(names) {
  const seen=new Set()
  const groups={}
  const rows=[]
  for (const name of names) {
    const {config,rows:sample}=json(join(runs,safeName(name),'report.json'))
    assert.ok(config.ablate && config.release===release.version && config.index==='bge-f03589c')
    assert.equal(sample.length,config.ids.length)
    for (const r of sample) {
      assert.ok(r.status==='DONE' && r.id.startsWith('retrieval-') && !seen.has(r.id))
      assert.deepEqual(r.retrieval.ranks,r.ablation.PHRASE.ranks)
      seen.add(r.id)
    }
    groups[name]=aggregate(sample)
    rows.push(...sample)
  }
  if(names.length>1) assert.equal(seen.size,release.counts.retrieval)
  const changes={}
  for(const [a,b] of [['LEXICAL','LEXICAL_BIGRAM'],['LEXICAL','PHRASE'],['VECTOR','PHRASE'],['PHRASE','BIGRAM']]){
    const delta=r=>r.ablation[b].recall-r.ablation[a].recall
    changes[a+' -> '+b]={better:rows.filter(r=>delta(r)>0).length,worse:rows.filter(r=>delta(r)<0).length,
      tied:rows.filter(r=>delta(r)===0).length}
  }
  return {groups,total:aggregate(rows),changes}
}
if (process.argv[1]?.endsWith('ablation.mjs')) {
  const names=process.argv.slice(2)
  assert.ok(names.length)
  const data=compare(names)
  for (const [label,group] of Object.entries({...data.groups,all:data.total})) {
    console.log(label,'N Hit@5 Recall@5 MRR@5 complete')
    for (const [name,r] of Object.entries(group)) console.log(name,r.n,r.hit5.toFixed(4),r.recall5.toFixed(4),r.mrr5.toFixed(4),r.complete)
  }
  console.log(data.changes)
}
