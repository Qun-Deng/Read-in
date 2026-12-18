import {readFileSync} from 'node:fs'
import assert from 'node:assert/strict'

const data=JSON.parse(readFileSync(new URL('../results/part14-load-v1.json',import.meta.url)))
const rebuild=JSON.parse(readFileSync(new URL('../results/part14-load-rebuild.json',import.meta.url)))
assert.equal(rebuild.poolSize,20)
assert.equal(rebuild.contention.coldLoads,1)
assert.equal(rebuild.sse.reduce((n,row)=>n+row.requests,0),1080)
for (const r of [...rebuild.sse,rebuild.idempotency]) {
  assert.equal(r.rejected,0)
  assert.equal(r.timedOut,0)
  assert.equal(r.done,r.duplicate?1:r.vus*3)
  assert.equal(r.conflicts,r.duplicate?49:0)
}
for (const arm of [data.baseline,data.optimized,rebuild]) {
  assert.deepEqual(arm.sse.map(r=>r.vus),[10,50,100,200])
  for (const r of [...arm.sse,arm.idempotency]) {
    assert.equal(r.invalid,0)
    assert.equal(r.done+r.conflicts,r.requests)
    assert.ok(r.httpMs['p(99)']>=r.httpMs['p(95)'] && r.httpMs['p(95)']>=r.httpMs.med)
    assert.equal(r.modelCalls,r.duplicate?1:r.requests)
    assert.ok(!r.pending && !r.livePermits && !r.unsettled)
    assert.ok(Math.abs(r.completedPerSecond-r.done*1000/r.durationMs)<1e-6)
  }
  assert.equal(arm.contention.admitted,20)
  assert.equal(arm.recovery.remaining,0)
  assert.equal(arm.pipeline.books,24)
  assert.equal(arm.pipeline.chunks,336)
  for(const r of arm.retrieval) {
    assert.equal(r.queries,20)
    assert.equal(r.exactPlan.hnsw,false)
    assert.ok(r.annRecall<=1 && r.annRecall>=0)
  }
}
assert.ok(data.optimized.retrieval.every(r=>r.annPlan.hnsw))
assert.equal(data.optimized.contention.coldLoads,1)
assert.equal(data.paired.matchedTop5,20)
console.log('Part 14 archived results: all consistency checks passed')
