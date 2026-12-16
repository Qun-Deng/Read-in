// Stress only. Recombining existing single-evidence prompts does not create a new blind set.
import assert from 'node:assert/strict'
import {join} from 'node:path'
import {plan,runs,json} from '../part7/runner/plan.mjs'
import {runPrepared,records} from '../part7/runner/launch.mjs'
import {sha} from '../part7/corpus.mjs'
import {retrieval} from './metrics.mjs'

const source=await plan({phase:'public',family:'retrieval'})
const cases=[]
for (const group of Object.values(Object.groupBy(source.cases,c=>c.books[0]))) {
  const single=group.filter(c=>c.expect.evidence.length===1)
  for(let i=0;i<2;i++) {
    const a=single[i],b=single[single.length-1-i]
    assert.ok(a.account===b.account && a.position==='profile' && a.position===b.position && a.scope===b.scope)
    const parts=[a,b].map(c=>c.input.question.replace(/[？?。]$/,''))
    const evidence=[...a.expect.evidence,...b.expect.evidence]
    assert.equal(new Set(evidence).size,2)
    cases.push({...a,id:'compound-'+String(cases.length+1).padStart(2,'0'),
      input:{question:parts.join('？')+'？'},expect:{...a.expect,evidence,required:[]}})
  }
}
assert.equal(cases.length,12)
const name='p11-compound-v2',dir=join(runs,name),version=name+':'+sha(JSON.stringify(cases))
if (process.argv[2]==='run') {
  await runPrepared(name,{bge:true,arms:'AB',feature:'multi-query'}, {...source,cases},version)
}
const {config,hash}=json(join(dir,'config.json'))
assert.equal(config.release,version)
assert.equal(config.mode,'offline')
assert.deepEqual(config.ids,cases.map(c=>c.id))
const result={version,hash}
for(const arm of ['A','B']) {
  const rows=cases.map(c=>{
    const history=records(join(dir,arm),c.id)
    assert.equal(history.length,1)
    const [row]=history
    assert.ok(!row.unsafe && row.gates.scope && row.gatewayCalls===0)
    return row
  })
  result[arm]=retrieval(rows,new Map(cases.map(c=>[c.id,c])))
}
console.log(JSON.stringify(result,null,2))
