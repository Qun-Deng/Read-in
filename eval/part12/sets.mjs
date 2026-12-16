import assert from 'node:assert/strict'
import {join} from 'node:path'
import {readFileSync} from 'node:fs'
import {home,manifest,readers,sha,verify} from '../part7/corpus.mjs'
import {plan,json} from '../part7/runner/plan.mjs'
import {release} from '../part7/dataset/validate.mjs'

export const historical={
  p88:'4f59f46144e32023dd117d5410021dbddbcb76bfd3f7790e738373bdaecf7441',
  p95:'d78da1aed5ae03b97143a3b6f9bef170d7acacf763d1555da1809f8c9103c78a',
  p10:'4764f93d6199ea20fa19f74a1346da15550369246c1e51d5a71e259c4daa59bc'
}

export function sealed(lane) {
  const file=historical[lane]?lane+'-blind-v1':'p12-'+lane
  const bytes=readFileSync(join(home,file+'.json'))
  const hash=historical[lane]??json(new URL('seals.json',import.meta.url))[lane]
  assert.equal(sha(bytes),hash)
  return {...JSON.parse(bytes),hash}
}

export function compound(rows) {
  const cases=[]
  for(const group of Object.values(Object.groupBy(rows.filter(c=>c.expect.evidence.length===1),c=>c.books[0]))) {
    const pairs=group.flatMap((a,i)=>group.slice(i+1).map(b=>[a,b]))
    for (const [a,b] of pairs.sort(([a,b],[c,d])=>sha(a.id+b.id).localeCompare(sha(c.id+d.id))).slice(0,5)) {
      assert.ok(a.scope===b.scope && a.position==='profile' && b.position==='profile' && a.account===b.account)
      const input={question:[a,b].map(c=>c.input.question.replace(/[。？?]$/,'')+'？').join('')}
      cases.push({...a,id:'compound-'+String(cases.length+1).padStart(2,'0'),input,
        expect:{...a.expect,evidence:[...a.expect.evidence,...b.expect.evidence],required:[]}})
    }
  }
  assert.equal(cases.length,40)
  return cases
}

export async function dataset(lane) {
  if (lane==='public'||lane==='holdout') {
    const batch=await plan({phase:lane,...(lane==='holdout'?{'unlock-holdout':release.version}:{})})
    return {batch,version:release.version}
  }
  if (lane==='compound') {
    const src=await plan({phase:'all',family:'retrieval','unlock-holdout':release.version})
    const cases=compound(src.cases)
    return {batch:{...src,cases},version:sha(JSON.stringify(cases))}
  }
  const books={}
  for (const b of manifest.books) {
    verify(b,readFileSync(join(home,b.id+'.epub')))
    books[b.id]={hash:b.sha256,positions:{}}
  }
  const {cases,refs,hash}=sealed(lane)
  return {batch:{cases,refs,books,readers,contracts:{},fixture:'full',auditOverlap:true},version:hash}
}
