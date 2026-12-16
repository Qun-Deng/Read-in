import assert from 'node:assert/strict'
import {existsSync} from 'node:fs'
import {join} from 'node:path'
import {validate,release} from '../part7/dataset/validate.mjs'
import {runs,json} from '../part7/runner/plan.mjs'
import {percentile} from '../part7/runner/report.mjs'
import {retrieval} from './metrics.mjs'

const cases=new Map(validate({full:true}).filter(c=>c.expect.type==='RETRIEVE').map(c=>[c.id,c]))
assert.equal(cases.size,40)
const results={}
let base
for (const feature of ['multi-query','child-windows','cross-encoder','child-encoder']) {
  const dir=join(runs,'p11-'+feature+(feature==='cross-encoder'?'-v2':''))
  assert.ok(!existsSync(join(dir,'running')))
  const {config,hash,rows}=json(join(dir,'report.json'))
  assert.equal(config.mode,'offline')
  assert.equal(config.fixture,'full')
  assert.equal(config.index,'bge-f03589c')
  assert.equal(config.release,release.version)
  assert.equal(config.feature,feature)
  assert.deepEqual(config.ids,[...cases.keys()])
  for (const arm of Object.keys(config.arms)) {
    const group=rows.filter(r=>r.arm===arm)
    const name=arm==='A'?'multi-stage':feature
    assert.ok(group.length===40 && group.every(r=>r.attempts===1 && r.calls===0
      && r.flags.every(f=>f==='allGoldAt5') && ['PASS','FAIL'].includes(r.verdict)))
    if (name==='multi-stage') base=new Map(group.map(r=>[r.id,r.retrieval.recall]))
    const delta=r=>r.retrieval.recall-base.get(r.id)
    results[name]={hash,flags:config.arms[arm],...retrieval(group,cases),
      improved:group.filter(r=>delta(r)>0).map(r=>r.id),worse:group.filter(r=>delta(r)<0).map(r=>r.id),
      elapsedMs:[.5,.95].map(p=>percentile(group.map(r=>r.elapsedMs),p))}
  }
}
console.log(JSON.stringify(results,null,2))
