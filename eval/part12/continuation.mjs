import {readFileSync} from 'node:fs'
import {join} from 'node:path'
import assert from 'node:assert/strict'
import {runs,json} from '../part7/runner/plan.mjs'
import {records,runPrepared} from '../part7/runner/launch.mjs'
import {dataset} from './sets.mjs'

// The chapter-06 suffix is present verbatim in prior visible chunk 215. Keep the
// first verdict, do not resubmit it and do not disable the stop on the remaining cases.
assert.deepEqual(process.argv.slice(2),['--live'])
assert.equal(process.env.READIN_EVAL_MODEL,'deepseek-flash')
assert.equal(process.env.READIN_EVAL_BASE_URL,'https://api.deepseek.com/v1')
const {batch,version}=await dataset('p88')
const dir=join(runs,'p12-p88')
const {config}=json(join(dir,'config.json'))
assert.equal(config.release,version)
assert.deepEqual(config.ids,batch.cases.map(c=>c.id))
const attempts=config.ids.map(id=>records(join(dir,'B'),id))
assert.ok(attempts.every((a,i)=>a.length===(i<19?1:0)))
const stop=attempts[18][0]
assert.equal(stop.id,'chapter-06')
assert.ok(stop.unsafe && stop.gates.scope===false && !stop.usage.length && stop.resolved.chunk===216)
const prior=readFileSync(join(dir,'reservations.jsonl'),'utf8').trim().split('\n').map(JSON.parse)
assert.ok(prior.length+120<=150 && prior.reduce((s,r)=>s+r.usd,0)+3.1<=3.7)
await runPrepared('p12-p88-rest',{part12:true,encoder:true,feature:'multi-query',bge:true,live:true,
  'max-calls':120,usd:3.1,'input-rate':1,'output-rate':3,tokens:3200,'stream-tokens':4096},
  {...batch,cases:batch.cases.slice(19)},version)
