import assert from 'node:assert/strict'
import {join} from 'node:path'
import {existsSync} from 'node:fs'
import {runPrepared} from '../part7/runner/launch.mjs'
import {report} from '../part7/runner/report.mjs'
import {runs} from '../part7/runner/plan.mjs'
import {dataset} from './sets.mjs'

// Fixed disjoint caps survive interruptions. The remaining 460 calls/$8.40 are not automatically spent.
const lanes={public:[180,540,13],holdout:[40,180,4],p88:[40,150,3.7],p95:[40,150,3.7],
  p10:[40,150,3.7],compound:[40,0,0],hard:[40,170,3.5],fresh:[60,200,5]}
const [lane,...flags]=process.argv.slice(2)
assert.ok(Object.hasOwn(lanes,lane))
const [n,calls,usd]=lanes[lane]
const live=calls>0
assert.deepEqual(flags,live?['--live']:[])
if (live) {
  assert.equal(process.env.READIN_EVAL_MODEL,'deepseek-flash')
  assert.equal(process.env.READIN_EVAL_BASE_URL,'https://api.deepseek.com/v1')
}
const {batch,version}=await dataset(lane)
assert.equal(batch.cases.length,n)
const name='p12-'+lane,dir=join(runs,name)
const options={part12:true,encoder:true,feature:'multi-query',bge:true,live,
  'max-calls':calls,usd,'input-rate':1,'output-rate':3,tokens:3200,'stream-tokens':4096,
  resume:existsSync(join(dir,'config.json'))}
await runPrepared(name,options,batch,version)
if (['public','holdout'].includes(lane)) report(dir)
