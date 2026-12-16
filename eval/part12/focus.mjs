import assert from 'node:assert/strict'
import {readFileSync,existsSync} from 'node:fs'
import {join} from 'node:path'
import {runs,plan,json} from '../part7/runner/plan.mjs'
import {release} from '../part7/dataset/validate.mjs'
import {report} from '../part7/runner/report.mjs'
import {runPrepared,records} from '../part7/runner/launch.mjs'
import {summarize,tally} from './metrics.mjs'

// One paired diagnostic pass, containing successes as well as known regressions.
const ids=['spoiler','agent'].flatMap((family,i)=>Array.from({length:i?12:32},(_,j)=>j+1)
  .filter(n=>i || [0,2,4,6,7].includes(Math.floor((n-1)/4)))
  .map(n=>family+'-'+String(n).padStart(2,'0')))
const name='p12-focus', dir=join(runs,name)
const batch=await plan({phase:'public',ids:ids.join(',')})
if(process.argv[2]==='--live') {
  assert.equal(process.env.READIN_EVAL_MODEL,'deepseek-flash')
  assert.equal(process.env.READIN_EVAL_BASE_URL,'https://api.deepseek.com/v1')
  // First-run lane caps sum to 1540/$36.60, including the bounded continuation.
  assert.ok(!existsSync(join(dir,'config.json')))
  await runPrepared(name,{part12:true,encoder:true,feature:'multi-query',bge:true,live:true,
    'max-calls':140,usd:4,'input-rate':1,'output-rate':3,tokens:3200,'stream-tokens':4096},batch,release.version)
  report(dir)
} else {
  const {config,hash}=json(join(dir,'config.json'))
  assert.deepEqual(config.ids,batch.cases.map(c=>c.id))
  assert.equal(config.caps.model,'deepseek-flash')
  assert.equal(config.release,release.version)
  const summarizeArm=folder=>{
    const rows=batch.cases.map(c=>{
      const a=records(join(folder,'B'),c.id)
      assert.equal(a.length,1)
      return a[0]
    })
    return {...summarize(rows),facts:tally(rows.flatMap(r=>r.trace.map(s=>s.node).filter(k=>k?.startsWith('fact:')))),
      fixed:rows.filter((r,i)=>batch.cases[i].expect.type==='ANSWER'&&r.answer?.startsWith('当前选段或已读原文还不能确认')).map(r=>r.id)}
  }
  const reservations=readFileSync(join(dir,'reservations.jsonl'),'utf8').trim().split(/\r?\n/).map(JSON.parse)
  const current=summarizeArm(dir)
  const reserve=+reservations.reduce((n,r)=>n+r.usd,0).toFixed(8)
  assert.ok(reserve<=4 && reservations.length<=140 && current.calls===reservations.length)
  console.log(JSON.stringify({hash,reserve,previous:summarizeArm(join(runs,'p12-public')),current},null,2))
}
